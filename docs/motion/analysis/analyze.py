#!/usr/bin/env python3
"""Pull, merge and classify the SnapSpot debug event log (see docs/motion/활동-인식-추출-분류.md).

    py -I analyze.py pull --serial <adb serial>     read-only copy of the log and state files from a phone
    py -I analyze.py merge                          join every pull into one de-duplicated log
    py -I analyze.py classify                       rebuild one row per geofence entry, plus count tables
    py -I analyze.py all                            merge, then classify
    py -I analyze.py label --from .. --to .. --scenario 버스   write one answer on every entry in a time range

Standard library only. `pull` runs a fixed list of read-only adb commands and nothing else.
Output is counts and tables: no precision/recall/F1 and no ranking of versions (the metrics are decided later).
Raw files hold coordinates, so everything lives under field-run/ (git-ignored). The files in field-run/out
leave coordinates, region ids and brand names out; field-run/out/keys.local.csv is the only one that maps back.
"""
from __future__ import annotations

import argparse
import bisect
import csv
import datetime as dt
import hashlib
import io
import json
import os
import re
import shutil
import subprocess
import sys
import tarfile
import time
from collections import Counter, defaultdict
from pathlib import Path

PACKAGE = "com.capstone.snapspot"
ROOT_DEFAULT = Path(__file__).resolve().parents[3] / "field-run"

# Mirrors of app constants (kept in step by hand; the source file is named next to each).
REFRESH_ID = "refresh"          # core/Window.kt
PENDING_MAX_MS = 30 * 60_000    # core/Pending.kt
STEP_MIN_WINDOW_MS = 30_000     # core/Pending.kt
STEP_MAX_WINDOW_MS = 120_000    # core/Pending.kt
STEP_WALK_PER_MIN = 10          # core/Pending.kt
STEP_CHECK_DELAY_MS = 60_000    # core/Pending.kt
STEP_SERVICE_ID = "step-service"  # geofence/StepCheckService.kt WORKER_ID: the rechecks the service did
SPEED_PROBE_WINDOW_MS = 60_000  # core/SpeedProbe.kt: how long the GPS is watched after an entry
ENTRY_SPEED_WAIT_MS = 10_000    # core/GpsSpeed.kt: the longest an entry's decision waits for a GPS speed
ACTIVITY_MAX_AGE_S = 600        # core/motion/Motion.kt (ACTIVITY_MAX_AGE_MS)
AFTER_REGISTER_MS = 5_000       # an OS report this soon after a registration is the state it started from

SCENARIOS = ("걷기", "버스", "지하철", "서있기")
VEHICLES = ("버스", "지하철")  # the answers that take an alighting time
# The label sheet: what the user needs to recognise an entry, then the three columns they fill in. No decision,
# version or delivery, so a label cannot be bent toward what the app did.
LABEL_COLUMNS = ["entry_key", "local_time", "kind", "region", "siblings", "since_registration_s", "registration_reason",
                 "scenario", "alight_at", "note"]

# How long after the region's latest registration an ENTER arrived (an ENTER right after a registration may only
# mean the phone was already inside).
REG_BINS = (("10초 이내", 10), ("60초 이내", 60), ("5분 이내", 300), ("30분 이내", 1800))
REG_BIN_ORDER = [name for name, _ in REG_BINS] + ["30분 넘음", "등록 기록 없음"]

# What each version reads (core/motion/Motion.kt MOTION_VARIANTS, location/motion/MotionVariants.kt; the lines recorded
# side by side say the same per version: core/motion/Shadow.kt readingFor()).
VARIANT_READS = {
    "steps60": {"steps"},
    "activity": {"activity"},
    "activity-poll": {"activity"},
    "hybrid": {"steps", "activity"},
}

CATEGORY = {
    "geofence_received": "진입 수신", "geofence_error": "진입 수신",
    "worker_start": "워커", "worker_result": "워커", "worker_retry": "워커", "worker_failure": "워커",
    "vehicle_hold": "판단", "vehicle_recheck": "판단", "vehicle_settled": "판단", "vehicle_discarded": "판단",
    "hold_skipped": "판단",
    "notification_request": "전달", "notification_suppressed": "전달", "notification_result": "전달",
    "motion_report": "OS 활동 보고", "motion_register": "OS 활동 보고",
    "step_probe": "진단", "step_service": "진단", "speed_probe": "진단", "speed_wait": "진단",
    "shadow_entry": "동시 기록", "shadow_step_check": "동시 기록",
    "shadow_hold": "동시 기록", "shadow_recheck": "동시 기록", "shadow_alert": "동시 기록", "shadow_drop": "동시 기록",
    "shadow_error": "동시 기록",
    "plan_created": "등록·인프라", "registration_attempt": "등록·인프라", "registration_result": "등록·인프라",
    "remove_request": "등록·인프라", "remove_result": "등록·인프라", "add_request": "등록·인프라",
    "registration_invalidated": "등록·인프라", "refresh_no_fix": "등록·인프라", "branch_search_failed": "등록·인프라",
}

# Closed sets of `outcome` per type; a value outside the set is listed, never dropped. Types with open sets
# (hold reasons, suppress reasons, errors; shadow_entry for its `hold:<reason>`, shadow_hold for its hold reasons)
# are absent on purpose.
KNOWN_OUTCOMES = {
    "geofence_received": {"enter", "exit", "other"},
    "vehicle_recheck": {"alert", "recheck", "drop"},
    "vehicle_settled": {"request_accepted", "not_posted_no_requeue"},
    "vehicle_discarded": {"expired", "outside_recheck_range"},
    "notification_request": {"geofence", "preview"},
    "notification_result": {"request_accepted", "permission_blocked", "channel_blocked", "failed"},
    "motion_register": {"registered", "failed", "permission_missing", "exception"},
    "motion_report": {"walking", "vehicle", "still"},
    "step_probe": {"counted", "unreadable", "interrupted"},
    "step_service": {"started", "refused", "finished", "failed", "timeout"},
    "speed_probe": {"started", "finished", "no_fix", "interrupted", "refused"},
    "speed_wait": {"got", "timeout"},
    "shadow_step_check": {"walking", "few", "unknown", "interrupted"},
    "shadow_recheck": {"alert", "recheck", "drop"},
    "shadow_alert": {"would_alert"},
    "shadow_drop": {"expired", "outside_recheck_range", "switched_off"},
    "shadow_error": {"store", "read", "schedule", "pass"},
    "worker_start": {"geofence", "recheck", "resync"},
    "worker_result": {"success", "retry", "failure", "cancelled"},
}

PATH_KO = {
    "ALERT_NOW": "즉시 알림 결정", "HOLD_SKIPPED": "걸음 확인 생략(알림이 나갈 수 없음)",
    "HOLD_ALERT": "보류 후 알림 결정", "HOLD_DISCARD": "보류 후 폐기",
    "HOLD_OPEN": "보류 중(기록 끝)", "HOLD_LOST": "보류 후 결말 없음", "NO_RECORD": "무기록",
}
PATH_ORDER = list(PATH_KO)

ENTRY_COLUMNS = [
    "entry_key", "os_event", "region", "group", "kind", "siblings", "group_siblings",
    "since_registration_s", "registration_reason", "prev_same_region_s", "variant",
    "received_ms", "received_local", "fix_ms", "os_delay_s", "worker_start_ms", "speed_mps", "accuracy_m",
    "probe_outcome", "probe_fixes", "probe_first_s", "probe_first_speed_s", "probe_speed_n", "probe_median_mps",
    "probe_max_mps", "probe_fast_s", "probe_acc_m", "probe_speed_acc_mps", "probe_dist_m", "probe_span_s",
    "wait_outcome", "wait_s", "wait_speed_mps", "wait_speed_acc_mps",
    "motion", "steps", "steps_counting_s", "steps_class", "activity", "activity_age_s", "activity_class", "prev_activity", "since_s",
    "decision_path", "hold_reason", "fold", "episode", "episode_holds", "episode_rechecks",
    "first_check_s", "first_check_by", "steps_per_min", "steps_trusted",
    "decided_ms", "decided_local", "decision_delay_s", "delivery", "delivery_reason",
    "limit_daily_cap", "limit_gap_h", "limit_region_h",
    "shadow_steps60", "shadow_activity", "shadow_activity_poll", "shadow_hybrid", "judged_speed_mps", "trail_speed_mps",
    "shadow_step_count", "trans_activity", "trans_age_s", "trans_prev_activity", "trans_since_s", "poll_activity", "poll_age_s",
    "step60_outcome", "step60_per_min",
    "end_steps60", "end_s_steps60", "end_activity", "end_s_activity", "end_activity_poll", "end_s_activity_poll",
    "end_hybrid", "end_s_hybrid",
    "flags", "scenario", "alight_ms", "note",
]

# speed_probe (core/SpeedProbe.kt describe()): the outcomes that close a window, and the column each number of its
# trace.motion goes to. The per-second list (`speeds`) is parsed as well but stays out of the table.
PROBE_ENDS = ("finished", "no_fix", "interrupted")
PROBE_COLUMNS = {
    "fixes": "probe_fixes", "first": "probe_first_s", "first_speed": "probe_first_speed_s", "speed_n": "probe_speed_n",
    "median": "probe_median_mps", "max": "probe_max_mps", "fast": "probe_fast_s", "acc": "probe_acc_m",
    "sacc": "probe_speed_acc_mps", "dist": "probe_dist_m", "span": "probe_span_s",
}
PROBE_WHOLE = {"fixes", "speed_n", "fast", "dist", "span"}  # written without decimals; the others have one
PROBE_SECONDS = {"first", "first_speed", "fast", "span"}    # written with a trailing "s"

# speed_wait (core/GpsSpeed.kt speedWaitLine()): the column each number of its trace.motion goes to. `speed` is the
# speed as the GPS gave it and `sacc` the error the GPS gives for it; what the decision got is `speed - sacc`, never
# below zero, or `speed` itself without a `sacc` (atLeast()). That value is not a column: it follows from these two.
WAIT_COLUMNS = {"waited": "wait_s", "speed": "wait_speed_mps", "sacc": "wait_speed_acc_mps"}

# The decisions recorded side by side (core/motion/Shadow.kt). A debug build writes, at every entry, one shadow_entry
# line per version (`trace.variant`: whose decision the line is, not the version that ran for real) and, a minute
# later, one shadow_step_check line for the OS event. They are kept out of every count of what the app really did.
# The versions and the column each one's decision goes to: keep in step with MOTION_VARIANTS and Shadow.kt's tables.
#
# The holds every version would have kept (core/motion/ShadowHolds.kt): a version that holds at an entry gets a shadow
# hold per region (shadow_hold; outcome `no_target` when the region's place or branch was not found: nothing is held
# then and the real path alerts at once). Each version's shadow holds are rechecked with its own rules
# (shadow_recheck) until it would have alerted (shadow_alert) or the hold ended without an alert (shadow_drop;
# `switched_off`: the record was turned off with the hold still open). No alert is ever sent from there, and limits
# and cooldowns are not looked at. shadow_error: something on that path failed.
SHADOW_HOLD_TYPES = ("shadow_hold", "shadow_recheck", "shadow_alert", "shadow_drop", "shadow_error")
SHADOW_TYPES = ("shadow_entry", "shadow_step_check") + SHADOW_HOLD_TYPES
SHADOW_COLUMNS = {"steps60": "shadow_steps60", "activity": "shadow_activity", "activity-poll": "shadow_activity_poll",
                  "hybrid": "shadow_hybrid"}
SHADOW_NO_TARGET = "no_target"        # ShadowHolds.kt SHADOW_NO_TARGET
SHADOW_SWITCHED_OFF = "switched_off"  # ShadowHolds.kt SHADOW_SWITCHED_OFF
# Where each version's end goes: (what became of the entry under that version, seconds from the OS event to it).
END_COLUMNS = {"steps60": ("end_steps60", "end_s_steps60"), "activity": ("end_activity", "end_s_activity"),
               "activity-poll": ("end_activity_poll", "end_s_activity_poll"), "hybrid": ("end_hybrid", "end_s_hybrid")}
# ALERT_NOW: the version alerted at the entry (or the target was not found). HOLD_ALERT / HOLD_DISCARD: its shadow hold
# ended in an alert / without one. HOLD_OPEN: still held when the log ends. HOLD_LOST: no end although the log goes on
# for more than 30 minutes. HOLD_CUT: the record was switched off. NO_HOLD: the version's shadow_entry line says it
# held, and there is no shadow_hold for the region (a build from before the shadow holds).
END_ORDER = ["ALERT_NOW", "HOLD_ALERT", "HOLD_DISCARD", "HOLD_OPEN", "HOLD_LOST", "HOLD_CUT", "NO_HOLD"]
END_ALERTS = ("ALERT_NOW", "HOLD_ALERT")
END_COMPARED = ("ALERT_NOW", "HOLD_ALERT", "HOLD_DISCARD")  # the ends a shadow end and a real one are compared on
# How long after the OS event the alert would have come. 15 s: an entry that alerts at once may first wait up to
# ENTRY_SPEED_WAIT_MS for a GPS speed.
END_BINS = (("15초 이하", 15), ("1분 이하", 60), ("3분 이하", 180), ("5분 이하", 300))
END_BIN_ORDER = [name for name, _ in END_BINS] + ["5분 초과"]


# ----------------------------------------------------------------------------------------------- small helpers

def local_str(ms, offset_h):
    if ms is None:
        return None
    tz = dt.timezone(dt.timedelta(hours=offset_h))
    return dt.datetime.fromtimestamp(ms / 1000, tz).strftime("%Y-%m-%d %H:%M:%S")


def short_hash(text, n=4):
    return hashlib.sha1(text.encode("utf-8")).hexdigest()[:n]


def md_table(headers, rows):
    out = ["| " + " | ".join(headers) + " |", "|" + "|".join("---" for _ in headers) + "|"]
    out += ["| " + " | ".join(str(c) for c in r) + " |" for r in rows]
    return "\n".join(out)


def write_csv(path, header, rows):
    with open(path, "w", encoding="utf-8-sig", newline="") as fh:
        w = csv.writer(fh, lineterminator="\n")
        w.writerow(header)
        for r in rows:
            w.writerow(["" if v is None else v for v in r])


