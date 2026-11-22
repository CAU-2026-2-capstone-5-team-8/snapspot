"""Tests for analyze.py on made-up logs. Run: py -I -m unittest discover -s docs/motion/analysis

Every coordinate, id and brand here is invented. The last test also reads the local field-run/ log when there is one
(it is git-ignored) to check that nothing private reaches the shareable output.
"""
import contextlib
import csv
import io
import json
import re
import shutil
import sys
import tarfile
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import analyze as A  # noqa: E402

T0 = 1_800_000_000_000          # 2027-01-15 17:00:00 in Korea
LAT, LON = 12.345678, 98.765432  # must never reach the shareable output
LIMIT = {"kind": "coupon", "urgent": False, "urgentQuota": False, "normalToday": 3, "urgentToday": 0, "sinceLastMin": 10,
         "nearestM": 100, "coupons": 1, "places": 0, "regionLimitHours": 16, "dailyCap": 3, "minGapHours": 3}


def region(brand, n):
    return f"b|{brand}|{n}"


class Log:
    """Builds lines in the shape the app writes: every HistoryEvent field present, nulls included."""

    def __init__(self):
        self.events = []

    def add(self, type_, at, outcome=None, limit=None, **trace):
        t = {"attemptId": None, "eventId": None, "regionId": None, "reason": None, "retry": 0, "workerId": None,
             "attribution": None, "location": None, "variant": None, "motion": None}
        t.update(trace)
        self.events.append({"version": 1, "timeMs": T0 + int(at * 1000), "elapsedMs": 5_000_000 + int(at * 1000),
                            "sessionId": "session-1", "bootCount": 1, "type": type_, "trace": t, "outcome": outcome,
                            "regionIds": None, "brand": None, "code": None, "limit": limit})
        return self

    def received(self, eid, rid, at, outcome="enter", speed=None):
        loc = {"latitude": LAT, "longitude": LON, "timeMs": T0 + int(at * 1000) - 2000, "elapsedMs": 1,
               "accuracyM": 15.0, "speedMps": speed}
        return self.add("geofence_received", at, outcome, eventId=eid, regionId=rid, reason="os_event", location=loc)

    def start(self, eid, at, kind="geofence"):
        return self.add("worker_start", at, kind, eventId=eid if kind == "geofence" else None,
                        reason="geofence" if kind == "geofence" else "vehicle_recheck")

    def hold(self, eid, rid, at, variant="steps60", motion="steps=0", reason="step_check"):
        return self.add("vehicle_hold", at, reason, eventId=eid, regionId=rid, variant=variant, motion=motion)

    def recheck(self, eid, rid, at, outcome, variant="steps60", motion="steps=0"):
        return self.add("vehicle_recheck", at, outcome, eventId=eid, regionId=rid, reason="vehicle_recheck",
                        variant=variant, motion=motion)

    def settled(self, eid, rid, at, outcome="request_accepted"):
        return self.add("vehicle_settled", at, outcome, eventId=eid, regionId=rid, reason="vehicle_recheck")

    def discarded(self, eid, rid, at, outcome="expired"):
        return self.add("vehicle_discarded", at, outcome, eventId=eid, regionId=rid, reason="vehicle_recheck")

    def request(self, eid, rid, at, variant="activity", motion="none", limit=None):
        return self.add("notification_request", at, "geofence", limit, eventId=eid, regionId=rid, variant=variant, motion=motion)

    def suppressed(self, eid, rid, at, reason, variant="activity", motion="none", limit=None):
        return self.add("notification_suppressed", at, reason, limit, eventId=eid, regionId=rid, variant=variant, motion=motion)

    def result(self, eid, rid, at, outcome="request_accepted"):
        return self.add("notification_result", at, outcome, eventId=eid, regionId=rid)

    def registered(self, at, ids, reason="ui_change", outcome="succeeded"):
        self.add("registration_result", at, outcome, reason=reason)
        self.events[-1]["regionIds"] = list(ids)
        return self

    def lines(self):
        return [json.dumps(e, ensure_ascii=False) for e in self.events]


DEVICE = """pc_epoch=1800000100
phone_epoch=1800000101
ro.product.manufacturer=acme
ro.product.model=TEST-1
ro.build.version.release=14
ro.build.version.sdk=34
--- package ---
    versionName=0.2.0
    flags=[ DEBUGGABLE HAS_CODE ]
    lastUpdateTime=2027-01-15 16:00:00
      firstInstallTime=2027-01-15 16:59:50
        android.permission.ACTIVITY_RECOGNITION: granted=true, flags=[ USER_SET ]
--- deviceidle whitelist ---
"""


def write_pull(root, name, lines, previous=None, device=DEVICE, tail=""):
    gd = Path(root) / name / "raw" / "files" / "geofence-debug"
    gd.mkdir(parents=True)
    (gd / "events.jsonl").write_text("".join(x + "\n" for x in lines) + tail, encoding="utf-8")
    if previous is not None:
        (gd / "events.previous.jsonl").write_text("".join(x + "\n" for x in previous), encoding="utf-8")
    if device:
        (Path(root) / name / "device.txt").write_text(device, encoding="utf-8")


class Case(unittest.TestCase):
    def setUp(self):
        self.root = Path(tempfile.mkdtemp(prefix="analyze-test-"))
        self.addCleanup(shutil.rmtree, self.root, True)

    def built(self, log):
        """(entries by region id, episodes, extras) straight from the builder."""
        path = self.root / "one.jsonl"
        path.write_text("".join(x + "\n" for x in log.lines()), encoding="utf-8")
        events, bad = A.load_events(path)
        self.assertEqual(0, bad)
        entries, episodes, extras = A.build_entries(events)
        return {e["_rid"]: e for e in entries}, episodes, extras

    def run_all(self, log=None, labels=None):
        if log is not None:
            write_pull(self.root, "20270115-170000", log.lines())
        with contextlib.redirect_stdout(io.StringIO()), contextlib.redirect_stderr(io.StringIO()) as err:
            A.merge(self.root)
            code = A.classify(self.root, labels_path=labels)
        return code, err.getvalue()

    def csv_rows(self, rel):
        with open(self.root / rel, encoding="utf-8-sig", newline="") as fh:
            return list(csv.DictReader(fh))


class DecisionPaths(Case):
    def test_every_path(self):
        log = Log()
        # alert at once, posted
        now = region("b1", 1)
        log.received("ev-now", now, 0).start("ev-now", 0.2)
        log.request("ev-now", now, 0.5, motion="activity=walking;age=30s;prev=still;since=40s").result("ev-now", now, 0.6)
        # alert at once, stopped by a limit: the decision is still "alert now"
        cap = region("b2", 1)
        log.received("ev-cap", cap, 10).start("ev-cap", 10.2).suppressed("ev-cap", cap, 10.5, "daily_cap", limit=LIMIT)
        # held, then alerted at the second recheck
        held = region("b3", 1)
        log.received("ev-held", held, 100).start("ev-held", 100.2).hold("ev-held", held, 100.5)
        log.start(None, 160, "recheck").recheck("ev-held", held, 161, "recheck")
        log.start(None, 340, "recheck").recheck("ev-held", held, 341, "alert", motion="none")
        log.request("ev-held", held, 341.2, variant="steps60").result("ev-held", held, 341.3).settled("ev-held", held, 341.4)
        # held, then dropped after 30 minutes
        drop = region("b4", 1)
        log.received("ev-drop", drop, 400).start("ev-drop", 400.2).hold("ev-drop", drop, 400.5)
        log.recheck("ev-drop", drop, 580, "recheck").recheck("ev-drop", drop, 2300, "drop").discarded("ev-drop", drop, 2300.1)
        # held, then dropped for being too far away
        far = region("b5", 1)
        log.received("ev-far", far, 500).start("ev-far", 500.2).hold("ev-far", far, 500.5, reason="speed_above_threshold")
        log.recheck("ev-far", far, 680, "drop").discarded("ev-far", far, 680.1, "outside_recheck_range")
        # held, and never heard of again although the log goes on for more than 30 minutes
        lost = region("b6", 1)
        log.received("ev-lost", lost, 600).start("ev-lost", 600.2).hold("ev-lost", lost, 600.5)
        # nothing but the receipt and the worker
        none = region("b7", 1)
        log.received("ev-none", none, 700).start("ev-none", 700.2)
        # held right at the end of the log
        open_ = region("b8", 1)
        log.received("ev-open", open_, 3000).start("ev-open", 3000.2).hold("ev-open", open_, 3000.5)

        by, episodes, extras = self.built(log)
        self.assertEqual({now: "ALERT_NOW", cap: "ALERT_NOW", held: "HOLD_ALERT", drop: "HOLD_DISCARD", far: "HOLD_DISCARD",
                          lost: "HOLD_LOST", none: "NO_RECORD", open_: "HOLD_OPEN"},
                         {rid: e["decision_path"] for rid, e in by.items()})
        self.assertEqual(("posted", "request_accepted"), (by[now]["delivery"], by[now]["delivery_reason"]))
        self.assertEqual(("suppressed", "daily_cap"), (by[cap]["delivery"], by[cap]["delivery_reason"]))
        self.assertEqual((3, 3, 16), (by[cap]["limit_daily_cap"], by[cap]["limit_gap_h"], by[cap]["limit_region_h"]))
        self.assertEqual(("posted", "request_accepted"), (by[held]["delivery"], by[held]["delivery_reason"]))
        self.assertEqual(T0 + 341_000, by[held]["decided_ms"])          # the recheck that said "alert"
        self.assertEqual(240.8, by[held]["decision_delay_s"])           # from this entry's worker start
        self.assertEqual(1, by[held]["episode_rechecks"])
        self.assertEqual(0.0, by[held]["steps_per_min"])                # 0 steps between the hold and the first recheck
        self.assertEqual("speed_above_threshold", by[far]["hold_reason"])
        self.assertEqual("none", by[drop]["delivery"])
        self.assertIn("no_record", by[none]["flags"])
        self.assertEqual(0, extras["stray_chain_events"])
        self.assertEqual(5, len(episodes))
        self.assertEqual(3, len(A.alert_attempts(list(by.values()), episodes)))  # two at once, one after a hold

    def test_blocked_and_on_screen(self):
        log = Log()
        a, b = region("b1", 1), region("b2", 1)
        log.received("e1", a, 0).start("e1", 0.1).request("e1", a, 0.2).result("e1", a, 0.3, "permission_blocked")
        log.received("e2", b, 5).start("e2", 5.1).suppressed("e2", b, 5.2, "app_on_screen")
        by, _, _ = self.built(log)
        self.assertEqual(("blocked", "permission_blocked"), (by[a]["delivery"], by[a]["delivery_reason"]))
        self.assertEqual(("suppressed", "app_on_screen"), (by[b]["delivery"], by[b]["delivery_reason"]))
        self.assertEqual("ALERT_NOW", by[b]["decision_path"])

    def test_places_and_refresh(self):
        log = Log()
        log.received("e1", "place-777", 0).start("e1", 0.1).request("e1", "place-777", 0.2).result("e1", "place-777", 0.3)
        log.received("e2", "refresh", 10, "exit").received("e3", "refresh", 20, "enter").received("e4", region("b1", 1), 30, "exit")
        by, _, extras = self.built(log)
        self.assertEqual(["place-777"], list(by))
        self.assertEqual("place", by["place-777"]["kind"])
        self.assertEqual({"exit": 2, "refresh_enter": 1}, dict(extras["other_received"]))