def vname(variant):
    return variant if variant else "(없음)"


def registration_bin(seconds):
    if seconds is None:
        return "등록 기록 없음"
    for name, limit in REG_BINS:
        if seconds <= limit:
            return name
    return "30분 넘음"


def tr(event):
    return event.get("trace") or {}


def median(values):
    """The middle value (the mean of the two middle ones for an even count), or None for nothing."""
    s = sorted(values)
    if not s:
        return None
    mid = len(s) // 2
    return s[mid] if len(s) % 2 else (s[mid - 1] + s[mid]) / 2


# ------------------------------------------------------------------------------------------------- adb (pull)

PROPS = ("ro.product.manufacturer", "ro.product.model", "ro.build.version.release", "ro.build.version.sdk")


def read_commands(pkg):
    """Every adb command `pull` can run, by name. Each one only reads: none installs, writes, deletes or changes a setting."""
    if not re.fullmatch(r"[A-Za-z0-9_.]+", pkg):
        raise ValueError(f"패키지 이름이 이상해요: {pkg!r}")
    cmds = {
        "log": ("exec-out", "run-as", pkg, "tar", "-cf", "-", "files/geofence-debug"),
        "settings": ("exec-out", "run-as", pkg, "cat", "files/store/settings.json"),
        "activity": ("exec-out", "run-as", pkg, "cat", "files/store/motion_activity.json"),
        "activity_poll": ("exec-out", "run-as", pkg, "cat", "files/store/motion_activity_poll.json"),
        "listing": ("exec-out", "run-as", pkg, "ls", "-l", "--full-time", "files/geofence-debug", "files/store"),
        "clock": ("exec-out", "date", "+%s"),
        "package": ("exec-out", f"dumpsys package {pkg} | grep -E 'versionName=|versionCode=|firstInstallTime=|"
                                "lastUpdateTime=|flags=|ACTIVITY_RECOGNITION|ACCESS_BACKGROUND_LOCATION|"
                                "ACCESS_FINE_LOCATION|POST_NOTIFICATIONS'"),
        "idle": ("exec-out", f"dumpsys deviceidle whitelist | grep {pkg}"),
    }
    for prop in PROPS:
        cmds["prop:" + prop] = ("exec-out", "getprop", prop)
    return cmds


def find_adb(explicit=None):
    if explicit:
        return Path(explicit)
    local = os.environ.get("LOCALAPPDATA")
    if local:
        cand = Path(local) / "Android" / "Sdk" / "platform-tools" / "adb.exe"
        if cand.exists():
            return cand
    found = shutil.which("adb")
    if found:
        return Path(found)
    raise SystemExit("adb를 찾지 못했어요. --adb 로 경로를 알려 주세요.")


def adb_read(adb, serial, name, pkg=PACKAGE):
    """Runs one named read command on one named device. There is no way to hand it a free-form command."""
    if not serial:
        raise ValueError("adb 시리얼이 필요해요(기본값 없음: 기기가 둘일 때 잘못된 곳에 가지 않도록).")
    args = read_commands(pkg)[name]
    r = subprocess.run([str(adb), "-s", serial, *args], capture_output=True, timeout=120)
    return r.returncode, r.stdout, r.stderr


def safe_extract(data, dest):
    with tarfile.open(fileobj=io.BytesIO(data), mode="r:") as tf:
        members = tf.getmembers()
        if hasattr(tarfile, "data_filter"):
            tf.extractall(dest, filter="data")
        else:  # old Pythons: refuse anything that is not a plain file or directory inside dest
            root = Path(dest).resolve()
            for m in members:
                target = (Path(dest) / m.name).resolve()
                if not (m.isreg() or m.isdir()) or (root != target and root not in target.parents):
                    raise ValueError(f"안전하지 않은 tar 항목: {m.name}")
            tf.extractall(dest)
        return [m.name for m in members]