class Grouping(Case):
    def test_regions_of_one_os_event_are_separate_entries(self):
        log = Log()
        a1, a2, b9 = region("brandA", 1), region("brandA", 2), region("brandB", 9)
        for rid in (a1, a2, b9):
            log.received("ev", rid, 0)
        log.start("ev", 0.2)
        log.request("ev", a1, 0.3).result("ev", a1, 0.4)
        log.suppressed("ev", a2, 0.5, "brand_cooldown")
        log.hold("ev", b9, 0.6)
        by, _, _ = self.built(log)
        self.assertEqual(3, len(by))
        self.assertEqual({3}, {e["siblings"] for e in by.values()})
        self.assertEqual([2, 2, 1], [by[r]["group_siblings"] for r in (a1, a2, b9)])
        self.assertEqual(["ALERT_NOW", "ALERT_NOW", "HOLD_OPEN"], [by[r]["decision_path"] for r in (a1, a2, b9)])
        self.assertEqual(["posted", "suppressed", "none"], [by[r]["delivery"] for r in (a1, a2, b9)])
        self.assertEqual(1, len({e["os_event"] for e in by.values()}))
        self.assertEqual(3, len({e["entry_key"] for e in by.values()}))

    def test_holds_of_one_brand_fold_into_one_episode(self):
        log = Log()
        first, second = region("brandX", 1), region("brandX", 2)
        log.received("e1", first, 0).start("e1", 0.1).hold("e1", first, 0.2)
        log.received("e2", second, 30).start("e2", 30.1).hold("e2", second, 30.2)
        # the pending alert now carries the latest hold's trace, so the rechecks are written under e2
        log.recheck("e2", second, 90, "recheck").recheck("e2", second, 270, "alert", motion="none")
        log.suppressed("e2", second, 270.1, "brand_cooldown", variant="steps60").settled("e2", second, 270.2, "not_posted_no_requeue")
        by, episodes, extras = self.built(log)
        self.assertEqual(1, len(episodes))
        self.assertEqual(["HOLD_ALERT", "HOLD_ALERT"], [by[r]["decision_path"] for r in (first, second)])
        self.assertEqual(["folded", "own"], [by[r]["fold"] for r in (first, second)])
        self.assertEqual([2, 2], [by[r]["episode_holds"] for r in (first, second)])
        self.assertEqual(by[first]["episode"], by[second]["episode"])
        self.assertEqual({("suppressed", "brand_cooldown")}, {(e["delivery"], e["delivery_reason"]) for e in by.values()})
        self.assertEqual([("steps60", "suppressed", "brand_cooldown")], A.alert_attempts(list(by.values()), episodes))
        self.assertEqual(0, extras["stray_chain_events"])

    def test_a_hold_after_thirty_minutes_starts_a_new_episode(self):
        log = Log()
        first, second = region("brandY", 1), region("brandY", 2)
        log.received("e1", first, 0).start("e1", 0.1).hold("e1", first, 0.2)
        log.received("e2", second, 2000).start("e2", 2000.1).hold("e2", second, 2000.2)
        by, episodes, _ = self.built(log)
        self.assertEqual(2, len(episodes))
        self.assertEqual(["HOLD_LOST", "HOLD_OPEN"], [by[r]["decision_path"] for r in (first, second)])

    def test_different_brands_and_places_do_not_fold(self):
        log = Log()
        a, b = region("brandA", 1), region("brandB", 1)
        log.received("e1", a, 0).hold("e1", a, 0.2).received("e1", b, 0).hold("e1", b, 0.3)
        log.received("e2", "place-1", 5).hold("e2", "place-1", 5.2).received("e3", "place-2", 6).hold("e3", "place-2", 6.2)
        _, episodes, _ = self.built(log)
        self.assertEqual(4, len(episodes))


class Trigger(Case):
    def test_time_since_the_regions_latest_registration(self):
        log = Log()
        a, b = region("b1", 1), region("b2", 1)
        log.registered(0, [a, "refresh"])
        log.received("e1", a, 5).suppressed("e1", a, 5.1, "app_on_screen")      # right after the app re-registered it
        log.received("e2", b, 6).suppressed("e2", b, 6.1, "app_on_screen")      # never registered in this log
        log.registered(100, [a, b], reason="refresh_exit")
        log.registered(150, [a], outcome="location_permission")                 # a failed registration does not count
        log.received("e3", a, 700).request("e3", a, 700.1).result("e3", a, 700.2)
        path = self.root / "one.jsonl"
        path.write_text("".join(x + "\n" for x in log.lines()), encoding="utf-8")
        entries, _, _ = A.build_entries(A.load_events(path)[0])
        first, other, again = entries
        self.assertEqual((5.0, "ui_change", None), (first["since_registration_s"], first["registration_reason"], first["prev_same_region_s"]))
        self.assertEqual((None, None), (other["since_registration_s"], other["registration_reason"]))
        self.assertEqual((600.0, "refresh_exit", 695.0), (again["since_registration_s"], again["registration_reason"], again["prev_same_region_s"]))
        self.assertEqual(["10초 이내", "등록 기록 없음", "30분 이내"], [A.registration_bin(e["since_registration_s"]) for e in entries])
        self.assertEqual("30분 넘음", A.registration_bin(1800.1))

    def test_the_summary_counts_entries_by_time_since_registration(self):
        log = Log()
        a = region("b1", 1)
        log.registered(0, [a]).received("e1", a, 5).suppressed("e1", a, 5.1, "app_on_screen")
        self.run_all(log)
        summary = (self.root / "out" / "summary.md").read_text(encoding="utf-8")
        self.assertIn("| 10초 이내 | 1 | 1 |", summary)
        self.assertIn("진입 직전 등록의 계기(진입 수): ui_change 1", summary)


class Variants(Case):
    def test_variant_comes_from_the_entry_not_the_worker_or_the_recheck(self):
        log = Log()
        r = region("b1", 1)
        log.received("e1", r, 0).start("e1", 0.3).hold("e1", r, 0.5, variant="steps60")
        log.start(None, 60, "recheck").start(None, 61, "resync")
        log.recheck("e1", r, 62, "recheck", variant="activity", motion="activity=still;age=5s")  # switched meanwhile
        by, _, _ = self.built(log)
        e = by[r]
        self.assertEqual("steps60", e["variant"])
        self.assertIn("variant_changed", e["flags"])
        self.assertEqual(T0 + 300, e["worker_start_ms"])  # the geofence worker only
        self.assertEqual(2.0, e["os_delay_s"])

    def test_entry_without_variant_is_flagged(self):
        log = Log()
        r = region("b1", 1)
        log.received("e1", r, 0).start("e1", 0.1).suppressed("e1", r, 0.2, "min_gap", variant=None, motion=None)
        by, _, _ = self.built(log)
        self.assertIsNone(by[r]["variant"])
        self.assertIn("variant_missing", by[r]["flags"])
        self.assertEqual(("no_field", "no_field"), (by[r]["steps_class"], by[r]["activity_class"]))

    def test_motion_strings(self):
        self.assertIsNone(A.parse_motion(None))
        self.assertEqual({}, A.parse_motion("none"))
        self.assertEqual({"steps": 48213, "activity": "vehicle", "age": 12, "prev": "still", "since": 300},
                         A.parse_motion("steps=48213;activity=vehicle;age=12s;prev=still;since=300s"))
        self.assertEqual(("zero", "n/a"), A.reading_classes("steps60", {"steps": 0}))
        self.assertEqual(("none", "n/a"), A.reading_classes("steps60", {}))
        self.assertEqual(("positive", "n/a"), A.reading_classes("steps60", {"steps": 9}))
        self.assertEqual(("n/a", "fresh"), A.reading_classes("activity", {"activity": "walking", "age": 600}))
        self.assertEqual(("n/a", "stale"), A.reading_classes("activity-poll", {"activity": "walking", "age": 601}))
        self.assertEqual(("n/a", "none"), A.reading_classes("activity", {}))
        self.assertEqual(("positive", "fresh"), A.reading_classes("hybrid", {"steps": 3, "activity": "still", "age": 1}))

    def test_step_rate_follows_the_app_rule(self):
        self.assertIsNone(A.step_rate(None, 0, 10, 60_000))
        self.assertIsNone(A.step_rate(0, 0, 10, 29_999))       # window under 30 s
        self.assertIsNone(A.step_rate(50, 0, 10, 60_000))      # counter went down
        self.assertEqual(100.0, A.step_rate(0, 0, 100, 60_000))
        self.assertEqual(0.0, A.step_rate(7, 0, 7, 60_000))