def sha256_file(path):
    h = hashlib.sha256()
    with open(path, "rb") as fh:
        for chunk in iter(lambda: fh.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def pull(serial, root, out=None, adb=None, pkg=PACKAGE):
    adb = find_adb(adb)
    stamp = time.strftime("%Y%m%d-%H%M%S")
    out = Path(out) if out else Path(root) / stamp
    out.mkdir(parents=True, exist_ok=False)  # a new, empty folder: a pull never overwrites an earlier one
    raw = out / "raw"
    raw.mkdir()

    rc, data, err = adb_read(adb, serial, "log", pkg)
    if rc != 0 or not data:
        raise SystemExit(f"로그 폴더를 꺼내지 못했어요(rc={rc}): {err.decode('utf-8', 'replace').strip()}\n"
                         "디버그 빌드가 설치돼 있는지, 폰이 승인(authorized)됐는지 확인해 주세요.")
    (out / "geofence-debug.tar").write_bytes(data)
    safe_extract(data, raw)

    store = raw / "files" / "store"
    store.mkdir(parents=True, exist_ok=True)
    absent = []
    for cmd, name in (("settings", "settings.json"), ("activity", "motion_activity.json"),
                      ("activity_poll", "motion_activity_poll.json")):
        rc, body, _ = adb_read(adb, serial, cmd, pkg)
        try:
            if rc != 0:
                raise ValueError("missing")
            json.loads(body)
            (store / name).write_bytes(body)
        except ValueError:
            absent.append(name)  # a missing file has no JSON in it; do not save the error text as data

    _, listing, _ = adb_read(adb, serial, "listing", pkg)
    (out / "ls-after.txt").write_bytes(listing)

    def text(name):
        _, body, _ = adb_read(adb, serial, name, pkg)
        return body.decode("utf-8", "replace").replace("\r", "").strip()

    pc_epoch = int(time.time())
    phone_epoch = text("clock")
    lines = [f"pc_epoch={pc_epoch}", f"phone_epoch={phone_epoch}"]
    for prop in PROPS:
        lines.append(f"{prop}={text('prop:' + prop)}")
    lines.append("--- package ---")
    lines.append(text("package"))
    lines.append("--- deviceidle whitelist ---")
    lines.append(text("idle"))
    (out / "device.txt").write_text("\n".join(lines) + "\n", encoding="utf-8")

    files = {}
    for p in sorted(out.rglob("*")):
        if p.is_file() and p.name != "pull.json":
            files[p.relative_to(out).as_posix()] = {"bytes": p.stat().st_size, "sha256": sha256_file(p)}
    gd = raw / "files" / "geofence-debug"
    skew = None
    if phone_epoch.isdigit():
        skew = int(phone_epoch) - pc_epoch
    info = {"stamp": out.name, "pulled_at_ms": pc_epoch * 1000, "absent": absent, "clock_skew_s": skew,
            "events_previous_present": (gd / "events.previous.jsonl").exists(), "files": files}
    (out / "pull.json").write_text(json.dumps(info, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    return out, info


# ------------------------------------------------------------------------------------------------------ merge

def find_pulls(root):
    root = Path(root)
    if not root.is_dir():
        return []
    return sorted(p for p in root.iterdir()
                  if p.is_dir() and p.name not in ("merged", "out") and (p / "raw" / "files" / "geofence-debug").is_dir())


def parse_device(text):
    """Pick the few facts the summary shows out of device.txt (written by `pull`). Missing pieces stay absent."""
    d = {}
    for key, pat in (("model", r"^ro\.product\.model=(.*)$"), ("android", r"^ro\.build\.version\.release=(.*)$"),
                     ("manufacturer", r"^ro\.product\.manufacturer=(.*)$"), ("version", r"versionName=(\S+)"),
                     ("first_install", r"firstInstallTime=(.+)$"), ("last_update", r"lastUpdateTime=(.+)$"),
                     ("pc_epoch", r"^pc_epoch=(\d+)$"), ("phone_epoch", r"^phone_epoch=(\d+)$")):
        m = re.search(pat, text, re.M)
        if m:
            d[key] = m.group(1).strip()
    d["debuggable"] = "DEBUGGABLE" in text
    d["permissions"] = dict(re.findall(r"android\.permission\.(\w+): granted=(true|false)", text))
    after = text.split("--- deviceidle whitelist ---")
    d["battery_whitelisted"] = len(after) > 1 and bool(after[1].strip())
    return d


def parse_local_time(text, offset_h):
    try:
        t = dt.datetime.strptime(text.strip(), "%Y-%m-%d %H:%M:%S")
    except ValueError:
        return None
    return int(t.replace(tzinfo=dt.timezone(dt.timedelta(hours=offset_h))).timestamp() * 1000)


def merge(root, offset_h=9):
    pulls = find_pulls(root)
    if not pulls:
        raise SystemExit(f"{root} 에 꺼낸 기록이 없어요. 먼저 pull 을 하세요.")
    seen = {}
    kept = []
    report = {"pulls": []}
    for pi, d in enumerate(pulls):
        info = {"name": d.name, "lines": 0, "new": 0, "shared_with_earlier": 0, "duplicate_within_pull": 0, "bad": 0,
                "truncated_tail": 0, "first_ms": None, "last_ms": None, "events_previous_present": False}
        gd = d / "raw" / "files" / "geofence-debug"
        for fi, fname in enumerate(("events.previous.jsonl", "events.jsonl")):
            path = gd / fname
            if not path.exists():
                continue
            if fi == 0 and path.stat().st_size > 0:
                info["events_previous_present"] = True
            lines = path.read_text(encoding="utf-8", errors="replace").split("\n")
            tail = lines.pop()  # "" when the file ends with a newline, else the last line may be cut short
            if tail.strip():
                try:
                    json.loads(tail)
                    lines.append(tail)
                except ValueError:
                    info["truncated_tail"] += 1
            for ln, line in enumerate(lines, 1):
                line = line.rstrip("\r")
                if not line.strip():
                    continue
                info["lines"] += 1
                try:
                    ms = json.loads(line)["timeMs"]
                except (ValueError, KeyError, TypeError):
                    info["bad"] += 1
                    continue
                h = hashlib.sha1(line.encode("utf-8")).hexdigest()  # the whole line is the key
                if h in seen:
                    info["duplicate_within_pull" if seen[h] == pi else "shared_with_earlier"] += 1
                    continue
                seen[h] = pi
                info["new"] += 1
                kept.append((ms, pi, fi, ln, line))
                info["first_ms"] = ms if info["first_ms"] is None else min(info["first_ms"], ms)
                info["last_ms"] = ms if info["last_ms"] is None else max(info["last_ms"], ms)
        info["no_overlap_with_earlier"] = pi > 0 and info["shared_with_earlier"] == 0
        report["pulls"].append(info)

    kept.sort(key=lambda r: r[:4])
    out = Path(root) / "merged"
    out.mkdir(parents=True, exist_ok=True)
    (out / "events.jsonl").write_text("".join(r[4] + "\n" for r in kept), encoding="utf-8")
    report["events"] = len(kept)
    report["first_ms"] = kept[0][0] if kept else None
    report["last_ms"] = kept[-1][0] if kept else None
    report["install_to_first_event_s"] = None
    dev_path = pulls[0] / "device.txt"
    if dev_path.exists() and kept:
        fi = parse_local_time(parse_device(dev_path.read_text(encoding="utf-8", errors="replace")).get("first_install", ""), offset_h)
        if fi is not None:
            report["install_to_first_event_s"] = round((kept[0][0] - fi) / 1000)
    (out / "merge.json").write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    return report


# -------------------------------------------------------------------------------------------- classification

def load_events(path):
    events, bad = [], 0
    with open(path, encoding="utf-8") as fh:
        for n, line in enumerate(fh, 1):
            s = line.strip()
            if not s:
                continue
            try:
                e = json.loads(s)
            except ValueError:
                bad += 1
                continue
            if not isinstance(e, dict) or "type" not in e or not isinstance(e.get("timeMs"), int):
                bad += 1
                continue
            e["_n"] = n
            events.append(e)
    events.sort(key=lambda e: (e["timeMs"], e["_n"]))
    return events, bad


def parse_motion(s):
    """'steps=48213;counting=61s;activity=vehicle;age=12s;prev=still;since=300s' -> dict. 'none' -> {}. None (no
    field) -> None. `counting`: for how long the step counter had been kept on when it was read (builds with the
    step fix); a step sensor test writes 'counted=12;window=30s;counting=31s'."""
    if s is None:
        return None
    d = {}
    if s != "none":
        for part in s.split(";"):
            k, _, v = part.partition("=")
            d[k] = v[:-1] if k in ("age", "since", "counting", "window") and v.endswith("s") else v
    for k in ("steps", "age", "since", "counting", "window", "counted"):
        if k in d:
            try:
                d[k] = int(d[k])
            except ValueError:
                del d[k]
    return d


def steps_in(event):
    """The step counter an event's trace.motion carries, or None."""
    m = parse_motion(tr(event).get("motion")) if event else None
    return m.get("steps") if m else None


def probe_number(text, whole):
    """A number as the app writes it ('58', '6.1'; nine digits at most before the point) -> int or float.
    Anything else (a word, a sign, 'NaN', nothing) -> None, never an error."""
    if not re.fullmatch(r"[0-9]{1,9}" if whole else r"[0-9]{1,9}([.][0-9]+)?", text):
        return None
    return int(text) if whole else float(text)


def parse_probe(s):
    """A speed_probe's trace.motion (core/SpeedProbe.kt describe()) -> dict. None (no field) -> None.
    'fixes=58;first=1.2s;first_speed=2.3s;speed_n=56;median=6.1;max=9.8;fast=31s;acc=5.4;sacc=0.4;dist=312;span=57s;speeds=-,0.3,1.2'
    `fixes`, `speed_n`, `fast`, `dist` and `span` are ints, the rest floats (seconds lose their 's'); `speeds` is the
    per-second list, None for a second without a speed ('-'). A key the app left out is absent. A value that does
    not read is left out without an error (for `speeds`: the whole list), and so is a key this tool does not know."""
    if not isinstance(s, str):
        return None
    d = {}
    for part in s.split(";"):
        k, _, v = part.partition("=")
        if k == "speeds":
            cells = v.split(",") if v else []  # a window cut short at once covers no second: an empty list
            speeds = [None if c == "-" else probe_number(c, False) for c in cells]
            if all(c == "-" or x is not None for c, x in zip(cells, speeds)):
                d[k] = speeds
        elif k in PROBE_COLUMNS:
            number = probe_number(v[:-1] if k in PROBE_SECONDS and v.endswith("s") else v, k in PROBE_WHOLE)
            if number is not None:
                d[k] = number
    return d


def probe_of(records):
    """What the speed_probe records of one OS event (in time order) come to: (outcome, numbers). The record that
    closed the window (finished / no_fix / interrupted; the last one, should there be several) gives both. Without
    one the outcome is the latest record's (`refused`, or `started` for a window that never reported back) and
    there are no numbers."""
    ends = [e for e in records if e.get("outcome") in PROBE_ENDS]
    if ends:
        return ends[-1].get("outcome"), parse_probe(tr(ends[-1]).get("motion")) or {}
    return (records[-1].get("outcome") if records else None), {}


def parse_wait(s):
    """A speed_wait's trace.motion (core/GpsSpeed.kt speedWaitLine()) -> dict. None (no field) -> None.
    'speed=6.14;sacc=0.42;waited=3.2s' when a speed came, 'waited=10.0s' when none did in time: all floats, `waited`
    (seconds) without its 's'. A key the app left out is absent (`sacc` when the GPS gave no error, `speed` and `sacc`
    after a timeout). A value that does not read is left out without an error, and so is a key this tool does not know."""
    if not isinstance(s, str):
        return None
    d = {}
    for part in s.split(";"):
        k, _, v = part.partition("=")
        if k in WAIT_COLUMNS:
            number = probe_number(v[:-1] if k == "waited" and v.endswith("s") else v, False)
            if number is not None:
                d[k] = number
    return d


def wait_of(records):
    """What the speed_wait records of one OS event (in time order) come to: (outcome, numbers), both from the last
    record. An OS event is worked on once per registration attempt, and each of those workers waits and writes a line
    of its own. Without a record there is no outcome and no number."""
    if not records:
        return None, {}
    return records[-1].get("outcome"), parse_wait(tr(records[-1]).get("motion")) or {}


def parse_shadow(s):
    """A shadow_entry's trace.motion (core/motion/Shadow.kt shadowInputLine()) -> dict. None (no field) -> None.
    'steps=48213;counting=61s;activity=vehicle;age=12s;prev=still;since=300s;speed=6.14;trail=2.03': what the line's
    version read, as MotionReading.describe() writes it, then this moment's speed and the average speed its decision
    was given. `steps`, `counting`, `age` and `since` are ints (seconds lose their 's'), `speed` and `trail` floats,
    `activity` and `prev` state names. 'none' -> {}. A key the app left out is absent (whatever the version does not
    read; a speed there was none of). A value that does not read is left out without an error, and so is a key this
    tool does not know."""
    if not isinstance(s, str):
        return None
    d = {}
    for part in s.split(";"):
        k, _, v = part.partition("=")
        if k in ("speed", "trail"):
            value = probe_number(v, False)
        elif k == "steps":
            value = probe_number(v, True)
        elif k in ("counting", "age", "since"):
            value = probe_number(v[:-1] if v.endswith("s") else v, True)
        elif k in ("activity", "prev"):
            value = v if re.fullmatch(r"[a-z_]{1,24}", v) else None
        else:
            value = None
        if value is not None:
            d[k] = value
    return d


def shadow_bundle(records, attempt=None):
    """The shadow_entry lines of one OS event (in time order) that belong together -> {version id: its line}.
    A bundle is what one worker wrote, one line per version: the lines of one registration attempt (trace.attemptId).
    An OS event worked on by several workers has several. `attempt` says whose is wanted; when it is unknown, or no
    bundle is that attempt's, the event's last bundle is taken (the one its latest line belongs to). A version written
    more than once in a bundle (a worker that ran again) counts by its last line. A line without a version is left out."""
    if not records:
        return {}
    attempts = [tr(e).get("attemptId") for e in records]
    pick = attempt if attempt is not None and attempt in attempts else attempts[-1]
    return {tr(e)["variant"]: e for e, a in zip(records, attempts) if a == pick and tr(e).get("variant")}


def shadow_values(bundle):
    """The entries.csv cells one bundle fills. `shadow_<version>`: that version's outcome as written. The two speeds
    are the same on every line, so the first line that has one gives it. The step count is the steps60 line's, the
    state kept from transition reports the activity line's (the hybrid line reads both, and stands in when the other
    line is not there); the state kept from the one-minute reports is the activity-poll line's. A line that is not
    there, or a value that does not read, is an empty cell."""
    read = {v: parse_shadow(tr(e).get("motion")) or {} for v, e in bundle.items()}

    def anywhere(key):
        return next((m[key] for m in read.values() if key in m), None)

    steps = read["steps60"] if "steps60" in read else read.get("hybrid", {})
    trans = read["activity"] if "activity" in read else read.get("hybrid", {})
    poll = read.get("activity-poll", {})
    cells = {col: (bundle[v].get("outcome") if v in bundle else None) for v, col in SHADOW_COLUMNS.items()}
    cells.update(judged_speed_mps=anywhere("speed"), trail_speed_mps=anywhere("trail"), shadow_step_count=steps.get("steps"),
                 trans_activity=trans.get("activity"), trans_age_s=trans.get("age"), trans_prev_activity=trans.get("prev"),
                 trans_since_s=trans.get("since"), poll_activity=poll.get("activity"), poll_age_s=poll.get("age"))
    return cells


def shadow_differs(outcome, decision_path, hold_reason):
    """Whether a shadow_entry line (`outcome`) says something else than what the app did at that entry. Asked only
    of the line of the version that ran for real, which decided on the same inputs: it should never differ.
    `alert_now` is an entry that alerted at once; `check_steps` a hold for the step check (`step_check`) or a step
    check skipped because no alert could go out (HOLD_SKIPPED); `hold:X` a hold with reason X. An outcome this tool
    does not know is not compared. An entry whose target was not found is not held and alerts instead, so it can
    look different without anything being wrong."""
    if outcome == "alert_now":
        return decision_path != "ALERT_NOW"
    if outcome == "check_steps":
        return not (hold_reason == "step_check" or decision_path == "HOLD_SKIPPED")
    if isinstance(outcome, str) and outcome.startswith("hold:"):
        return hold_reason != outcome[len("hold:"):]
    return False


def parse_step_check(s):
    """A shadow_step_check's trace.motion (core/motion/Shadow.kt shadowStepCheck()) -> dict. None (no field: the
    line of a minute that was cut short) -> None. 'counted=12;window=60s;counting=61s;rate=12.0': the steps counted,
    over how long, for how long the counter had been kept on (ints, seconds without their 's') and the steps a
    minute (float). A key the app left out is absent. A value that does not read is left out without an error, and
    so is a key this tool does not know."""
    if not isinstance(s, str):
        return None
    d = {}
    for part in s.split(";"):
        k, _, v = part.partition("=")
        if k == "rate":
            value = probe_number(v, False)
        elif k == "counted":
            value = probe_number(v, True)
        elif k in ("window", "counting"):
            value = probe_number(v[:-1] if v.endswith("s") else v, True)
        else:
            value = None
        if value is not None:
            d[k] = value
    return d


def step_check_of(records):
    """What the shadow_step_check lines of one OS event (in time order) come to: (outcome, numbers), both from the
    last line. The line belongs to the OS event, not to a worker: it carries no attempt id."""
    if not records:
        return None, {}
    return records[-1].get("outcome"), parse_step_check(tr(records[-1]).get("motion")) or {}


def reading_classes(variant, motion):
    """(steps_class, activity_class). A reading the version does not use is 'n/a'; no motion field at all is 'no_field'."""
    if motion is None:
        return "no_field", "no_field"
    reads = VARIANT_READS.get(variant)
    if reads is not None and "steps" not in reads:
        sc = "n/a"
    else:
        steps = motion.get("steps")
        sc = "none" if steps is None else ("zero" if steps == 0 else "positive")
    if reads is not None and "activity" not in reads:
        ac = "n/a"
    elif motion.get("activity") is None:
        ac = "none"
    else:
        age = motion.get("age")
        ac = "fresh" if age is not None and age <= ACTIVITY_MAX_AGE_S else "stale"
    return sc, ac


def step_rate(base, base_at, now_steps, now):
    """Same rule as core/Pending.kt stepRate: null for no reading, a window under 30 s, or a counter that went down."""
    if base is None or base_at is None or now_steps is None:
        return None
    ms = now - base_at
    if ms < STEP_MIN_WINDOW_MS or now_steps < base:
        return None
    return (now_steps - base) * 60_000 / ms


def group_of(region_id):
    """One held alert per group (core/Planner.kt brandKeyOfRegion): a brand for branches, the place id for places."""
    rid = region_id or ""
    if rid.startswith("b|"):
        parts = rid.split("|")
        return ("b", parts[1] if len(parts) > 1 else "")
    return ("p", rid)


def kind_of(region_id):
    return "branch" if (region_id or "").startswith("b|") else "place"


def key_of(event):
    t = tr(event)
    return (t.get("eventId") or "", t.get("regionId") or "")


def build_episodes(events):
    """Holds of one group fold into one pending alert (core/Pending.kt mergePending), which ends at a settle or a discard.
    Returns (episodes, number of recheck/settle/discard events that had no open hold)."""
    by_group = defaultdict(list)
    for e in events:
        if e["type"] in ("vehicle_hold", "vehicle_recheck", "vehicle_settled", "vehicle_discarded"):
            by_group[group_of(tr(e).get("regionId"))].append(e)
    episodes, stray = [], 0
    for g, evs in by_group.items():
        cur = None
        for e in evs:
            t = e["type"]
            if t == "vehicle_hold":
                if cur is not None and e["timeMs"] - cur["since"] > PENDING_MAX_MS:
                    cur["end"] = "replaced"  # a pending past its 30 minutes is replaced, not extended
                    episodes.append(cur)
                    cur = None
                if cur is None:
                    cur = {"group": g, "since": e["timeMs"], "holds": [e], "rechecks": [], "closing": None, "end": None}
                else:
                    cur["holds"].append(e)
            elif cur is None:
                stray += 1
            elif t == "vehicle_recheck":
                cur["rechecks"].append(e)
            else:
                cur["closing"] = e
                cur["end"] = "alert" if t == "vehicle_settled" else "discard"
                episodes.append(cur)
                cur = None
        if cur is not None:
            cur["end"] = "open"
            episodes.append(cur)
    episodes.sort(key=lambda ep: (ep["since"], ep["holds"][0]["_n"]))
    return episodes, stray


def build_shadow_episodes(events, log_end=0):
    """The shadow holds (core/motion/ShadowHolds.kt), folded the way real holds are (build_episodes), once per version:
    the shadow_hold lines of one version (trace.variant) and one group are one hold, which ends at a shadow_alert
    (`alert`) or a shadow_drop (`discard`; `cut` for `switched_off`). A hold more than 30 minutes after the first one
    starts a new episode (the old one is `replaced`). A shadow_hold that says `no_target` held nothing and is left out.
    Lines written in the same millisecond keep the order of the file.

    Returns (episodes, stray, repeated). `stray`: the recheck, alert and drop lines without an open hold. `repeated`:
    those of them that carry the ids of the line that last ended their version's hold of that group: the app writes
    its lines before it stores the result, so a process that died in between writes them again.
    Each episode has `path`: HOLD_ALERT, HOLD_DISCARD, HOLD_CUT, or for one without an end HOLD_OPEN (the log ends
    within 30 minutes of the first hold) or HOLD_LOST (it goes on for longer)."""
    by_key = defaultdict(list)
    for e in events:
        if e["type"] in ("shadow_recheck", "shadow_alert", "shadow_drop") or (
                e["type"] == "shadow_hold" and e.get("outcome") != SHADOW_NO_TARGET):
            by_key[(tr(e).get("variant"), group_of(tr(e).get("regionId")))].append(e)
    episodes, stray, repeated = [], 0, 0
    for (variant, g), evs in by_key.items():
        cur, closed = None, None  # the open episode; the ids of the line that ended the last one
        for e in evs:
            t = e["type"]
            if t == "shadow_hold":
                if cur is not None and e["timeMs"] - cur["since"] > PENDING_MAX_MS:
                    cur["end"] = "replaced"
                    episodes.append(cur)
                    cur = None
                if cur is None:
                    cur = {"variant": variant, "group": g, "since": e["timeMs"], "holds": [e], "rechecks": [],
                           "closing": None, "end": None}
                    closed = None
                else:
                    cur["holds"].append(e)
            elif cur is None:
                stray += 1
                if closed is not None and key_of(e) == closed:
                    repeated += 1
            elif t == "shadow_recheck":
                cur["rechecks"].append(e)
            else:
                cur["closing"] = e
                cur["end"] = "alert" if t == "shadow_alert" else "cut" if e.get("outcome") == SHADOW_SWITCHED_OFF else "discard"
                episodes.append(cur)
                cur, closed = None, key_of(e)
        if cur is not None:
            cur["end"] = "open"
            episodes.append(cur)
    episodes.sort(key=lambda ep: (ep["since"], ep["holds"][0]["_n"]))
    for ep in episodes:
        ep["path"] = {"alert": "HOLD_ALERT", "discard": "HOLD_DISCARD", "cut": "HOLD_CUT"}.get(ep["end"]) or (
            "HOLD_OPEN" if ep["end"] == "open" and log_end - ep["since"] <= PENDING_MAX_MS else "HOLD_LOST")
    return episodes, stray, repeated


def shadow_end(line, holds, episode_of):
    """What became of one entry row under one version: (one of END_ORDER, when in epoch ms), or (None, None).
    `line`: the version's shadow_entry line in the row's bundle (None without one). `holds`: the version's shadow_hold
    lines of the row's (OS event, region), in time order. `episode_of`: line number of a shadow_hold -> its episode.

    The holds looked at are those of the worker that wrote `line` (the same attempt id). When there is none and the
    line does not say `alert_now`, or there is no line, all of them are. A hold that held something gives its
    episode's end, timed by the line that ended it (no time for an episode that did not end in an alert or a drop).
    Only `no_target` holds: the real path alerts at once then, so ALERT_NOW at that line's time. No hold: ALERT_NOW at
    the line's time when the line says `alert_now`; NO_HOLD when it says the version held (`check_steps`,
    `hold:<reason>`); nothing for an outcome this tool does not know, and nothing without a line."""
    mine = holds
    if line is not None:
        attempt = tr(line).get("attemptId")
        mine = [h for h in holds if tr(h).get("attemptId") == attempt]
        if not mine and line.get("outcome") != "alert_now":
            mine = holds
    kept = [h for h in mine if h.get("outcome") != SHADOW_NO_TARGET]
    if kept:
        ep = episode_of[kept[0]["_n"]]
        return ep["path"], (ep["closing"]["timeMs"] if ep["path"] in ("HOLD_ALERT", "HOLD_DISCARD") else None)
    if mine:
        return "ALERT_NOW", mine[0]["timeMs"]
    outcome = line.get("outcome") if line is not None else None
    if outcome == "alert_now":
        return "ALERT_NOW", line["timeMs"]
    if outcome == "check_steps" or (isinstance(outcome, str) and outcome.startswith("hold:")):
        return "NO_HOLD", None
    return None, None


def end_bin(seconds):
    """The END_BIN_ORDER name for a time from the OS event to an alert."""
    return next((name for name, limit in END_BINS if seconds <= limit), END_BIN_ORDER[-1])


def end_against_answer(row, variant):
    """One version's end of a labelled entry row, as the answer needs it told (None when the version has no end
    there). An alert on a bus or subway ride is told by when it would have come (`received_ms` + `end_s_*`) against
    the alighting time; one on a ride without an alighting time is counted by itself. Whatever did not end in an
    alert or a drop (HOLD_OPEN, HOLD_LOST, HOLD_CUT, NO_HOLD) is `안 끝남`."""
    kind_col, seconds_col = END_COLUMNS[variant]
    kind, seconds = row[kind_col], row[seconds_col]
    if kind is None:
        return None
    if kind in END_ALERTS:
        if row["scenario"] not in VEHICLES:
            return "알림"
        if row["alight_ms"] is None or seconds is None:
            return "알림(하차 시각 없음)"
        return "내리기 전 알림" if row["received_ms"] + round(seconds * 1000) < row["alight_ms"] else "내린 뒤 알림"
    return "알림 없음(버림)" if kind == "HOLD_DISCARD" else "안 끝남"


def delivery_of(notifs):
    """(class, reason) from the notification events of one alert attempt."""
    results = [n for n in notifs if n["type"] == "notification_result"]
    if results:
        out = results[-1].get("outcome")
        return ("posted" if out == "request_accepted" else "blocked"), out
    suppressed = [n for n in notifs if n["type"] == "notification_suppressed"]
    if suppressed:
        return "suppressed", suppressed[-1].get("outcome")
    return "none", None


def alert_attempts(entries, episodes):
    """One (variant, delivery, reason) per alert attempt: an entry that alerted at once, or a hold episode that ended in
    an alert. Holds folded into one episode make one attempt, so this is the unit that matches notifications."""
    out = [(vname(e["variant"]), e["delivery"], e["delivery_reason"]) for e in entries if e["decision_path"] == "ALERT_NOW"]
    out += [(vname(tr(ep["holds"][0]).get("variant")), ep["delivery"], ep["delivery_reason"]) for ep in episodes if ep["end"] == "alert"]
    return out


def parse_alight(text, ref_ms, offset_h):
    """HH:MM, HH:MM:SS or 'YYYY-MM-DD HH:MM[:SS]' -> epoch ms. A bare time is on the entry's day (next day if earlier)."""
    text = text.strip()
    tz = dt.timezone(dt.timedelta(hours=offset_h))
    for fmt in ("%Y-%m-%d %H:%M:%S", "%Y-%m-%d %H:%M"):
        try:
            return int(dt.datetime.strptime(text, fmt).replace(tzinfo=tz).timestamp() * 1000)
        except ValueError:
            pass
    for fmt in ("%H:%M:%S", "%H:%M"):
        try:
            t = dt.datetime.strptime(text, fmt)
        except ValueError:
            continue
        day = dt.datetime.fromtimestamp(ref_ms / 1000, tz).replace(hour=t.hour, minute=t.minute, second=t.second, microsecond=0)
        ms = int(day.timestamp() * 1000)
        return ms + 86_400_000 if ms < ref_ms - 60_000 else ms
    return None


def build_entries(events, offset_h=9):
    """One row per (OS event, region) geofence ENTER, plus the hold episodes and a few counters."""
    log_end = events[-1]["timeMs"] if events else 0
    worker_start = {}
    probes = defaultdict(list)  # OS event id -> its speed_probe records, in time order
    waits = defaultdict(list)   # OS event id -> its speed_wait records, in time order
    shadows = defaultdict(list)      # OS event id -> its shadow_entry lines, in time order
    step_checks = defaultdict(list)  # OS event id -> its shadow_step_check lines, in time order
    shadow_holds = defaultdict(list)  # (OS event id, region id, version) -> its shadow_hold lines, in time order
    chain = defaultdict(list)
    reg_times, reg_reasons = defaultdict(list), defaultdict(list)  # region id -> its successful registrations, in time order
    enters, other_received = [], Counter()
    for e in events:
        t, trc = e["type"], tr(e)
        if t == "registration_result" and e.get("outcome") == "succeeded":
            for rid in e.get("regionIds") or []:
                reg_times[rid].append(e["timeMs"])
                reg_reasons[rid].append(trc.get("reason"))
        elif t == "geofence_received":
            if e.get("outcome") == "enter" and trc.get("regionId") != REFRESH_ID:
                enters.append(e)
            else:
                other_received["refresh_enter" if (e.get("outcome") == "enter") else str(e.get("outcome"))] += 1
        elif t == "worker_start" and e.get("outcome") == "geofence" and trc.get("eventId"):
            worker_start.setdefault(trc["eventId"], e["timeMs"])
        elif t == "speed_probe" and trc.get("eventId"):
            probes[trc["eventId"]].append(e)
        elif t == "speed_wait" and trc.get("eventId"):
            waits[trc["eventId"]].append(e)
        elif t == "shadow_entry" and trc.get("eventId"):
            shadows[trc["eventId"]].append(e)
        elif t == "shadow_step_check" and trc.get("eventId"):
            step_checks[trc["eventId"]].append(e)
        elif t == "shadow_hold":
            shadow_holds[key_of(e) + (trc.get("variant"),)].append(e)
        elif t in ("vehicle_hold", "vehicle_recheck", "vehicle_settled", "vehicle_discarded", "hold_skipped",
                   "notification_request", "notification_suppressed", "notification_result"):
            chain[key_of(e)].append(e)

    probe_by_event = {eid: probe_of(records) for eid, records in probes.items()}
    wait_by_event = {eid: wait_of(records) for eid, records in waits.items()}
    step_check_by_event = {eid: step_check_of(records) for eid, records in step_checks.items()}
    episodes, stray = build_episodes(events)
    ep_of_hold = {}
    for i, ep in enumerate(episodes, 1):
        ep["label"] = f"H{i:02d}"
        for h in ep["holds"]:
            ep_of_hold[h["_n"]] = ep
        closing = ep["closing"]
        ep["alert_notifs"] = []
        if ep["end"] == "alert":
            alert_rechecks = [r for r in ep["rechecks"] if r.get("outcome") == "alert"]
            if alert_rechecks:
                lo, hi = alert_rechecks[-1]["_n"], closing["_n"]
                ep["alert_notifs"] = [n for n in chain.get(key_of(closing), [])
                                      if n["type"].startswith("notification_") and lo <= n["_n"] <= hi]
                ep["alert_ms"] = alert_rechecks[-1]["timeMs"]
        ep["delivery"], ep["delivery_reason"] = delivery_of(ep["alert_notifs"])
        # Steps per minute of the first window: the first hold that read steps, against the first recheck's reading.
        base = next(((steps_in(h), h["timeMs"]) for h in ep["holds"] if steps_in(h) is not None), (None, None))
        first = ep["rechecks"][0] if ep["rechecks"] else None
        ep["steps_per_min"] = step_rate(base[0], base[1], steps_in(first), first["timeMs"]) if first else None
        # How long after the first hold the first look came, and whether the one-minute service or the worker did it.
        ep["first_check_s"] = round((first["timeMs"] - ep["since"]) / 1000, 1) if first else None
        ep["first_check_by"] = ("service" if tr(first).get("workerId") == STEP_SERVICE_ID else "worker") if first else None
        # Would the app have used that rate (core/Pending.kt stepRate)? Walking steps (10 a minute or more) always;
        # fewer only when the counter was kept on for the whole window (the recheck says for how long: `counting`)
        # and the window is short enough. Logs from before the step fix never say so.
        ep["steps_trusted"] = None
        if ep["steps_per_min"] is not None:
            counting = (parse_motion(tr(first).get("motion")) or {}).get("counting")
            window_ms = first["timeMs"] - base[1]
            kept_on = counting is not None and counting >= window_ms // 1000 - 1 and window_ms <= STEP_MAX_WINDOW_MS
            ep["steps_trusted"] = kept_on or ep["steps_per_min"] >= STEP_WALK_PER_MIN
        age_min = (log_end - ep["since"]) / 60000
        ep["path"] = {"alert": "HOLD_ALERT", "discard": "HOLD_DISCARD"}.get(ep["end"]) or (
            "HOLD_OPEN" if ep["end"] == "open" and age_min <= PENDING_MAX_MS / 60000 else "HOLD_LOST")

    # The shadow holds, per version. An entry row is tied to them by its shadow_hold lines alone (OS event, region,
    # version); the recheck, alert and drop lines reach a row through the episode those holds are in.
    shadow_episodes, shadow_stray, shadow_repeated = build_shadow_episodes(events, log_end)
    shadow_ep_of_hold = {h["_n"]: ep for ep in shadow_episodes for h in ep["holds"]}

    siblings = defaultdict(set)
    group_siblings = defaultdict(set)
    for e in enters:
        eid, rid = key_of(e)
        siblings[eid].add(rid)
        group_siblings[(eid, group_of(rid))].add(rid)

    entries, seen_keys, duplicate_keys, last_enter = [], set(), 0, {}
    for e in enters:
        key = key_of(e)
        if key in seen_keys:
            duplicate_keys += 1
            continue
        seen_keys.add(key)
        eid, rid = key
        loc = tr(e).get("location") or {}
        ch = chain.get(key, [])
        holds = [x for x in ch if x["type"] == "vehicle_hold"]
        skipped = [x for x in ch if x["type"] == "hold_skipped"]
        notifs = [x for x in ch if x["type"].startswith("notification_")]
        flags = []
        src = holds[0] if holds else skipped[0] if skipped else next((x for x in notifs if x["type"] != "notification_result"), None)
        variant = tr(src).get("variant") if src else None
        motion_raw = tr(src).get("motion") if src else None
        motion = parse_motion(motion_raw)
        sc, ac = reading_classes(variant, motion)
        if variant is None:
            flags.append("variant_missing")

        row = {c: None for c in ENTRY_COLUMNS}
        row.update(kind=kind_of(rid), siblings=len(siblings[eid]), group_siblings=len(group_siblings[(eid, group_of(rid))]),
                   variant=variant, received_ms=e["timeMs"], fix_ms=loc.get("timeMs"), worker_start_ms=worker_start.get(eid),
                   speed_mps=loc.get("speedMps"), accuracy_m=loc.get("accuracyM"), motion=motion_raw,
                   steps_class=sc, activity_class=ac, _eid=eid, _rid=rid, _group=group_of(rid))
        # What the GPS gave in the minute after this OS event (speed_probe): one window, the same on each of its regions.
        probe_outcome, probe = probe_by_event.get(eid, (None, {}))
        row.update(probe_outcome=probe_outcome, **{col: probe.get(k) for k, col in PROBE_COLUMNS.items()})
        # The GPS speed this OS event's decision waited for (speed_wait): one per OS event as well, on each of its regions.
        wait_outcome, wait = wait_by_event.get(eid, (None, {}))
        row.update(wait_outcome=wait_outcome, **{col: wait.get(k) for k, col in WAIT_COLUMNS.items()})
        # What every version would have done at this entry (shadow_entry): the bundle of the worker that handled this
        # region (the attempt id on the region's own hold, skip or notification records), or else the OS event's last
        # one. A decision does not depend on the region, so every region a worker handled shows the same bundle.
        attempt = next((tr(x).get("attemptId") for x in ([src] if src else []) + holds + skipped + notifs
                        if tr(x).get("attemptId")), None)
        shadow = shadow_bundle(shadows.get(eid, []), attempt)
        row.update(shadow_values(shadow))
        # The steps counted in the minute after this OS event (shadow_step_check): one line per OS event, its last.
        check_outcome, check = step_check_by_event.get(eid, (None, {}))
        row.update(step60_outcome=check_outcome, step60_per_min=check.get("rate"))
        # What became of this entry under every version (the shadow holds), and how long after the OS event. Rows
        # folded into one hold share its end, each timed from its own OS event.
        for v, (kind_col, seconds_col) in END_COLUMNS.items():
            kind, at = shadow_end(shadow.get(v), shadow_holds.get((eid, rid, v), []), shadow_ep_of_hold)
            row[kind_col] = kind
            row[seconds_col] = None if at is None else round((at - row["received_ms"]) / 1000, 1)
        times = reg_times.get(rid, [])
        i = bisect.bisect_right(times, e["timeMs"])
        if i:
            row.update(since_registration_s=round((e["timeMs"] - times[i - 1]) / 1000, 1), registration_reason=reg_reasons[rid][i - 1])
        if rid in last_enter:
            row["prev_same_region_s"] = round((e["timeMs"] - last_enter[rid]) / 1000, 1)
        last_enter[rid] = e["timeMs"]
        if loc.get("timeMs") is not None:
            row["os_delay_s"] = round((e["timeMs"] - loc["timeMs"]) / 1000, 1)
        if motion:
            row.update(steps=motion.get("steps"), steps_counting_s=motion.get("counting"), activity=motion.get("activity"),
                       activity_age_s=motion.get("age"), prev_activity=motion.get("prev"), since_s=motion.get("since"))
        if eid not in worker_start:
            flags.append("no_worker_start")

        if holds:
            ep = ep_of_hold[holds[0]["_n"]]
            chain_keys = {key_of(x) for x in ep["rechecks"]} | ({key_of(ep["closing"])} if ep["closing"] else set())
            row.update(decision_path=ep["path"], hold_reason=holds[0].get("outcome"), episode=ep["label"],
                       episode_holds=len(ep["holds"]), episode_rechecks=sum(1 for r in ep["rechecks"] if r.get("outcome") == "recheck"),
                       first_check_s=ep["first_check_s"], first_check_by=ep["first_check_by"],
                       steps_per_min=None if ep["steps_per_min"] is None else round(ep["steps_per_min"], 1),
                       steps_trusted=ep["steps_trusted"],
                       fold="folded" if len(ep["holds"]) > 1 and key not in chain_keys else "own")
            if ep["end"] == "alert":
                row["decided_ms"] = ep.get("alert_ms")
                row["delivery"], row["delivery_reason"] = delivery_of(ep["alert_notifs"])
                if row["delivery"] == "none":
                    row["delivery_reason"] = f"settled:{ep['closing'].get('outcome')}"
                    flags.append("delivery_missing")
                limit_src = next((n for n in ep["alert_notifs"] if n.get("limit")), None)
            elif ep["end"] == "discard":
                row["decided_ms"] = ep["closing"]["timeMs"]
                row["delivery"] = "none"
                limit_src = None
            else:
                row["delivery"] = "none"
                limit_src = None
            if any(tr(r).get("variant") not in (None, variant) for r in ep["rechecks"]):
                flags.append("variant_changed")
        elif skipped:
            # A slow arrival whose alert could not go out anyway: no hold and no step check, so motion was not judged.
            row.update(decision_path="HOLD_SKIPPED", decided_ms=skipped[0]["timeMs"])
            row["delivery"], row["delivery_reason"] = delivery_of(notifs)
            if row["delivery"] == "none":
                row["delivery"], row["delivery_reason"] = "suppressed", skipped[0].get("outcome")
            limit_src = next((n for n in notifs if n.get("limit")), None)
        elif notifs:
            decisions = [n for n in notifs if n["type"] != "notification_result"]
            row.update(decision_path="ALERT_NOW", decided_ms=decisions[0]["timeMs"] if decisions else notifs[0]["timeMs"])
            row["delivery"], row["delivery_reason"] = delivery_of(notifs)
            limit_src = next((n for n in notifs if n.get("limit")), None)
        else:
            row.update(decision_path="NO_RECORD", delivery="none")
            flags.append("no_record")
            limit_src = None
        if limit_src:
            lim = limit_src["limit"]
            row.update(limit_daily_cap=lim.get("dailyCap"), limit_gap_h=lim.get("minGapHours"), limit_region_h=lim.get("regionLimitHours"))
        if row["decided_ms"] is not None:
            row["decision_delay_s"] = round((row["decided_ms"] - (row["worker_start_ms"] or row["received_ms"])) / 1000, 1)
        # The line of the version that ran for real against what the app did. Not for an entry without a record,
        # without a known version, or without that version's line.
        own = shadow.get(variant) if variant else None
        if (own is not None and row["decision_path"] != "NO_RECORD"
                and shadow_differs(own.get("outcome"), row["decision_path"], row["hold_reason"])):
            flags.append("shadow_mismatch")
        # The shadow end of the version that ran for real against the real end. Only an alert at once, an alert after
        # a hold and a drop are compared: a step check that was skipped, an end that is not in the log (on either
        # side), a hold cut by the switch and an entry without a shadow end say nothing either way.
        virtual = row[END_COLUMNS[variant][0]] if variant in END_COLUMNS else None
        if virtual in END_COMPARED and row["decision_path"] in END_COMPARED and virtual != row["decision_path"]:
            flags.append("shadow_end_mismatch")
        row["flags"] = ";".join(flags)
        entries.append(row)

    # Stable keys for people (entry_key) and anonymous labels for display (O01, R01, G01 by first appearance in time).
    labels = {"os": {}, "region": {}, "group": {}}
    used = set()
    for row in entries:
        eid, rid, grp = row["_eid"], row["_rid"], row["_group"]
        n = 4
        while f"{eid[:8]}-{short_hash(rid, n)}" in used:  # two regions of one OS event sharing four hex digits: use more
            n += 2
        row["entry_key"] = f"{eid[:8]}-{short_hash(rid, n)}"
        used.add(row["entry_key"])
        row["os_event"] = labels["os"].setdefault(eid, f"O{len(labels['os']) + 1:02d}")
        row["region"] = labels["region"].setdefault(rid, f"R{len(labels['region']) + 1:02d}")
        row["group"] = labels["group"].setdefault(grp, f"G{len(labels['group']) + 1:02d}")
        row["received_local"] = local_str(row["received_ms"], offset_h)
        row["decided_local"] = local_str(row["decided_ms"], offset_h)
    # The shadow hold lines that reach no entry row: a shadow_hold whose (OS event, region) has none, and the recheck,
    # alert and drop lines of an episode none of whose holds has one.
    loose = sum(1 for lines in shadow_holds.values() for h in lines if key_of(h) not in seen_keys)
    loose += sum(len(ep["rechecks"]) + (0 if ep["closing"] is None else 1) for ep in shadow_episodes
                 if not any(key_of(h) in seen_keys for h in ep["holds"]))
    extras = {"stray_chain_events": stray, "duplicate_entry_keys": duplicate_keys, "other_received": other_received,
              "log_end_ms": log_end,
              "shadow": {"episodes": shadow_episodes, "stray": shadow_stray, "repeated": shadow_repeated, "loose": loose}}
    return entries, episodes, extras


# ----------------------------------------------------------------------------------------------------- labels

def read_labels(path):
    path = Path(path)
    if not path.exists():
        return [], list(LABEL_COLUMNS)
    data = path.read_bytes()
    try:
        text = data.decode("utf-8-sig")
    except UnicodeDecodeError:
        text = data.decode("cp949")  # what Excel on a Korean Windows writes when asked for a plain "CSV"
    reader = csv.DictReader(io.StringIO(text, newline=""))
    fields = list(reader.fieldnames or [])
    rows = [dict(r) for r in reader]
    for col in LABEL_COLUMNS:
        if col not in fields:
            fields.append(col)
    return rows, fields


def apply_labels(entries, rows, offset_h=9):
    """Put scenario / alight time / note on the entries. Returns the list of problems (empty when fine)."""
    by_key = {e["entry_key"]: e for e in entries}
    problems, seen = [], set()
    for i, r in enumerate(rows, 2):
        key = (r.get("entry_key") or "").strip()
        if key in seen:
            problems.append(f"labels.csv {i}행: 진입 {key}가 두 번 나와요. 한 줄만 남겨 주세요.")
            continue
        seen.add(key)
        sc = "".join((r.get("scenario") or "").split())  # "서 있기" is fine
        al = (r.get("alight_at") or "").strip()
        if sc and sc not in SCENARIOS:
            problems.append(f"labels.csv {i}행({key}): 모르는 정답 값 '{sc}'. {', '.join(SCENARIOS)} 중 하나여야 해요.")
            continue
        if al and sc not in VEHICLES:
            problems.append(f"labels.csv {i}행({key}): 하차 시각은 정답이 버스나 지하철일 때만 적어요.")
            continue
        entry = by_key.get(key)
        if entry is None:
            continue  # a row for an entry that is not in this log (yet): keep it, ignore it
        if al:
            ms = parse_alight(al, entry["received_ms"], offset_h)
            if ms is None:
                problems.append(f"labels.csv {i}행({key}): 하차 시각 '{al}'을 읽지 못했어요(예: 14:12 또는 2026-11-21 14:12).")
                continue
            entry["alight_ms"] = ms
        entry["scenario"] = sc or None
        entry["note"] = (r.get("note") or "").strip() or None
    return problems


def write_label_sheet(path, rows, fields, entries):
    """Rewrites the sheet with one row per entry in time order. The informational columns are refreshed; the three the
    user fills in (and any column they added) are kept exactly as written; rows for entries that are not in this log
    stay at the end. Returns how many entries were not in the sheet before."""
    old = {}
    for r in rows:
        old.setdefault((r.get("entry_key") or "").strip(), r)
    known = {e["entry_key"] for e in entries}
    columns = LABEL_COLUMNS + [f for f in fields if f and f not in LABEL_COLUMNS]
    out = []
    for e in entries:
        r = dict(old.get(e["entry_key"], {}))
        r.update(entry_key=e["entry_key"], local_time=e["received_local"], kind=e["kind"], region=e["region"],
                 siblings=e["siblings"], since_registration_s=e["since_registration_s"], registration_reason=e["registration_reason"])
        out.append(r)
    out += [r for r in rows if (r.get("entry_key") or "").strip() not in known]
    buf = io.StringIO(newline="")
    w = csv.DictWriter(buf, fieldnames=columns, lineterminator="\n", extrasaction="ignore")
    w.writeheader()
    for r in out:
        w.writerow({k: ("" if r.get(k) is None else r.get(k)) for k in columns})
    data = ("﻿" + buf.getvalue()).encode("utf-8")
    path = Path(path)
    if not path.exists() or path.read_bytes() != data:
        path.write_bytes(data)
    return sum(1 for e in entries if e["entry_key"] not in old)


def parse_when(text, offset_h, end=False):
    """'YYYY-MM-DD HH:MM[:SS]' -> epoch ms. As the end of a range, a time given to the minute covers that whole minute."""
    tz = dt.timezone(dt.timedelta(hours=offset_h))
    for fmt, span in (("%Y-%m-%d %H:%M:%S", 999), ("%Y-%m-%d %H:%M", 59_999)):
        try:
            t = dt.datetime.strptime(text.strip(), fmt)
        except ValueError:
            continue
        return int(t.replace(tzinfo=tz).timestamp() * 1000) + (span if end else 0)
    raise ValueError(f"시각 '{text}'을 읽지 못했어요(예: \"2026-11-20 09:35\").")


def label_window(root, start, end, scenario, alight=None, note=None, overwrite=False, offset_h=9, labels_path=None):
    """Writes one answer on every entry received from `start` to `end` (both included). A row that already has an
    answer is left alone unless `overwrite`. Returns (rows written, rows skipped)."""
    root = Path(root)
    scenario = "".join(scenario.split())
    if scenario not in SCENARIOS:
        raise ValueError(f"모르는 정답 값 '{scenario}'. {', '.join(SCENARIOS)} 중 하나여야 해요.")
    if alight and scenario not in VEHICLES:
        raise ValueError("하차 시각은 정답이 버스나 지하철일 때만 적어요.")
    lo, hi = parse_when(start, offset_h), parse_when(end, offset_h, end=True)
    if hi < lo:
        raise ValueError("끝 시각이 시작 시각보다 앞이에요.")
    if alight and parse_alight(alight, lo, offset_h) is None:
        raise ValueError(f"하차 시각 '{alight}'을 읽지 못했어요(예: 14:12).")
    merged = root / "merged" / "events.jsonl"
    if not merged.exists():
        raise ValueError(f"{merged} 가 없어요. 먼저 merge 를 하세요.")
    entries, _, _ = build_entries(load_events(merged)[0], offset_h)
    labels_path = Path(labels_path) if labels_path else root / "labels.csv"
    rows, fields = read_labels(labels_path)
    by_key = {(r.get("entry_key") or "").strip(): r for r in rows}
    written = skipped = 0
    for e in entries:
        if not lo <= e["received_ms"] <= hi:
            continue
        r = by_key.get(e["entry_key"])
        if r is None:
            r = {"entry_key": e["entry_key"]}
            rows.append(r)
        if (r.get("scenario") or "").strip() and not overwrite:
            skipped += 1
            continue
        r["scenario"] = scenario
        r["alight_at"] = alight or ""
        if note is not None:
            r["note"] = note
        written += 1
    write_label_sheet(labels_path, rows, fields, entries)
    return written, skipped


# ---------------------------------------------------------------------------------------------- motion reports

def build_motion_reports(events, offset_h=9):
    """One row per OS activity report. `gap_s`: the seconds since the previous report of the same kind (trace.reason:
    `transition` or `poll`). Both kinds can be registered at once (the decisions recorded side by side need both),
    and the time between a report of one kind and one of the other says nothing about either."""
    rows, last_report, last_registered = [], {}, None
    for e in events:
        if e["type"] == "motion_register" and e.get("outcome") == "registered":
            last_registered = e["timeMs"]
        elif e["type"] == "motion_report":
            kind = tr(e).get("reason")
            gap = round((e["timeMs"] - last_report[kind]) / 1000) if kind in last_report else None
            after = last_registered is not None and 0 <= e["timeMs"] - last_registered <= AFTER_REGISTER_MS
            rows.append({"received_ms": e["timeMs"], "received_local": local_str(e["timeMs"], offset_h),
                         "state": e.get("outcome"), "reason": kind, "gap_s": gap, "after_register": after})
            last_report[kind] = e["timeMs"]
    return rows


# ------------------------------------------------------------------------------------------------------ summary

def summarize(events, bad, entries, episodes, extras, motion_rows, merge_info, device, settings, activity, labels_info, offset_h,
              activity_poll=None):
    L = []
    add = L.append
    add("# 기기 기록 개수표 (추출·분류)")
    add("")
    add("`analyze.py classify`가 만든다. **개수만** 담고 버전의 우열은 판단하지 않는다(평가지표는 나중에 정한다). "
        "좌표·지점 id·브랜드 이름은 넣지 않는다.")
    add("")

    # 1. range
    add("## 1. 기록 범위")
    add("")
    if events:
        add(f"- 이벤트 {len(events)}건, 읽지 못한 줄 {bad}건")
        add(f"- 첫 이벤트 {local_str(events[0]['timeMs'], offset_h)}, 마지막 이벤트 {local_str(events[-1]['timeMs'], offset_h)} "
            f"(약 {(events[-1]['timeMs'] - events[0]['timeMs']) / 3.6e6:.1f}시간)")
    if merge_info:
        rows = []
        for p in merge_info["pulls"]:
            rows.append([p["name"], p["lines"], p["new"], p["shared_with_earlier"], p["duplicate_within_pull"],
                         "있음" if p["events_previous_present"] else "없음",
                         "겹치지 않음" if p.get("no_overlap_with_earlier") else ""])
        add("")
        add(md_table(["꺼내기", "줄 수", "새로 들어온 줄", "앞선 꺼내기와 같은 줄", "같은 꺼내기 안 중복", "events.previous", "비고"], rows))
        gap = merge_info.get("install_to_first_event_s")
        if gap is not None:
            add("")
            add(f"- 앱 설치 시각과 첫 이벤트의 차: {gap}초"
                + (" (설치 직후부터 기록이 있어요: 순환으로 사라진 앞부분 없음)" if abs(gap) <= 120 else " (첫 이벤트가 설치보다 한참 뒤예요: 앞부분이 사라졌을 수 있어요)"))
    add("")

    # 2. phone
    add("## 2. 꺼낸 시점의 폰 상태")
    add("")
    if device:
        perms = ", ".join(f"{k}={v}" for k, v in sorted(device.get("permissions", {}).items())) or "(읽지 못함)"
        add(f"- 기종 {device.get('manufacturer', '?')} {device.get('model', '?')}, 안드로이드 {device.get('android', '?')}")
        add(f"- 앱 {device.get('version', '?')}, 디버그 {'예' if device.get('debuggable') else '아니오'}, "
            f"설치 {device.get('first_install', '?')}, 마지막 갱신 {device.get('last_update', '?')}")
        add(f"- 권한: {perms}")
        add(f"- 배터리 최적화 제외 목록에 앱이 {'있음' if device.get('battery_whitelisted') else '없음'}")
        if device.get("pc_epoch") and device.get("phone_epoch"):
            add(f"- 폰 시계 − PC 시계: {int(device['phone_epoch']) - int(device['pc_epoch'])}초")
    if settings:
        add(f"- 선택된 판단 버전(settings.json): {settings.get('motionVariant', '?')}, 한도: 하루 {settings.get('dailyCap', '?')}개, "
            f"간격 {settings.get('gapHours', '?')}시간, 같은 지역 {settings.get('regionHours', '?')}시간")
    # The state kept from transition reports and, in builds that keep it apart, the one kept from the one-minute
    # reports. A pull without the second file is from a build that wrote both kinds into the first (or from a phone
    # that never got a one-minute report): then the first line stays as it always was.
    kinds = ("전환용, ", "주기용, ") if activity_poll else ("", "")
    for kind, name, state in zip(kinds, ("motion_activity.json", "motion_activity_poll.json"), (activity, activity_poll)):
        if state:
            add(f"- OS가 마지막으로 알려 준 상태({kind}{name}): {state.get('state')}, 시작 "
                f"{local_str(state.get('sinceMs'), offset_h)}, 마지막 확인 {local_str(state.get('seenMs'), offset_h)}")
    add("")

    # 3. event types
    add("## 3. 이벤트 종류별 개수")
    add("")
    by_type = Counter(e["type"] for e in events)
    rows = [[CATEGORY.get(t, "기타"), t, c] for t, c in sorted(by_type.items(), key=lambda kv: (CATEGORY.get(kv[0], "기타"), -kv[1]))]
    add(md_table(["분류", "type", "개수"], rows))
    unknown_types = sorted(t for t in by_type if t not in CATEGORY)
    unknown_outcomes = Counter((e["type"], e.get("outcome")) for e in events
                               if e["type"] in KNOWN_OUTCOMES and e.get("outcome") not in KNOWN_OUTCOMES[e["type"]])
    add("")
    add("- 모르는 type: " + (", ".join(unknown_types) if unknown_types else "없음"))
    add("- 모르는 outcome: " + (", ".join(f"{t}={o}({c})" for (t, o), c in sorted(unknown_outcomes.items(), key=str)) if unknown_outcomes else "없음"))
    add("")

    # 4. entries
    add("## 4. 진입 (지오펜스 enter, refresh 제외)")
    add("")
    other = extras["other_received"]
    add(f"- 진입 {len(entries)}건 (OS 이벤트 {len({e['os_event'] for e in entries})}건, 지점 {len({e['region'] for e in entries})}곳). "
        f"refresh 영역 enter {other.get('refresh_enter', 0)}건, exit {other.get('exit', 0)}건, 그 밖 {other.get('other', 0)}건은 진입이 아님")
    add("- 종류: " + ", ".join(f"{k} {v}" for k, v in sorted(Counter(e["kind"] for e in entries).items())))
    sib = Counter()
    per_event = defaultdict(set)
    for e in entries:
        per_event[e["os_event"]].add(e["region"])
    for regions in per_event.values():
        sib[len(regions)] += 1
    add("- OS 이벤트 하나에 함께 들어온 지점 수별 이벤트 수: " + ", ".join(f"{k}곳 {v}건" for k, v in sorted(sib.items())))
    add("")
    days = sorted({e["received_local"][:10] for e in entries})
    variants = sorted({vname(e["variant"]) for e in entries})
    rows = [[d] + [sum(1 for e in entries if e["received_local"][:10] == d and vname(e["variant"]) == v) for v in variants] for d in days]
    add("날짜 × 버전 (진입 수)")
    add("")
    add(md_table(["날짜"] + variants, rows))
    add("")
    add("그 지점의 마지막 등록 후 경과 × 버전 (진입 수). 지오펜스를 다시 등록하면 이미 그 안에 있던 지점은 곧바로 진입 신호가 다시 온다. "
        "그래서 등록 직후의 진입은 실제로 그곳에 도착한 것이 아닐 수 있다. 어느 쪽인지는 기록만으로는 알 수 없다.")
    add("")
    bins = Counter((registration_bin(e["since_registration_s"]), vname(e["variant"])) for e in entries)
    rows = [[b] + [bins[(b, v)] for v in variants] + [sum(bins[(b, v)] for v in variants)]
            for b in REG_BIN_ORDER if any(bins[(b, v)] for v in variants)]
    add(md_table(["마지막 등록 후"] + variants + ["합계"], rows))
    add("")
    attempts_by_reason = Counter(tr(e).get("reason") for e in events if e["type"] == "registration_attempt")
    entry_reasons = Counter(e["registration_reason"] for e in entries if e["since_registration_s"] is not None)
    add("- 등록 시도의 계기: " + (", ".join(f"{r} {c}" for r, c in sorted(attempts_by_reason.items(), key=str)) or "없음")
        + " (`ui_change`는 앱 화면에서 바꾼 것, `refresh_exit`는 갱신 영역을 벗어난 것, `app_update`는 앱 갱신·재부팅)")
    add("- 진입 직전 등록의 계기(진입 수): " + (", ".join(f"{r} {c}" for r, c in sorted(entry_reasons.items(), key=str)) or "없음"))
    repeats = sum(1 for e in entries if e["prev_same_region_s"] is not None
                  and (e["since_registration_s"] is None or e["prev_same_region_s"] < e["since_registration_s"]))
    add(f"- 같은 지점에 등록을 새로 하지 않고 다시 들어온 진입: {repeats}건 (나머지는 모두 그 지점의 마지막 등록 뒤 첫 진입)")
    add("")

    # 5. decision paths
    add("## 5. 판단 경로 × 버전 (진입 수)")
    add("")
    add("판단 경로는 그 진입의 보류 묶음(6절)의 결말을 따른다. 보류가 다른 보류에 합쳐진 진입도 같은 결말로 센다.")
    add("")
    rows = [[f"{p} ({PATH_KO[p]})"] + [sum(1 for e in entries if e["decision_path"] == p and vname(e["variant"]) == v) for v in variants]
            for p in PATH_ORDER if any(e["decision_path"] == p for e in entries)]
    add(md_table(["판단 경로"] + variants, rows))
    reasons = Counter((vname(e["variant"]), e["hold_reason"]) for e in entries if e["hold_reason"])
    if reasons:
        add("")
        add("보류 사유(vehicle_hold의 outcome): " + ", ".join(f"{v}/{r} {c}" for (v, r), c in sorted(reasons.items())))
    add("")

    # 6. episodes
    add("## 6. 보류 묶음 (같은 브랜드·같은 장소의 보류는 하나로 합쳐진다)")
    add("")
    folded = sum(1 for e in entries if e["fold"] == "folded")
    add(f"- 보류 {sum(len(ep['holds']) for ep in episodes)}건이 묶음 {len(episodes)}개로 합쳐짐. 다른 보류에 합쳐져 자기 재확인 줄이 없는 진입 {folded}건")
    add(f"- 보류가 없는데 나온 재확인·결말 이벤트: {extras['stray_chain_events']}건")
    add("")
    ep_rows = Counter()
    for ep in episodes:
        first_variant = vname(tr(ep["holds"][0]).get("variant"))
        outcome = ep["closing"].get("outcome") if ep["closing"] else "-"
        ep_rows[(first_variant, ep["path"], outcome, len(ep["holds"]) > 1)] += 1
    add(md_table(["첫 보류의 버전", "결말", "결말 outcome", "여러 보류가 합쳐짐", "묶음 수"],
                 [[v, f"{p} ({PATH_KO[p]})", o, "예" if m else "아니오", c] for (v, p, o, m), c in sorted(ep_rows.items(), key=str)]))
    add("")

    # 7. readings
    add("## 7. 입력 근거 × 버전 (진입 시점에 읽은 값)")
    add("")
    add("`n/a`는 그 버전이 읽지 않는 값, `no_field`는 기록에 motion 항목이 없던 빌드. 활동 인식 상태는 마지막 확인 후 10분 이내면 신선(fresh), 넘으면 오래됨(stale).")
    add("")
    rows = []
    for v in variants:
        sub = [e for e in entries if vname(e["variant"]) == v]
        sc = Counter(e["steps_class"] for e in sub)
        ac = Counter(e["activity_class"] for e in sub)
        rows.append([v, len(sub), ", ".join(f"{k} {n}" for k, n in sorted(sc.items())), ", ".join(f"{k} {n}" for k, n in sorted(ac.items()))])
    add(md_table(["버전", "진입", "걸음 수(steps)", "활동 인식 상태"], rows))
    # Readings the app really took. The lines recorded side by side repeat one reading once per version: left out.
    reads = [(parse_motion(tr(e).get("motion")), tr(e).get("variant")) for e in events
             if tr(e).get("motion") is not None and e["type"] not in SHADOW_TYPES]
    step_reads = [m for m, _ in reads if m is not None and "steps" in m]
    add("")
    add(f"- 로그 전체에서 steps 값이 적힌 읽기 {len(step_reads)}건 중 양수 {sum(1 for m in step_reads if m['steps'] > 0)}건, 0 {sum(1 for m in step_reads if m['steps'] == 0)}건 (진입·재확인 이벤트 모두)")
    rated = [ep for ep in episodes if ep["steps_per_min"] is not None]
    trusted = [ep for ep in rated if ep["steps_trusted"]]
    add(f"- 첫 재확인에서 분당 걸음을 계산할 수 있던 보류 묶음: {len(rated)}개 (그중 분당 0보 {sum(1 for ep in rated if ep['steps_per_min'] == 0)}개)")
    add(f"- 그중 앱이 걸음으로 판단하는 묶음: {len(trusted)}개 "
        f"(분당 10보 이상 {sum(1 for ep in trusted if ep['steps_per_min'] >= STEP_WALK_PER_MIN)}개, "
        f"센서를 켜 둔 채 2분 이내에 잰 10보 미만 {sum(1 for ep in trusted if ep['steps_per_min'] < STEP_WALK_PER_MIN)}개). "
        "나머지는 걸음을 모르는 것으로 보고 위치로 판단한다. `counting=`이 없는 기록은 걸음 수 수정 전 빌드다.")
    probes = [e for e in events if e["type"] == "step_probe" and tr(e).get("reason") != "service"]
    if probes:
        counted = [parse_motion(tr(e).get("motion")) or {} for e in probes if e.get("outcome") == "counted"]
        add("- 걸음 센서 시험(개발자 설정): " + ", ".join(f"{o} {c}번" for o, c in sorted(Counter(e.get("outcome") for e in probes).items(), key=str))
            + (". 센 걸음/구간: " + ", ".join(f"{m.get('counted')}걸음/{m.get('window')}초" for m in counted[-10:]) if counted else ""))
    add("")

    # 7-1. the one-minute step check
    add("### 1분 걸음 확인 (걸음 수 방식의 첫 재확인)")
    add("")
    add(f"느리거나 속도를 모르는 진입은 {STEP_CHECK_DELAY_MS // 1000}초 뒤에 걸음 수를 다시 읽는다. "
        "`service`는 1분 확인 서비스(포그라운드 서비스)가 한 재확인, `worker`는 예약 작업이 한 재확인이다. 서비스가 없던 빌드의 기록은 모두 `worker`다.")
    add("")
    step_eps = [ep for ep in episodes if ep["holds"][0].get("outcome") == "step_check" and ep["first_check_s"] is not None]
    rows = []
    for by in ("service", "worker"):
        waits = sorted(ep["first_check_s"] for ep in step_eps if ep["first_check_by"] == by)
        if waits:
            rows.append([by, len(waits), sum(1 for w in waits if w <= 90), waits[0], waits[len(waits) // 2], waits[-1]])
    if rows:
        add(md_table(["첫 재확인을 한 쪽", "묶음 수", "90초 안", "가장 빠름(초)", "가운데(초)", "가장 늦음(초)"], rows))
    else:
        add("- 걸음 확인으로 보류된 뒤 재확인까지 간 묶음이 없음")
    add("")
    service = Counter(e.get("outcome") for e in events if e["type"] == "step_service")
    add("- 1분 확인 서비스: " + (", ".join(f"{o} {c}번" for o, c in sorted(service.items(), key=str)) if service else "기록 없음")
        + " (`started` 시작, `refused` 안드로이드가 시작을 막음, `finished` 스스로 끝남, `timeout` 제한 시간에 걸림, `failed` 오류)")
    skipped_reasons = Counter(e.get("outcome") for e in events if e["type"] == "hold_skipped")
    add("- 알림이 나갈 수 없어 걸음 확인을 생략한 진입: " + (", ".join(f"{o} {c}건" for o, c in sorted(skipped_reasons.items(), key=str)) if skipped_reasons else "없음"))
    service_probes = [e for e in events if e["type"] == "step_probe" and tr(e).get("reason") == "service"]
    if service_probes:
        parsed = [(e.get("outcome"), parse_motion(tr(e).get("motion")) or {}) for e in service_probes]
        add("- 1분 확인 시험(개발자 설정): " + ", ".join(f"{o} {c}번" for o, c in sorted(Counter(o for o, _ in parsed).items(), key=str))
            + ". 확인까지 걸린 시간/센 걸음: "
            + ", ".join(f"{m.get('window')}초/{m.get('counted') if m.get('counted') is not None else '-'}걸음" for _, m in parsed[-10:]))
    add("")

    # 7-2. the GPS in the minute after an entry (speed_probe), and the speed from it that an entry's decision waited
    # for (speed_wait). Windows are counted per record: a window belongs to an OS event, and the entry rows repeat an
    # OS event once per region. Waits are counted per OS event. Counts and medians only: nothing is judged here.
    add("### 진입 뒤 GPS 속도 기록")
    add("")
    add(f'디버그 빌드는 개발자 설정의 "진입 때 GPS 속도 기록"이 켜져 있으면 진입 직후 {SPEED_PROBE_WINDOW_MS // 1000}초 동안 GPS를 받아 '
        "요약을 남긴다(`speed_probe`). 이 구간(창)은 OS 이벤트 하나에 하나다. 진입 줄은 지점 수만큼 있으므로 여기서는 기록 단위로 센다. "
        f'개발자 설정의 "GPS 속도로 판단"이 켜져 있으면 진입 판단이 이 속도를 최대 {ENTRY_SPEED_WAIT_MS // 1000}초 기다렸다가 쓴다(`speed_wait`).')
    add("")
    gps = [e for e in events if e["type"] == "speed_probe"]
    gps_outcomes = Counter(e.get("outcome") for e in gps)
    add("- 속도 기록: " + (", ".join(f"{o} {c}번" for o, c in sorted(gps_outcomes.items(), key=str)) if gps_outcomes else "기록 없음")
        + f" (`started` 창 시작, `finished` 위치를 받고 끝남, `no_fix` {SPEED_PROBE_WINDOW_MS // 1000}초 동안 위치 0개, "
          "`interrupted` 중간에 끊김, `refused` 시작하지 못함)")
    if gps:
        gps_ends = [e for e in gps if e.get("outcome") in PROBE_ENDS]
        ended_ids = {tr(e).get("eventId") for e in gps_ends}
        unfinished = sum(1 for e in gps if e.get("outcome") == "started" and tr(e).get("eventId") not in ended_ids)
        add(f"- 끝 기록(`finished`·`no_fix`·`interrupted`)이 없는 `started`: {unfinished}번 (프로세스가 죽었거나, 기록이 끝날 때 아직 재는 중이던 창)")
        numbers = [parse_probe(tr(e).get("motion")) or {} for e in gps_ends]
        add(f"- 끝 기록 {len(numbers)}개 중 속도가 한 번이라도 있던 창: {sum(1 for m in numbers if m.get('speed_n', 0) > 0)}개")
        until = {k: [m[k] for m in numbers if k in m] for k in ("first", "first_speed")}  # seconds, where the record has it
        mid = {k: f"{round(median(v), 2)}초(창 {len(v)}개)" if v else "없음" for k, v in until.items()}
        add(f"- 첫 위치까지 걸린 시간의 중앙값: {mid['first']}, 속도가 있는 첫 위치까지: {mid['first_speed']}")
    # The speed an entry's decision waited for (speed_wait). One wait per OS event: its last line (wait_of).
    wait_records = defaultdict(list)
    for e in events:
        if e["type"] == "speed_wait":
            wait_records[tr(e).get("eventId") or e["_n"]].append(e)  # a line without an event id counts by itself
    speed_waits = [wait_of(records) for records in wait_records.values()]
    wait_outcomes = Counter(outcome for outcome, _ in speed_waits)
    wait_line = ("- 속도 기다림: " + (", ".join(f"{o} {c}번" for o, c in sorted(wait_outcomes.items(), key=str)) if wait_outcomes else "기록 없음")
                 + " (`got` 속도를 받음, `timeout` 받지 못하고 끝남. OS 이벤트 단위로 센다: 한 이벤트에 `speed_wait` 줄이 여럿이면 마지막 줄만 센다)")
    if speed_waits:
        got = [m["waited"] for outcome, m in speed_waits if outcome == "got" and "waited" in m]
        wait_line += (". `got`의 `waited`(진입을 받고 속도를 얻기까지 걸린 시간) 중앙값: "
                      + (f"{round(median(got), 2)}초({len(got)}번)" if got else "없음") + f", `timeout`: {wait_outcomes['timeout']}번")
    add(wait_line)
    add("")

    # 7-3. the decisions recorded side by side: what every version would have done at an entry (shadow_entry) and the
    # steps counted in the minute after it (shadow_step_check). Counted per OS event (the entry rows repeat an OS
    # event once per region), by the event's last bundle and its last step line. Then what became of each version's
    # shadow holds (shadow_hold, shadow_recheck, shadow_alert, shadow_drop, shadow_error), counted per entry row.
    # Counts only: nothing is judged here.
    add("### 판단 방식 동시 기록")
    add("")
    shadow_records, check_records = defaultdict(list), defaultdict(list)
    hold_lines = []  # every line of the shadow holds
    for e in events:
        if e["type"] == "shadow_entry":
            shadow_records[tr(e).get("eventId")].append(e)
        elif e["type"] == "shadow_step_check":
            check_records[tr(e).get("eventId")].append(e)
        elif e["type"] in SHADOW_HOLD_TYPES:
            hold_lines.append(e)
    if not shadow_records and not check_records and not hold_lines:
        add("- 동시 기록 없음")
    else:
        add('디버그 빌드는 개발자 설정의 "네 방식 판단 함께 기록"이 켜져 있으면 진입마다 네 방식의 진입 판단을 방식마다 한 줄씩 남긴다(`shadow_entry`). '
            f"약 {SPEED_PROBE_WINDOW_MS // 1000}초 뒤에는 그동안 센 걸음을 한 줄 남긴다(`shadow_step_check`). 실제 알림은 고른 방식 하나만 보낸다. "
            "여기서는 OS 이벤트 단위로 센다(지점 행 단위가 아니다). 한 이벤트에 묶음이 여럿이면 마지막 묶음만, 걸음 줄이 여럿이면 마지막 줄만 센다. "
            "보류 뒤의 결말은 방식마다 가상 보류로 따라간다. 가상 보류는 알림을 보내지 않고 알림 한도도 보지 않는다.")
        add("")
        entry_events = list(dict.fromkeys(e["_eid"] for e in entries))  # every OS event with an entry row, once
        bundles = [shadow_bundle(shadow_records[eid]) for eid in entry_events if eid in shadow_records]
        add(f"- 동시 기록이 있는 OS 이벤트: {len(bundles)}건 (진입 OS 이벤트 {len(entry_events)}건 중)")
        known = set(entry_events)
        loose = sum(len(records) for by_event in (shadow_records, check_records)
                    for eid, records in by_event.items() if eid not in known) + extras["shadow"]["loose"]
        if loose:
            add(f"- 진입 줄이 없는 OS 이벤트의 동시 기록 {loose}줄은 세지 않음")
        decided = Counter((v, str(line.get("outcome"))) for bundle in bundles for v, line in bundle.items())
        if decided:
            versions = ([v for v in SHADOW_COLUMNS if any(k[0] == v for k in decided)]
                        + sorted({k[0] for k in decided} - set(SHADOW_COLUMNS)))
            first = ["alert_now", "check_steps"]
            held = sorted({k[1] for k in decided if k[1].startswith("hold:")})
            others = sorted({k[1] for k in decided} - set(first) - set(held))
            add("")
            add("방식 × 진입 판단 (OS 이벤트 수). `alert_now` 바로 알림, `check_steps` 1분 뒤 걸음 확인을 위해 보류, `hold:<이유>` 보류.")
            add("")
            add(md_table(["방식"] + first + held + others,
                         [[v] + [decided[(v, o)] for o in first + held + others] for v in versions]))
            add("")
        whole = [b for b in bundles if all(v in b for v in SHADOW_COLUMNS)]
        same = sum(1 for b in whole if len({b[v].get("outcome") for v in SHADOW_COLUMNS}) == 1)
        add(f"- 네 방식의 판단이 모두 같았던 이벤트 {same}건, 달랐던 이벤트 {len(whole) - same}건"
            + (f", 네 방식의 줄이 다 있지는 않은 이벤트 {len(bundles) - len(whole)}건" if len(bundles) != len(whole) else ""))
        checks = Counter(step_check_of(check_records[eid])[0] for eid in entry_events if eid in check_records)
        add("- 1분 뒤 걸음(`shadow_step_check`): "
            + (", ".join(f"{o} {c}건" for o, c in sorted(checks.items(), key=str)) if checks else "기록 없음")
            + f" (`walking` 분당 {STEP_WALK_PER_MIN}보 이상, `few` 그보다 적음, `unknown` 알 수 없음, `interrupted` 1분을 채우기 전에 끊김)")
        mismatched = sum(1 for e in entries if "shadow_mismatch" in (e["flags"] or ""))
        add(f"- 실제 방식의 줄과 실제 동작이 다른 진입(`shadow_mismatch`): {mismatched}건 "
            "(지점 행 단위. 대상 지점을 찾지 못해 보류가 되지 않은 진입은 다르게 보일 수 있다)")
        # What became of every version's shadow holds. Per entry row: a hold belongs to a region, not to an OS event.
        if not hold_lines:
            add("- 가상 보류 기록 없음")
        else:
            sh = extras["shadow"]
            held = [e for e in hold_lines if e["type"] == "shadow_hold"]
            no_target = sum(1 for e in held if e.get("outcome") == SHADOW_NO_TARGET)
            add(f"- 가상 보류(`shadow_hold`) {len(held) - no_target}줄이 방식별 묶음 {len(sh['episodes'])}개로 합쳐짐 "
                f"(같은 방식 안에서 같은 브랜드·같은 장소의 보류는 하나). 대상 지점을 찾지 못한 `{SHADOW_NO_TARGET}` {no_target}줄은 보류가 아니라 바로 알림")
            add("")
            add("방식 × 가상 결말 (진입 행 수). `ALERT_NOW` 바로 알림, `HOLD_ALERT` 보류 뒤 알림, `HOLD_DISCARD` 보류 뒤 버림, "
                f"`HOLD_OPEN` 보류 중에 기록이 끝남, `HOLD_LOST` 결말 줄 없이 {PENDING_MAX_MS // 60000}분이 지남, `HOLD_CUT` 기록 스위치를 꺼서 끊김, "
                "`NO_HOLD` 보류로 판단했는데 그 지점의 가상 보류 줄이 없음(이 기능이 없던 빌드의 기록). "
                "그 방식의 동시 기록 줄이 없는 진입은 어느 칸에도 들어가지 않는다.")
            add("")
            ends = Counter((v, e[kind_col]) for e in entries for v, (kind_col, _) in END_COLUMNS.items())
            add(md_table(["방식"] + END_ORDER, [[v] + [ends[(v, k)] for k in END_ORDER] for v in END_COLUMNS]))
            add("")
            add("방식 × 알림까지 걸린 시간 (진입 행 수). 진입을 받은 시각부터 그 방식이 알렸을 시각까지이고, `ALERT_NOW`와 `HOLD_ALERT`인 진입만 넣는다. "
                "한 묶음에 합쳐진 진입은 저마다 자기 진입 시각부터 잰다. "
                f"바로 알리는 진입도 GPS 속도를 최대 {ENTRY_SPEED_WAIT_MS // 1000}초 기다리므로 첫 구간은 {END_BINS[0][1]}초까지다.")
            add("")
            took = Counter((v, end_bin(e[seconds_col])) for e in entries for v, (kind_col, seconds_col) in END_COLUMNS.items()
                           if e[kind_col] in END_ALERTS and e[seconds_col] is not None)
            add(md_table(["방식"] + END_BIN_ORDER, [[v] + [took[(v, b)] for b in END_BIN_ORDER] for v in END_COLUMNS]))
            add("")
            add(f"- 열린 가상 보류 없이 나온 재확인·알림·버림 줄(짝 없는 줄): {sh['stray']}줄 "
                f"(그중 끝난 묶음의 마지막 줄과 같은 보류의 줄 {sh['repeated']}줄: 결과를 저장하기 전에 프로세스가 죽으면 같은 줄이 다시 쓰인다)")
            errors = Counter(e.get("outcome") for e in hold_lines if e["type"] == "shadow_error")
            add("- 가상 보류 처리 오류(`shadow_error`): " + (", ".join(f"{o} {c}번" for o, c in sorted(errors.items(), key=str)) if errors else "없음")
                + " (`store` 저장, `read` 값 읽기, `schedule` 예약, `pass` 재확인)")
            end_mismatched = sum(1 for e in entries if "shadow_end_mismatch" in (e["flags"] or "").split(";"))
            add(f"- 실제 방식의 가상 결말이 실제 결말과 다른 진입(`shadow_end_mismatch`): {end_mismatched}건 "
                "(지점 행 단위. 바로 알림·보류 뒤 알림·보류 뒤 버림끼리만 비교한다. 걸음 확인 생략, 결말이 기록에 없는 보류, "
                "스위치로 끊긴 보류는 비교하지 않는다)")
    add("")

    # 8. delivery
    add("## 8. 전달")
    add("")
    add("알림 시도 1번 = 즉시 알림 결정 진입 1건, 또는 알림 결정으로 끝난 보류 묶음 1개. **실제로 뜬 알림 수는 이 표의 '게시'다.**")
    add("")
    cats = ["posted", "blocked", "suppressed", "none"]
    attempts = alert_attempts(entries, episodes)
    rows = [[v, sum(1 for a in attempts if a[0] == v)] + [sum(1 for a in attempts if a[0] == v and a[1] == c) for c in cats]
            for v in sorted({a[0] for a in attempts})]
    add(md_table(["버전", "알림 시도", "게시", "막힘", "억제", "없음"], rows))
    reasons = Counter((a[1], a[2]) for a in attempts if a[1] != "none")
    add("")
    add("시도별 전달 이유: " + (", ".join(f"{d}/{r} {c}" for (d, r), c in sorted(reasons.items(), key=str)) or "없음"))
    add("")
    add("진입 단위로 본 전달. 다른 보류에 합쳐진 진입은 묶음의 결과를 함께 가지므로 '게시'가 실제 알림 수보다 많을 수 있다.")
    add("")
    rows = []
    for v in variants:
        sub = [e for e in entries if vname(e["variant"]) == v]
        rows.append([v, len(sub)] + [sum(1 for e in sub if e["delivery"] == c) for c in cats])
    add(md_table(["버전", "진입", "게시", "막힘", "억제", "없음"], rows))
    add("")
    limits = Counter((e["limit"].get("dailyCap"), e["limit"].get("minGapHours"), e["limit"].get("regionLimitHours"))
                     for e in events if e["type"] in ("notification_request", "notification_suppressed") and e.get("limit"))
    add("한도 판단이 남은 알림 시도의 설정(하루 상한, 간격 시간, 같은 지역 시간)별 개수: "
        + (", ".join("(" + ", ".join("-" if x is None else str(x) for x in k) + f") {n}" for k, n in sorted(limits.items(), key=str)) or "없음")
        + ". `-`는 그 항목이 기록되지 않던 빌드.")
    add("")

    # 9. OS reports
    add("## 9. OS 활동 보고")
    add("")
    reg = Counter((e.get("outcome"), tr(e).get("reason")) for e in events if e["type"] == "motion_register")
    add("- 등록 결과: " + (", ".join(f"{o}/{r} {c}" for (o, r), c in sorted(reg.items(), key=str)) or "없음"))
    rep = Counter((r["state"], r["reason"]) for r in motion_rows)
    add("- 보고: " + (", ".join(f"{s}/{r} {c}" for (s, r), c in sorted(rep.items(), key=str)) or "없음")
        + f" (등록 직후 {AFTER_REGISTER_MS // 1000}초 안의 보고 {sum(1 for r in motion_rows if r['after_register'])}건: 등록 때의 현재 상태를 받은 것이라 실제 전환이 아닐 수 있음)")
    add("- 보고 줄의 시각은 앱이 받은 시각이다. 저장 조건(걷기·달리기·도보·차량·정지, 주기 갱신은 확신도 51 이상)을 통과한 보고만 남는다.")
    add("")

    # 10. labels
    add("## 10. 정답 라벨")
    add("")
    labeled = [e for e in entries if e["scenario"]]
    add(f"- 라벨 있음 {len(labeled)}건, 없음 {len(entries) - len(labeled)}건 (시트: {labels_info})")
    if labeled:
        add("")
        add("버전 × 정답 × 판단 경로 (진입 수)")
        add("")
        keys = sorted({(vname(e["variant"]), e["scenario"]) for e in labeled})
        paths = [p for p in PATH_ORDER if any(e["decision_path"] == p for e in labeled)]
        rows = [[v, s] + [sum(1 for e in labeled if vname(e["variant"]) == v and e["scenario"] == s and e["decision_path"] == p) for p in paths]
                for v, s in keys]
        add(md_table(["버전", "정답"] + paths, rows))
        # The shadow ends against the answers: per version, whatever version ran for real at the entry.
        ended = [e for e in labeled if any(e[kind_col] is not None for kind_col, _ in END_COLUMNS.values())]
        if ended:
            add("")
            add("### 네 방식의 결말 × 정답")
            add("")
            add("방식마다 가상 결말(`end_*` 열)을 정답별로 센다(진입 행 수). 그 방식의 가상 결말이 없는 진입은 넣지 않는다. "
                "가상 보류는 알림 한도를 보지 않으므로 실제로 뜬 알림 수와는 다르다. "
                "`안 끝남`은 `HOLD_OPEN`·`HOLD_LOST`·`HOLD_CUT`·`NO_HOLD`를 합친 수다.")
            told = Counter((v, e["scenario"], end_against_answer(e, v)) for e in ended for v in END_COLUMNS)
            for names, columns, note in (
                (VEHICLES, ["내리기 전 알림", "내린 뒤 알림", "알림(하차 시각 없음)", "알림 없음(버림)", "안 끝남"],
                 "버스·지하철. 그 방식이 알렸을 시각(진입을 받은 시각 + `end_s_*`)이 하차 시각보다 앞이면 내리기 전, 아니면 내린 뒤다. "
                 "하차 시각을 적지 않은 진입의 알림은 따로 센다."),
                ([s for s in SCENARIOS if s not in VEHICLES], ["알림", "알림 없음(버림)", "안 끝남"], "걷기·서있기."),
            ):
                rows = [[v, s] + [told[(v, s, c)] for c in columns] for s in names for v in END_COLUMNS
                        if any(told[(v2, s, c)] for v2 in END_COLUMNS for c in columns)]
                if rows:
                    add("")
                    add(note)
                    add("")
                    add(md_table(["방식", "정답"] + columns, rows))
    add("")

    # 11. quality
    add("## 11. 품질 경고")
    add("")
    warn = []
    if bad:
        warn.append(f"읽지 못한 줄 {bad}건")
    if merge_info:
        for p in merge_info["pulls"]:
            if p.get("no_overlap_with_earlier"):
                warn.append(f"꺼내기 {p['name']}는 앞선 꺼내기와 겹치는 줄이 없어요: 사이 기록이 순환으로 사라졌을 수 있어요")
            if p["truncated_tail"]:
                warn.append(f"꺼내기 {p['name']}: 끊긴 마지막 줄 {p['truncated_tail']}건을 버렸어요")
        first = merge_info["pulls"][0]
        if first["events_previous_present"] and (merge_info.get("install_to_first_event_s") is None or abs(merge_info["install_to_first_event_s"]) > 120):
            warn.append("첫 꺼내기에 events.previous.jsonl이 이미 있었고 첫 이벤트가 설치 직후가 아니에요: 앞부분이 이미 사라졌을 수 있어요")
    missing = sum(1 for e in entries if e["variant"] is None)
    if missing:
        warn.append(f"버전 값이 없는 진입 {missing}건(trace.variant가 없던 빌드)")
    if step_reads and not any(m["steps"] > 0 for m in step_reads):
        warn.append(f"steps 값이 양수인 읽기가 0건이에요(읽기 {len(step_reads)}건 모두 0): 걸음 수 센서 값이 이 기록에는 없어요")
    stale = sum(1 for e in entries if e["activity_class"] in ("none", "stale"))
    act = sum(1 for e in entries if e["activity_class"] in ("none", "stale", "fresh"))
    if act:
        warn.append(f"활동 인식 상태를 읽는 진입 {act}건 중 신선한 상태가 없던 진입 {stale}건(없음 {sum(1 for e in entries if e['activity_class'] == 'none')}, 오래됨 {sum(1 for e in entries if e['activity_class'] == 'stale')})")
    on_screen = sum(1 for a in attempts if a[2] == "app_on_screen")
    if on_screen:
        warn.append(f"앱이 화면에 켜져 있어 억제된 알림 시도 {on_screen}번(전체 시도 {len(attempts)}번)")
    perm = sum(1 for e in events if e["type"] == "motion_register" and e.get("outcome") == "permission_missing")
    if perm:
        warn.append(f"활동 인식 등록이 권한 없음(permission_missing)으로 끝난 횟수 {perm}번")
    changed = sum(1 for e in entries if "variant_changed" in (e["flags"] or ""))
    if changed:
        warn.append(f"보류 도중 판단 버전이 바뀐 진입 {changed}건")
    nr = sum(1 for e in entries if e["decision_path"] == "NO_RECORD")
    if nr:
        warn.append(f"판단 이벤트가 하나도 없는 진입 {nr}건")
    if extras["duplicate_entry_keys"]:
        warn.append(f"같은 (OS 이벤트, 지점)의 진입 줄이 겹친 {extras['duplicate_entry_keys']}건")
    if merge_info is None:
        warn.append("merge.json이 없어 꺼내기 정보를 못 읽었어요")
    for w in warn:
        add(f"- {w}")
    if not warn:
        add("- 없음")
    add("")
    return "\n".join(L)


# ----------------------------------------------------------------------------------------------------- classify

def read_json_file(path):
    try:
        return json.loads(Path(path).read_text(encoding="utf-8"))
    except (OSError, ValueError):
        return None


def classify(root, offset_h=9, labels_path=None):
    root = Path(root)
    merged = root / "merged" / "events.jsonl"
    if not merged.exists():
        raise SystemExit(f"{merged} 가 없어요. 먼저 merge 를 하세요.")
    events, bad = load_events(merged)
    entries, episodes, extras = build_entries(events, offset_h)
    motion_rows = build_motion_reports(events, offset_h)

    labels_path = Path(labels_path) if labels_path else root / "labels.csv"
    rows, fields = read_labels(labels_path)
    problems = apply_labels(entries, rows, offset_h)
    if problems:
        for p in problems:
            print(p, file=sys.stderr)
        print("정답 라벨을 고친 뒤 다시 실행해 주세요. (결과 파일은 만들지 않았어요)", file=sys.stderr)
        return 2
    try:
        added = write_label_sheet(labels_path, rows, fields, entries)
    except OSError as err:
        added = 0
        print(f"라벨 시트를 쓰지 못했어요({err}). 엑셀에서 열려 있으면 닫아 주세요.", file=sys.stderr)

    out = root / "out"
    out.mkdir(parents=True, exist_ok=True)
    write_csv(out / "entries.csv", ENTRY_COLUMNS, [[e[c] for c in ENTRY_COLUMNS] for e in entries])
    write_csv(out / "motion_reports.csv", ["received_ms", "received_local", "state", "reason", "gap_s", "after_register"],
              [[r["received_ms"], r["received_local"], r["state"], r["reason"], r["gap_s"], r["after_register"]] for r in motion_rows])
    write_csv(out / "keys.local.csv", ["entry_key", "event_id", "region_id", "group", "region", "os_event"],
              [[e["entry_key"], e["_eid"], e["_rid"], e["group"], e["region"], e["os_event"]] for e in entries])

    merge_info = read_json_file(root / "merged" / "merge.json")
    pulls = find_pulls(root)
    device = settings = activity = activity_poll = None
    if pulls:
        latest = pulls[-1]
        dev = latest / "device.txt"
        device = parse_device(dev.read_text(encoding="utf-8", errors="replace")) if dev.exists() else None
        settings = read_json_file(latest / "raw" / "files" / "store" / "settings.json")
        activity = read_json_file(latest / "raw" / "files" / "store" / "motion_activity.json")
        activity_poll = read_json_file(latest / "raw" / "files" / "store" / "motion_activity_poll.json")
    summary = summarize(events, bad, entries, episodes, extras, motion_rows, merge_info, device, settings, activity,
                        labels_path.name + (f", 새 행 {added}개" if added else ""), offset_h, activity_poll)
    (out / "summary.md").write_text(summary, encoding="utf-8")
    print(f"진입 {len(entries)}건, 보류 묶음 {len(episodes)}개, OS 보고 {len(motion_rows)}건 → {out}")
    return 0


# ---------------------------------------------------------------------------------------------------------- cli

def main(argv=None):
    for stream in (sys.stdout, sys.stderr):
        if hasattr(stream, "reconfigure"):
            stream.reconfigure(encoding="utf-8")
    ap = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    sub = ap.add_subparsers(dest="cmd", required=True)
    for name in ("pull", "merge", "classify", "all", "label"):
        p = sub.add_parser(name)
        p.add_argument("--root", default=str(ROOT_DEFAULT), help="기록을 두는 폴더(기본: 저장소의 field-run)")
        p.add_argument("--utc-offset", type=float, default=9, help="로컬 시각의 UTC 차이(시간, 기본 9=한국)")
        if name == "pull":
            p.add_argument("--serial", required=True, help="adb 시리얼(필수, 기본값 없음)")
            p.add_argument("--out", help="새 폴더 이름(기본: root/날짜-시각)")
            p.add_argument("--adb", help="adb 실행 파일 경로")
            p.add_argument("--package", default=PACKAGE)
        if name in ("classify", "all", "label"):
            p.add_argument("--labels", help="정답 라벨 시트(기본: root/labels.csv)")
        if name == "label":
            p.add_argument("--from", dest="start", required=True, help='구간 시작, 예: "2026-11-20 09:35"')
            p.add_argument("--to", dest="end", required=True, help="구간 끝(분까지만 적으면 그 1분을 포함)")
            p.add_argument("--scenario", required=True, help="걷기, 버스, 지하철, 서있기 중 하나")
            p.add_argument("--alight", help="하차 시각(버스·지하철만), 예: 09:41")
            p.add_argument("--note", help="메모")
            p.add_argument("--overwrite", action="store_true", help="이미 적힌 정답도 바꾼다")
    args = ap.parse_args(argv)
    if args.cmd == "label":
        try:
            written, skipped = label_window(args.root, args.start, args.end, args.scenario, args.alight, args.note,
                                            args.overwrite, args.utc_offset, args.labels)
        except ValueError as err:
            print(err, file=sys.stderr)
            return 2
        print(f"라벨: {written}건 적음, 이미 적혀 있어 건너뜀 {skipped}건")
        return classify(args.root, args.utc_offset, args.labels)
    if args.cmd == "pull":
        out, info = pull(args.serial, args.root, args.out, args.adb, args.package)
        print(f"저장: {out} (events.previous 있음: {info['events_previous_present']}, 시계 차 {info['clock_skew_s']}초, 없던 파일 {info['absent']})")
        return 0
    if args.cmd in ("merge", "all"):
        rep = merge(args.root, args.utc_offset)
        print(f"병합: 이벤트 {rep['events']}건, 꺼내기 {len(rep['pulls'])}번")
    if args.cmd in ("classify", "all"):
        return classify(args.root, args.utc_offset, getattr(args, "labels", None))
    return 0


if __name__ == "__main__":
    sys.exit(main())