class StepCounting(Case):
    """Logs from builds that keep the step counter on say so (`counting=`): only then is a step rate one the app used."""

    def test_few_steps_are_trusted_only_when_the_counter_was_kept_on_for_a_short_window(self):
        log = Log()
        kept, old, late, walked = region("b1", 1), region("b2", 1), region("b3", 1), region("b4", 1)
        # an old log again, but the counter did count (another app kept it on): walking steps are real
        log.received("e4", walked, 600).hold("e4", walked, 600.5, motion="steps=500")
        log.recheck("e4", walked, 661.5, "alert", motion="steps=560").settled("e4", walked, 661.6)
        # kept on from the hold to the first check a minute later: 80 steps
        log.received("e1", kept, 0).hold("e1", kept, 0.5, motion="steps=100;counting=0s")
        log.recheck("e1", kept, 61.5, "alert", motion="steps=180;counting=61s").settled("e1", kept, 61.6)
        # a log from before the fix: the same two reads, but nothing says the counter was on in between
        log.received("e2", old, 100).hold("e2", old, 100.5, motion="steps=0")
        log.recheck("e2", old, 161.5, "recheck", motion="steps=0")
        # kept on, but the first check came after more than two minutes
        log.received("e3", late, 300).hold("e3", late, 300.5, motion="steps=7;counting=0s")
        log.recheck("e3", late, 500.5, "recheck", motion="steps=7;counting=200s")
        by, _, _ = self.built(log)
        self.assertEqual((78.7, True, 0), (by[kept]["steps_per_min"], by[kept]["steps_trusted"], by[kept]["steps_counting_s"]))
        self.assertEqual((0.0, False, None), (by[old]["steps_per_min"], by[old]["steps_trusted"], by[old]["steps_counting_s"]))
        self.assertEqual((0.0, False), (by[late]["steps_per_min"], by[late]["steps_trusted"]))
        self.assertEqual((59.0, True), (by[walked]["steps_per_min"], by[walked]["steps_trusted"]))
        self.assertEqual({"steps": 180, "counting": 61}, A.parse_motion("steps=180;counting=61s"))
        self.assertEqual({"counted": 42, "window": 30, "counting": 31}, A.parse_motion("counted=42;window=30s;counting=31s"))

    def test_the_summary_counts_trusted_rates_and_lists_sensor_tests(self):
        log = Log()
        r = region("b1", 1)
        log.received("e1", r, 0).hold("e1", r, 0.5, motion="steps=100;counting=0s")
        log.recheck("e1", r, 61.5, "alert", motion="steps=180;counting=61s").settled("e1", r, 61.6)
        log.add("step_probe", 500, "counted", reason="debug", motion="counted=42;window=30s;counting=31s")
        log.add("step_probe", 600, "unreadable", reason="debug")
        self.run_all(log)
        summary = (self.root / "out" / "summary.md").read_text(encoding="utf-8")
        self.assertIn("앱이 걸음으로 판단하는 묶음: 1개 (분당 10보 이상 1개, 센서를 켜 둔 채 2분 이내에 잰 10보 미만 0개)", summary)
        self.assertIn("걸음 센서 시험(개발자 설정): counted 1번, unreadable 1번. 센 걸음/구간: 42걸음/30초", summary)
        self.assertIn("| 진단 | step_probe | 2 |", summary)
        self.assertIn("모르는 type: 없음", summary)


class Merge(Case):
    def test_overlapping_pulls_keep_each_line_once(self):
        log = Log()
        a, b = region("b1", 1), region("b1", 2)
        # two regions of one OS event: same millisecond, same type, different lines
        log.add("geofence_received", 0, "enter", eventId="e1", regionId=a).add("geofence_received", 0, "enter", eventId="e1", regionId=b)
        for i in range(1, 6):
            log.add("motion_report", i * 10, "still", reason="transition")
        lines = log.lines()
        write_pull(self.root, "20270115-170000", lines[3:5], previous=lines[:3], tail='{"version":1,"timeMs":')
        write_pull(self.root, "20270115-180000", lines[2:] + ["not json"])
        report = A.merge(self.root)
        merged = (self.root / "merged" / "events.jsonl").read_text(encoding="utf-8").splitlines()
        self.assertEqual(lines, merged)                       # every line once, in time order
        first, second = report["pulls"]
        self.assertEqual((5, 5, 0, 1), (first["lines"], first["new"], first["shared_with_earlier"], first["truncated_tail"]))
        self.assertEqual((6, 2, 3, 1), (second["lines"], second["new"], second["shared_with_earlier"], second["bad"]))
        self.assertTrue(first["events_previous_present"])
        self.assertFalse(second["no_overlap_with_earlier"])
        self.assertEqual(10, report["install_to_first_event_s"])

    def test_a_pull_that_shares_nothing_is_flagged(self):
        log = Log()
        for i in range(4):
            log.add("motion_report", i * 10, "still", reason="transition")
        lines = log.lines()
        write_pull(self.root, "a", lines[:2])
        write_pull(self.root, "b", lines[2:])
        report = A.merge(self.root)
        self.assertTrue(report["pulls"][1]["no_overlap_with_earlier"])
        with contextlib.redirect_stdout(io.StringIO()):
            A.classify(self.root)
        self.assertIn("겹치는 줄이 없어요", (self.root / "out" / "summary.md").read_text(encoding="utf-8"))


class Output(Case):
    def sample(self):
        log = Log()
        a, b = region("secretbrand", 424242), region("secretbrand", 424243)
        log.received("e1", a, 0).start("e1", 0.1).request("e1", a, 0.2).result("e1", a, 0.3)
        log.received("e2", b, 100).start("e2", 100.1).hold("e2", b, 100.2)
        log.add("motion_register", 200, "registered", reason="transitions")
        log.add("motion_report", 202, "still", reason="transition").add("motion_report", 1200, "walking", reason="transition")
        log.add("weird_type", 1300, "odd").add("vehicle_recheck", 1301, "maybe", eventId="e2", regionId=b)
        return log, a, b

    def test_files_and_unknown_events(self):
        log, _, _ = self.sample()
        code, _ = self.run_all(log)
        self.assertEqual(0, code)
        summary = (self.root / "out" / "summary.md").read_text(encoding="utf-8")
        self.assertIn("모르는 type: weird_type", summary)
        self.assertIn("vehicle_recheck=maybe(1)", summary)
        self.assertIn("| 기타 | weird_type | 1 |", summary)
        reports = self.csv_rows("out/motion_reports.csv")
        self.assertEqual([("still", "", "True"), ("walking", "998", "False")],
                         [(r["state"], r["gap_s"], r["after_register"]) for r in reports])
        entries = self.csv_rows("out/entries.csv")
        self.assertEqual(A.ENTRY_COLUMNS, list(entries[0]))
        self.assertEqual(["2027-01-15 17:00:00", "2027-01-15 17:01:40"], [e["received_local"] for e in entries])

    def test_nothing_private_in_the_shareable_files(self):
        log, _, _ = self.sample()
        self.run_all(log)
        for rel in ("out/entries.csv", "out/summary.md", "out/motion_reports.csv", "labels.csv"):
            text = (self.root / rel).read_text(encoding="utf-8-sig")
            for secret in ("12.345678", "98.765432", "secretbrand", "424242"):
                self.assertNotIn(secret, text, f"{secret} in {rel}")
        self.assertIn("secretbrand", (self.root / "out" / "keys.local.csv").read_text(encoding="utf-8-sig"))

    def test_entry_keys_do_not_change_when_more_log_arrives(self):
        log, a, b = self.sample()
        self.run_all(log)
        before = {e["entry_key"] for e in self.csv_rows("out/entries.csv")}
        more = Log()
        more.events = list(log.events)
        c = region("otherbrand", 1)
        more.received("e0", c, -50).start("e0", -49.9).request("e0", c, -49.8).result("e0", c, -49.7)  # an earlier entry
        write_pull(self.root, "20270115-190000", more.lines())
        self.run_all()
        after = {e["entry_key"] for e in self.csv_rows("out/entries.csv")}
        self.assertEqual(3, len(after))
        self.assertTrue(before < after)


class Labels(Case):
    def entry_log(self):
        log = Log()
        a, b = region("b1", 1), region("b2", 1)
        log.received("e1", a, 0).start("e1", 0.1).request("e1", a, 0.2).result("e1", a, 0.3)
        log.received("e2", b, 60).start("e2", 60.1).hold("e2", b, 60.2)
        return log

    def fill(self, **by_row):
        path = self.root / "labels.csv"
        rows = self.csv_rows("labels.csv")
        for i, values in by_row.items():
            rows[int(i[1:])].update(values)
        with open(path, "w", encoding="utf-8-sig", newline="") as fh:
            w = csv.DictWriter(fh, fieldnames=A.LABEL_COLUMNS)
            w.writeheader()
            w.writerows(rows)
        return path

    def test_the_sheet_is_blind(self):
        self.run_all(self.entry_log())
        rows = self.csv_rows("labels.csv")
        self.assertEqual(A.LABEL_COLUMNS, list(rows[0]))
        for hidden in ("decision_path", "variant", "delivery", "hold_reason", "motion"):
            self.assertNotIn(hidden, rows[0])
        self.assertEqual(["", ""], [r["scenario"] for r in rows])

    def test_labels_are_applied_and_kept(self):
        self.run_all(self.entry_log())
        self.fill(r0={"scenario": "버스", "alight_at": "17:10", "note": "정류장 앞"}, r1={"scenario": "서 있기"})
        code, _ = self.run_all()
        self.assertEqual(0, code)
        entries = self.csv_rows("out/entries.csv")
        self.assertEqual(["버스", "서있기"], [e["scenario"] for e in entries])
        self.assertEqual(str(T0 + 600_000), entries[0]["alight_ms"])
        self.assertEqual("정류장 앞", entries[0]["note"])
        self.assertEqual(["버스", "서 있기"], [r["scenario"] for r in self.csv_rows("labels.csv")])  # the sheet is left as written
        summary = (self.root / "out" / "summary.md").read_text(encoding="utf-8")
        self.assertIn("라벨 있음 2건, 없음 0건", summary)
        self.assertIn("| activity | 버스 | 1 | 0 |", summary)

    def test_the_sheet_follows_the_entries_and_keeps_what_the_user_wrote(self):
        log = self.entry_log()
        self.run_all(log)
        path = self.root / "labels.csv"
        rows = self.csv_rows("labels.csv")
        rows[1].update(scenario="걷기", note="집 앞", who="me")
        rows.append({"entry_key": "gone-0000", "scenario": "버스", "who": "me"})  # an entry this log does not have
        with open(path, "w", encoding="utf-8-sig", newline="") as fh:
            w = csv.DictWriter(fh, fieldnames=A.LABEL_COLUMNS + ["who"])
            w.writeheader()
            w.writerows(rows)
        more = Log()
        more.events = list(log.events)
        c = region("b3", 1)
        more.registered(-60, [c]).received("e0", c, -50).start("e0", -49.9).request("e0", c, -49.8).result("e0", c, -49.7)
        write_pull(self.root, "20270115-190000", more.lines())
        code, _ = self.run_all()
        self.assertEqual(0, code)
        sheet = self.csv_rows("labels.csv")
        self.assertEqual(A.LABEL_COLUMNS + ["who"], list(sheet[0]))
        self.assertEqual(["2027-01-15 16:59:10", "2027-01-15 17:00:00", "2027-01-15 17:01:00", ""], [r["local_time"] for r in sheet])
        self.assertEqual(["", "", "걷기", "버스"], [r["scenario"] for r in sheet])
        self.assertEqual(["", "", "me", "me"], [r["who"] for r in sheet])
        self.assertEqual(("10.0", "ui_change"), (sheet[0]["since_registration_s"], sheet[0]["registration_reason"]))
        self.assertEqual("gone-0000", sheet[3]["entry_key"])
        before = path.read_bytes()
        self.run_all()
        self.assertEqual(before, path.read_bytes())  # nothing new: the file is left alone

    def test_label_every_entry_in_a_time_range(self):
        self.run_all(self.entry_log())  # entries at 17:00:00 and 17:01:00
        day = "2027-01-15 "
        self.assertEqual((1, 0), A.label_window(self.root, day + "17:00", day + "17:00", "버스", alight="17:10", note="사용자 확인"))
        self.assertEqual((1, 1), A.label_window(self.root, day + "17:00:00", day + "17:01:00", "걷기"))  # the first is kept
        sheet = self.csv_rows("labels.csv")
        self.assertEqual([("버스", "17:10", "사용자 확인"), ("걷기", "", "")], [(r["scenario"], r["alight_at"], r["note"]) for r in sheet])
        self.assertEqual((2, 0), A.label_window(self.root, day + "16:00", day + "18:00", "서 있기", overwrite=True))
        sheet = self.csv_rows("labels.csv")
        self.assertEqual([("서있기", "", "사용자 확인"), ("서있기", "", "")], [(r["scenario"], r["alight_at"], r["note"]) for r in sheet])
        self.assertEqual((0, 0), A.label_window(self.root, day + "18:00", day + "19:00", "걷기"))  # nothing in the range
        # A subway ride is a vehicle too: it takes an alighting time.
        self.assertEqual((1, 0), A.label_window(self.root, day + "17:00", day + "17:00", "지하철", alight="17:09", overwrite=True))
        self.assertEqual(("지하철", "17:09"), [(r["scenario"], r["alight_at"]) for r in self.csv_rows("labels.csv")][0])
        self.assertEqual((1, 0), A.label_window(self.root, day + "17:00", day + "17:00", "서있기", overwrite=True))
        for bad in (dict(scenario="자전거"), dict(scenario="걷기", alight="17:10"), dict(scenario="버스", alight="soon")):
            with self.assertRaises(ValueError):
                A.label_window(self.root, day + "17:00", day + "17:01", **bad)
        with self.assertRaises(ValueError):
            A.label_window(self.root, "내일", day + "17:01", "걷기")
        with self.assertRaises(ValueError):
            A.label_window(self.root, day + "17:01", day + "17:00", "걷기")
        code, _ = self.run_all()
        self.assertEqual(0, code)
        self.assertEqual(["서있기", "서있기"], [e["scenario"] for e in self.csv_rows("out/entries.csv")])

    def test_the_same_entry_twice_stops_the_run(self):
        self.run_all(self.entry_log())
        path = self.root / "labels.csv"
        rows = self.csv_rows("labels.csv")
        with open(path, "w", encoding="utf-8-sig", newline="") as fh:
            w = csv.DictWriter(fh, fieldnames=A.LABEL_COLUMNS)
            w.writeheader()
            w.writerows(rows + [dict(rows[0], scenario="버스")])
        code, err = self.run_all()
        self.assertEqual(2, code)
        self.assertIn("두 번", err)

    def test_a_wrong_label_stops_the_run(self):
        self.run_all(self.entry_log())
        shutil.rmtree(self.root / "out")
        self.fill(r0={"scenario": "자전거"})
        code, err = self.run_all()
        self.assertEqual(2, code)
        self.assertIn("자전거", err)
        self.assertFalse((self.root / "out").exists())

    def test_alight_time_needs_a_bus(self):
        self.run_all(self.entry_log())
        self.fill(r0={"scenario": "걷기", "alight_at": "17:10"})
        code, err = self.run_all()
        self.assertEqual(2, code)
        self.assertIn("하차 시각", err)

    def test_a_sheet_saved_by_excel_in_cp949_is_read(self):
        self.run_all(self.entry_log())
        path = self.fill(r0={"scenario": "걷기"})
        path.write_bytes(path.read_text(encoding="utf-8-sig").encode("cp949"))
        code, _ = self.run_all()
        self.assertEqual(0, code)
        self.assertEqual("걷기", self.csv_rows("out/entries.csv")[0]["scenario"])

    def test_alight_formats(self):
        ref = T0  # 17:00:00
        self.assertEqual(T0 + 720_000, A.parse_alight("17:12", ref, 9))
        self.assertEqual(T0 + 725_000, A.parse_alight("17:12:05", ref, 9))
        self.assertEqual(T0 + 720_000, A.parse_alight("2027-01-15 17:12", ref, 9))
        self.assertEqual(T0 - 3_600_000 + 86_400_000, A.parse_alight("16:00", ref, 9))  # earlier than the entry: next day
        self.assertIsNone(A.parse_alight("soon", ref, 9))


class Pull(unittest.TestCase):
    def test_every_adb_command_only_reads(self):
        cmds = A.read_commands(A.PACKAGE)
        self.assertEqual(11, len(cmds))
        for name, args in cmds.items():
            self.assertEqual("exec-out", args[0], name)  # adb itself never installs, pushes or forwards
            text = " ".join(args[1:])
            self.assertIsNone(re.search(r"[>;&`$]", text), f"{name}: {text}")  # no redirect, chaining or substitution
            if args[1] == "run-as":
                self.assertEqual(A.PACKAGE, args[2])
                self.assertIn(args[3], ("tar", "cat", "ls"), name)
                if args[3] == "tar":
                    self.assertEqual(("-cf", "-"), tuple(args[4:6]))  # the archive goes to stdout, not to a file
            else:
                unquoted = re.sub(r"'[^']*'", "''", text)  # the grep pattern has | of its own
                for part in unquoted.split("|"):  # the program at the head of each pipe stage
                    self.assertIn(part.split()[0], ("date", "getprop", "dumpsys", "grep"), f"{name}: {text}")

    def test_only_named_commands_run_and_a_serial_is_required(self):
        with self.assertRaises(KeyError):
            A.adb_read("adb", "SERIAL", "shell rm -rf /")
        with self.assertRaises(ValueError):
            A.adb_read("adb", "", "clock")
        with self.assertRaises(ValueError):
            A.read_commands("com.x; rm -rf /")

    def test_tar_cannot_write_outside_its_folder(self):
        buf = io.BytesIO()
        with tarfile.open(fileobj=buf, mode="w") as tf:
            info = tarfile.TarInfo("../evil.txt")
            info.size = 3
            tf.addfile(info, io.BytesIO(b"bad"))
        root = Path(tempfile.mkdtemp(prefix="analyze-tar-"))
        self.addCleanup(shutil.rmtree, root, True)
        dest = root / "inner"
        dest.mkdir()
        with self.assertRaises(Exception):
            A.safe_extract(buf.getvalue(), dest)
        self.assertFalse((root / "evil.txt").exists())

    def test_device_facts(self):
        d = A.parse_device(DEVICE)
        self.assertEqual(("TEST-1", "14", "0.2.0", True, False), (d["model"], d["android"], d["version"], d["debuggable"], d["battery_whitelisted"]))
        self.assertEqual({"ACTIVITY_RECOGNITION": "true"}, d["permissions"])


class RealLog(Case):
    """Runs on a copy of the local field log, when there is one. Nothing is written back to field-run/."""

    def test_no_coordinates_or_region_ids_reach_the_shareable_files(self):
        real = A.ROOT_DEFAULT / "merged" / "events.jsonl"
        if not real.exists():
            self.skipTest("field-run/merged/events.jsonl 없음")
        (self.root / "merged").mkdir()
        shutil.copy(real, self.root / "merged" / "events.jsonl")
        with contextlib.redirect_stdout(io.StringIO()):
            self.assertEqual(0, A.classify(self.root))
        raw = real.read_text(encoding="utf-8")
        region_ids = set(re.findall(r'"regionId":"([^"]+)"', raw)) - {"refresh"}
        # Anywhere in the text: coordinates and whole region ids. As whole words: brand keys and place numbers
        # (a short brand key may well be part of an ordinary word such as a column name).
        anywhere = set(re.findall(r'"(?:latitude|longitude)":(-?\d+\.\d+)', raw)) | region_ids
        words = set()
        for rid in region_ids:
            parts = rid.split("|")
            if parts[0] == "b" and len(parts) == 3:
                words.add(parts[1])
                if len(parts[2]) >= 6:
                    words.add(parts[2])
        self.assertTrue(anywhere)
        for rel in ("out/entries.csv", "out/summary.md", "out/motion_reports.csv", "labels.csv"):
            text = (self.root / rel).read_text(encoding="utf-8-sig")
            self.assertEqual(0, sum(1 for s in anywhere if s in text), f"coordinates or region ids in {rel}")
            self.assertEqual(0, len(words & set(re.findall(r"[0-9A-Za-z가-힣]+", text))), f"brand keys or place numbers in {rel}")
        entries = self.csv_rows("out/entries.csv")
        self.assertEqual(len(entries), len({e["entry_key"] for e in entries}))
        self.assertTrue(all(e["decision_path"] in A.PATH_KO for e in entries))


if __name__ == "__main__":
    unittest.main()
