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
from unittest import mock

sys.path.insert(0, str(Path(__file__).resolve().parent))
import analyze as A  # noqa: E402

T0 = 1_800_000_000_000          # 2027-01-15 17:00:00 in Korea
LAT, LON = 12.345678, 98.765432  # must never reach the shareable output
LIMIT = {"kind": "coupon", "urgent": False, "urgentQuota": False, "normalToday": 3, "urgentToday": 0, "sinceLastMin": 10,
         "nearestM": 100, "coupons": 1, "places": 0, "regionLimitHours": 16, "dailyCap": 3, "minGapHours": 3}


# The shadow holds as the app writes them (core/motion/ShadowHolds.kt): the worker that rechecks them, and what a
# recheck line says it read (shadowRecheckLine()): one that asked for no position, one that got one.
SHADOW_WORKER = "6f1c0f2e-0000-4000-8000-00000000beef"
RECHECKED = "steps=180;counting=61s;rate=78.69;fix=skip"
POSITIONED = "activity=vehicle;age=12s;prev=still;since=300s;fix_age=3s;acc=8;speed=6.14;dist=420m"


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

    def hold(self, eid, rid, at, variant="steps60", motion="steps=0", reason="step_check", attempt=None):
        return self.add("vehicle_hold", at, reason, eventId=eid, regionId=rid, variant=variant, motion=motion, attemptId=attempt)

    def recheck(self, eid, rid, at, outcome, variant="steps60", motion="steps=0"):
        return self.add("vehicle_recheck", at, outcome, eventId=eid, regionId=rid, reason="vehicle_recheck",
                        variant=variant, motion=motion)

    def settled(self, eid, rid, at, outcome="request_accepted"):
        return self.add("vehicle_settled", at, outcome, eventId=eid, regionId=rid, reason="vehicle_recheck")

    def discarded(self, eid, rid, at, outcome="expired"):
        return self.add("vehicle_discarded", at, outcome, eventId=eid, regionId=rid, reason="vehicle_recheck")

    def request(self, eid, rid, at, variant="activity", motion="none", limit=None, attempt=None):
        return self.add("notification_request", at, "geofence", limit, eventId=eid, regionId=rid, variant=variant, motion=motion,
                        attemptId=attempt)

    def suppressed(self, eid, rid, at, reason, variant="activity", motion="none", limit=None, attempt=None):
        return self.add("notification_suppressed", at, reason, limit, eventId=eid, regionId=rid, variant=variant, motion=motion,
                        attemptId=attempt)

    def result(self, eid, rid, at, outcome="request_accepted"):
        return self.add("notification_result", at, outcome, eventId=eid, regionId=rid)

    def probe(self, eid, at, outcome, motion=None, reason="geofence"):
        return self.add("speed_probe", at, outcome, eventId=eid, reason=reason, motion=motion)

    def wait(self, eid, at, outcome, motion=None, attempt="attempt-1"):
        return self.add("speed_wait", at, outcome, eventId=eid, attemptId=attempt, reason="geofence", motion=motion)

    def shadow(self, eid, at, lines=None, attempt="attempt-1", retry=0):
        """One worker's bundle: a shadow_entry line per version ({version: (outcome, motion)}), in the order given."""
        for variant, (outcome, motion) in (BUNDLE if lines is None else lines).items():
            self.add("shadow_entry", at, outcome, attemptId=attempt, eventId=eid, reason="geofence", retry=retry,
                     workerId=f"worker-{attempt}", variant=variant, motion=motion)
        return self

    def step_check(self, eid, at, outcome, motion=None):
        return self.add("shadow_step_check", at, outcome, eventId=eid, reason="geofence", motion=motion)

    def shadow_hold(self, eid, rid, at, variant="steps60", outcome="step_check", motion="steps=100;counting=0s", attempt="attempt-1"):
        """A version would have held this region's alert (`outcome`: why), or `no_target`: nothing could be held."""
        return self.add("shadow_hold", at, outcome, attemptId=attempt, eventId=eid, regionId=rid, reason="geofence",
                        workerId=f"worker-{attempt}", variant=variant, motion=motion)

    def shadow_recheck(self, eid, rid, at, outcome, variant="steps60", motion=RECHECKED, worker=SHADOW_WORKER, attempt="attempt-1"):
        return self.add("shadow_recheck", at, outcome, attemptId=attempt, eventId=eid, regionId=rid, reason="shadow_recheck",
                        workerId=worker, variant=variant, motion=motion)

    def shadow_alert(self, eid, rid, at, variant="steps60", outcome="would_alert", attempt="attempt-1"):
        return self.add("shadow_alert", at, outcome, attemptId=attempt, eventId=eid, regionId=rid, reason="shadow_recheck",
                        workerId=SHADOW_WORKER, variant=variant)

    def shadow_drop(self, eid, rid, at, outcome="expired", variant="steps60", attempt="attempt-1"):
        off = outcome == "switched_off"  # written when the switch is turned off, not by a recheck
        return self.add("shadow_drop", at, outcome, attemptId=attempt, eventId=eid, regionId=rid,
                        reason="shadow_switch" if off else "shadow_recheck", workerId=None if off else SHADOW_WORKER, variant=variant)

    def shadow_close(self, eid, rid, at, variant="steps60", drop=None, attempt="attempt-1"):
        """The recheck that ended a shadow hold and the line that says how: an alert, or a drop for the reason given."""
        self.shadow_recheck(eid, rid, at, "drop" if drop else "alert", variant, attempt=attempt)
        return self.shadow_drop(eid, rid, at, drop, variant, attempt) if drop else self.shadow_alert(eid, rid, at, variant, attempt=attempt)

    def shadow_error(self, at, outcome):
        return self.add("shadow_error", at, outcome, reason="shadow", workerId=SHADOW_WORKER)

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

    def test_a_first_check_is_timed_and_says_whether_the_service_or_the_worker_did_it(self):
        log = Log()
        on_time, late = region("b1", 1), region("b2", 1)
        # the one-minute service looked a minute after the hold
        log.received("e1", on_time, 0).hold("e1", on_time, 0.5, motion="steps=100;counting=0s")
        log.add("vehicle_recheck", 60.6, "alert", eventId="e1", regionId=on_time, reason="vehicle_recheck", variant="steps60",
                motion="steps=210;counting=60s", workerId=A.STEP_SERVICE_ID)
        log.settled("e1", on_time, 60.7)
        # the scheduled work looked four minutes after the hold
        log.received("e2", late, 1000).hold("e2", late, 1000.5, motion="steps=300;counting=0s")
        log.add("vehicle_recheck", 1245.5, "recheck", eventId="e2", regionId=late, reason="vehicle_recheck", variant="steps60",
                motion="steps=300;counting=245s", workerId="6f1c0f2e-0000-4000-8000-000000000000")
        by, _, _ = self.built(log)
        self.assertEqual((60.1, "service"), (by[on_time]["first_check_s"], by[on_time]["first_check_by"]))
        self.assertEqual((245.0, "worker"), (by[late]["first_check_s"], by[late]["first_check_by"]))

    def test_a_step_check_skipped_because_no_alert_could_go_out_is_its_own_path(self):
        log = Log()
        r, plain = region("b1", 1), region("b2", 1)
        log.received("e1", r, 0).start("e1", 0.1)
        log.add("hold_skipped", 0.2, "brand_cooldown", eventId="e1", regionId=r, reason="geofence", variant="steps60", motion="steps=100;counting=0s")
        log.suppressed("e1", r, 0.3, "brand_cooldown", variant="steps60", motion="steps=100;counting=0s")
        # an entry that alerted at once is not mistaken for one
        log.received("e2", plain, 10).start("e2", 10.1).suppressed("e2", plain, 10.2, "daily_cap", limit=LIMIT)
        by, episodes, _ = self.built(log)
        self.assertEqual(("HOLD_SKIPPED", "suppressed", "brand_cooldown", "steps60", 100),
                         (by[r]["decision_path"], by[r]["delivery"], by[r]["delivery_reason"], by[r]["variant"], by[r]["steps"]))
        self.assertEqual("ALERT_NOW", by[plain]["decision_path"])
        self.assertEqual([], episodes)
        # it never judged motion, so it is not an alert attempt either
        self.assertEqual(1, len(A.alert_attempts(list(by.values()), episodes)))

    def test_the_summary_lists_the_one_minute_service_and_its_test(self):
        log = Log()
        r, skipped = region("b1", 1), region("b2", 1)
        log.received("e1", r, 0).hold("e1", r, 0.5, motion="steps=100;counting=0s")
        log.add("step_service", 0.6, "started", eventId="e1", reason="hold")
        log.add("vehicle_recheck", 60.6, "alert", eventId="e1", regionId=r, reason="vehicle_recheck", variant="steps60",
                motion="steps=210;counting=60s", workerId=A.STEP_SERVICE_ID)
        log.settled("e1", r, 60.7)
        log.add("step_service", 61, "finished", reason="end")
        log.add("step_service", 300, "refused", reason="start")
        log.received("e2", skipped, 400)
        log.add("hold_skipped", 400.2, "daily_cap", eventId="e2", regionId=skipped, reason="geofence", variant="steps60", motion="steps=300;counting=0s")
        log.suppressed("e2", skipped, 400.3, "daily_cap", variant="steps60", motion="steps=300;counting=0s")
        log.add("step_probe", 500, "counted", reason="service", motion="counted=104;window=60s;counting=61s")
        log.add("step_probe", 700, "unreadable", reason="service", motion="window=60s")
        self.run_all(log)
        summary = (self.root / "out" / "summary.md").read_text(encoding="utf-8")
        self.assertIn("| service | 1 | 1 | 60.1 | 60.1 | 60.1 |", summary)
        self.assertIn("1분 확인 서비스: finished 1번, refused 1번, started 1번", summary)
        self.assertIn("알림이 나갈 수 없어 걸음 확인을 생략한 진입: daily_cap 1건", summary)
        self.assertIn("1분 확인 시험(개발자 설정): counted 1번, unreadable 1번. 확인까지 걸린 시간/센 걸음: 60초/104걸음, 60초/-걸음", summary)
        self.assertIn("HOLD_SKIPPED (걸음 확인 생략(알림이 나갈 수 없음))", summary)
        self.assertNotIn("걸음 센서 시험(개발자 설정)", summary)  # the service's test is not counted as the in-app one
        self.assertIn("모르는 type: 없음", summary)
        self.assertIn("모르는 outcome: 없음", summary)
        rows = {row["decision_path"]: row for row in self.csv_rows("out/entries.csv")}
        self.assertEqual(("60.1", "service"), (rows["HOLD_ALERT"]["first_check_s"], rows["HOLD_ALERT"]["first_check_by"]))


# A minute of GPS after an entry as the app writes it (core/SpeedProbe.kt describe()): 58 fixes, 56 of them with a speed.
SPEEDS = ["-", "-", "0.3", "1.2"] + ["2.0"] * 23 + ["6.1"] * 30 + ["9.8", "-", "-"]
PROBE = ("fixes=58;first=1.2s;first_speed=2.3s;speed_n=56;median=6.1;max=9.8;fast=31s;acc=5.4;sacc=0.4;dist=312;span=57s;speeds="
         + ",".join(SPEEDS))
NO_FIX = "fixes=0;speed_n=0;fast=0s;speeds=" + ",".join(["-"] * 60)
CUT = "fixes=3;first=0.8s;first_speed=0.8s;speed_n=3;median=1.1;max=1.4;fast=0s;acc=8.0;dist=4;span=2s;speeds=1.0,1.1,1.4"  # after 3 s
PROBE_NUMBERS = ["probe_fixes", "probe_first_s", "probe_first_speed_s", "probe_speed_n", "probe_median_mps", "probe_max_mps",
                 "probe_fast_s", "probe_acc_m", "probe_speed_acc_mps", "probe_dist_m", "probe_span_s"]
# A wait for a GPS speed as the app writes it (core/GpsSpeed.kt speedWaitLine()): one that got a speed, one that got none.
GOT = "speed=6.14;sacc=0.42;waited=3.2s"
TIMEOUT = "waited=10.0s"
WAIT_COLUMNS = ["wait_outcome", "wait_s", "wait_speed_mps", "wait_speed_acc_mps"]


class SpeedProbe(Case):
    """speed_probe: what the GPS gave in the minute after an entry. One window per OS event, shown on each of its rows."""

    def test_a_finished_window_is_on_every_entry_of_its_os_event(self):
        log = Log()
        a, b, other = region("brandA", 1), region("brandB", 1), region("brandC", 1)
        log.received("ev", a, 0).received("ev", b, 0).start("ev", 0.2).probe("ev", 0.3, "started")
        log.request("ev", a, 0.4).result("ev", a, 0.5).hold("ev", b, 0.6)
        log.probe("ev", 60.4, "finished", PROBE)
        log.received("ev2", other, 100).start("ev2", 100.2).request("ev2", other, 100.3).result("ev2", other, 100.4)  # no window
        by, _, _ = self.built(log)
        numbers = dict(zip(PROBE_NUMBERS, (58, 1.2, 2.3, 56, 6.1, 9.8, 31, 5.4, 0.4, 312, 57)))
        for rid in (a, b):
            self.assertEqual("finished", by[rid]["probe_outcome"])
            self.assertEqual(numbers, {c: by[rid][c] for c in PROBE_NUMBERS})
        self.assertEqual({None}, {by[other][c] for c in ["probe_outcome"] + PROBE_NUMBERS})
        # the records fill only their own columns: every other one is what it is without them
        plain = Log()
        plain.events = [e for e in log.events if e["type"] != "speed_probe"]
        without, _, _ = self.built(plain)
        rest = [c for c in A.ENTRY_COLUMNS if not c.startswith("probe_")]
        for rid in (a, b, other):
            self.assertEqual([without[rid][c] for c in rest], [by[rid][c] for c in rest])
        self.run_all(log)
        rows = self.csv_rows("out/entries.csv")
        self.assertEqual([("finished", "58", "1.2", "57"), ("finished", "58", "1.2", "57"), ("", "", "", "")],
                         [(r["probe_outcome"], r["probe_fixes"], r["probe_first_s"], r["probe_span_s"]) for r in rows])
        text = (self.root / "out" / "entries.csv").read_text(encoding="utf-8-sig")
        self.assertNotIn("speeds", text)  # the per-second list stays in the log
        self.assertNotIn("0.3,1.2,2.0", text)

    def test_a_refused_window_has_an_outcome_and_no_numbers(self):
        log = Log()
        r = region("b1", 1)
        log.received("e1", r, 0).start("e1", 0.2).probe("e1", 0.3, "refused", reason="permission")
        by, _, _ = self.built(log)
        self.assertEqual("refused", by[r]["probe_outcome"])
        self.assertEqual({None}, {by[r][c] for c in PROBE_NUMBERS})

    def test_a_window_that_never_reported_back_stays_started(self):
        log = Log()
        r = region("b1", 1)
        log.received("e1", r, 0).start("e1", 0.2).probe("e1", 0.3, "started")  # the process died within the minute
        by, _, _ = self.built(log)
        self.assertEqual("started", by[r]["probe_outcome"])
        self.assertEqual({None}, {by[r][c] for c in PROBE_NUMBERS})

    def test_an_entry_without_a_record_has_empty_columns(self):
        log = Log()
        r, other = region("b1", 1), region("b2", 1)
        log.received("e1", r, 0).start("e1", 0.2).request("e1", r, 0.3).result("e1", r, 0.4)  # switched off, or an older build
        log.received("e2", other, 10).probe("e2", 10.1, "started").probe("e2", 70.2, "finished", PROBE)
        by, _, _ = self.built(log)
        self.assertEqual({None}, {by[r][c] for c in ["probe_outcome"] + PROBE_NUMBERS})
        self.run_all(log)
        row = self.csv_rows("out/entries.csv")[0]
        self.assertEqual({""}, {row[c] for c in ["probe_outcome"] + PROBE_NUMBERS})

    def test_the_last_end_record_is_the_one_used(self):
        log = Log()
        r = region("b1", 1)
        log.received("e1", r, 0).probe("e1", 0.1, "started").probe("e1", 3.0, "interrupted", CUT)
        log.probe("e1", 3.5, "started").probe("e1", 63.6, "finished", PROBE)
        log.probe("e1", 70, "started")  # a later start does not hide the window that was measured
        by, _, _ = self.built(log)
        self.assertEqual(("finished", 58, 57), (by[r]["probe_outcome"], by[r]["probe_fixes"], by[r]["probe_span_s"]))

    def test_probe_strings(self):
        p = A.parse_probe(PROBE)
        self.assertEqual({"fixes": 58, "first": 1.2, "first_speed": 2.3, "speed_n": 56, "median": 6.1, "max": 9.8, "fast": 31,
                          "acc": 5.4, "sacc": 0.4, "dist": 312, "span": 57}, {k: v for k, v in p.items() if k != "speeds"})
        self.assertEqual([int, float, float, int, float, float, int, float, float, int, int],
                         [type(p[k]) for k in ("fixes", "first", "first_speed", "speed_n", "median", "max", "fast", "acc", "sacc", "dist", "span")])
        self.assertEqual(60, len(p["speeds"]))
        self.assertEqual([None, None, 0.3, 1.2, 2.0], p["speeds"][:5])
        self.assertEqual([9.8, None, None], p["speeds"][-3:])
        self.assertEqual(56, sum(1 for s in p["speeds"] if s is not None))
        # not one fix in the minute: the counts and sixty seconds without a speed
        self.assertEqual({"fixes": 0, "speed_n": 0, "fast": 0, "speeds": [None] * 60}, A.parse_probe(NO_FIX))
        # a value that does not read is dropped by itself, never an error
        broken = ("fixes=many;first=1.2;first_speed=soon;speed_n=;median=6,1;max=NaN;fast=31;acc=-5.4;sacc=.4;dist=3e2;span=57s;"
                  "junk;odd=1;speeds=0.3,x,-")
        self.assertEqual({"first": 1.2, "fast": 31, "span": 57}, A.parse_probe(broken))
        self.assertEqual({"fixes": 3}, A.parse_probe("fixes=3;dist=" + "9" * 5000 + ";median=" + "9" * 400))
        self.assertEqual({"fixes": 3, "speeds": []}, A.parse_probe("fixes=3;speeds="))  # cut short before its first second
        self.assertEqual({}, A.parse_probe(""))
        self.assertEqual({}, A.parse_probe("none"))
        self.assertIsNone(A.parse_probe(None))
        self.assertIsNone(A.parse_probe(58))
        self.assertEqual({"steps": 7}, A.parse_motion("steps=7"))  # the other parser is as it was

    def test_an_interrupted_window_has_a_shorter_list(self):
        self.assertEqual([1.0, 1.1, 1.4], A.parse_probe(CUT)["speeds"])
        log = Log()
        r = region("b1", 1)
        log.received("e1", r, 0).start("e1", 0.2).probe("e1", 0.3, "started").probe("e1", 3.1, "interrupted", CUT)
        by, _, _ = self.built(log)
        # no speed accuracy in this one: a key the record does not have is an empty cell
        self.assertEqual(("interrupted", 3, 0.8, 0.8, 3, 1.1, 1.4, 0, 8.0, None, 4, 2),
                         tuple(by[r][c] for c in ["probe_outcome"] + PROBE_NUMBERS))

    def test_the_summary_counts_records_not_entry_rows(self):
        log = Log()
        a, b, c, d, e, f = (region(f"b{i}", 1) for i in range(1, 7))
        log.received("e1", a, 0).received("e1", b, 0).probe("e1", 0.1, "started").probe("e1", 60.2, "finished", PROBE)  # two rows, one window
        log.received("e2", c, 100).probe("e2", 100.1, "started").probe("e2", 160.2, "no_fix", NO_FIX)
        log.received("e3", d, 200).probe("e3", 200.1, "started").probe("e3", 203.0, "interrupted", CUT)
        log.received("e4", e, 300).probe("e4", 300.1, "refused", reason="permission")
        log.received("e5", f, 400).probe("e5", 400.1, "started")  # never reported back
        self.run_all(log)
        summary = (self.root / "out" / "summary.md").read_text(encoding="utf-8")
        self.assertIn("- 속도 기록: finished 1번, interrupted 1번, no_fix 1번, refused 1번, started 4번 (", summary)
        self.assertIn("이 없는 `started`: 1번", summary)
        self.assertIn("끝 기록 3개 중 속도가 한 번이라도 있던 창: 2개", summary)
        self.assertIn("첫 위치까지 걸린 시간의 중앙값: 1.0초(창 2개), 속도가 있는 첫 위치까지: 1.55초(창 2개)", summary)
        self.assertIn("| 진단 | speed_probe | 8 |", summary)
        self.assertIn("모르는 type: 없음", summary)
        self.assertIn("모르는 outcome: 없음", summary)
        # a new sub-section at the end of section 7; the sections around it keep their place
        marks = [summary.index(h) for h in ("### 1분 걸음 확인", "### 진입 뒤 GPS 속도 기록", "## 8. 전달")]
        self.assertEqual(sorted(marks), marks)

    def test_the_summary_says_so_when_there_is_no_speed_record(self):
        log = Log()
        r = region("b1", 1)
        log.received("e1", r, 0).start("e1", 0.1).request("e1", r, 0.2).result("e1", r, 0.3)
        self.run_all(log)
        summary = (self.root / "out" / "summary.md").read_text(encoding="utf-8")
        self.assertIn("- 속도 기록: 기록 없음 (", summary)
        self.assertNotIn("속도가 한 번이라도 있던 창", summary)
        self.assertNotIn("| speed_probe |", summary)

    def test_an_outcome_the_tool_does_not_know_is_listed_not_dropped(self):
        self.assertEqual({"started", "finished", "no_fix", "interrupted", "refused"}, A.KNOWN_OUTCOMES["speed_probe"])
        log = Log()
        r = region("b1", 1)
        log.received("e1", r, 0).probe("e1", 0.1, "started").probe("e1", 60.2, "paused", PROBE)
        self.run_all(log)
        summary = (self.root / "out" / "summary.md").read_text(encoding="utf-8")
        self.assertIn("모르는 outcome: speed_probe=paused(1)", summary)
        self.assertIn("- 속도 기록: paused 1번, started 1번 (", summary)
        self.assertIn("이 없는 `started`: 1번", summary)
        row = self.csv_rows("out/entries.csv")[0]
        self.assertEqual(("paused", ""), (row["probe_outcome"], row["probe_fixes"]))  # not an end record: no numbers taken from it

    def test_the_columns_follow_accuracy_and_stay_out_of_the_label_sheet(self):
        i = A.ENTRY_COLUMNS.index("accuracy_m")
        self.assertEqual(["probe_outcome"] + PROBE_NUMBERS + WAIT_COLUMNS + ["motion"], A.ENTRY_COLUMNS[i + 1:i + 18])
        self.assertEqual(sorted(PROBE_NUMBERS), sorted(A.PROBE_COLUMNS.values()))
        self.assertEqual(len(A.ENTRY_COLUMNS), len(set(A.ENTRY_COLUMNS)))
        self.assertEqual([], [c for c in A.LABEL_COLUMNS if "probe" in c or "wait" in c])
        log = Log()
        r = region("b1", 1)
        log.received("e1", r, 0).probe("e1", 0.1, "started").wait("e1", 3.3, "got", GOT).probe("e1", 60.2, "finished", PROBE)
        self.run_all(log)
        self.assertEqual(A.LABEL_COLUMNS, list(self.csv_rows("labels.csv")[0]))
        sheet = (self.root / "labels.csv").read_text(encoding="utf-8-sig")
        for hidden in ("probe", "finished", "6.1", "wait", "got", "0.42", "3.2"):
            self.assertNotIn(hidden, sheet)  # the sheet stays blind to what the app measured and waited for


class SpeedWait(Case):
    """speed_wait: the GPS speed an entry's decision waited for. One per OS event (its last line), shown on each of its rows."""

    def test_a_speed_that_came_is_on_every_entry_of_its_os_event(self):
        log = Log()
        a, b, other = region("brandA", 1), region("brandB", 1), region("brandC", 1)
        log.received("ev", a, 0).received("ev", b, 0).probe("ev", 0.1, "started").start("ev", 0.2)
        log.wait("ev", 3.4, "got", GOT).request("ev", a, 3.5).result("ev", a, 3.6).hold("ev", b, 3.7)
        log.received("ev2", other, 100).start("ev2", 100.2).request("ev2", other, 100.3).result("ev2", other, 100.4)  # no wait
        by, _, _ = self.built(log)
        for rid in (a, b):
            self.assertEqual(("got", 3.2, 6.14, 0.42), tuple(by[rid][c] for c in WAIT_COLUMNS))
        self.assertEqual({None}, {by[other][c] for c in WAIT_COLUMNS})
        # the record fills only its own columns: every other one is what it is without it
        plain = Log()
        plain.events = [e for e in log.events if e["type"] != "speed_wait"]
        without, _, _ = self.built(plain)
        rest = [c for c in A.ENTRY_COLUMNS if not c.startswith("wait_")]
        for rid in (a, b, other):
            self.assertEqual([without[rid][c] for c in rest], [by[rid][c] for c in rest])
        self.run_all(log)
        rows = self.csv_rows("out/entries.csv")
        self.assertEqual([("got", "3.2", "6.14", "0.42")] * 2 + [("", "", "", "")], [tuple(r[c] for c in WAIT_COLUMNS) for r in rows])

    def test_a_wait_that_timed_out_has_its_length_and_no_speed(self):
        log = Log()
        r = region("b1", 1)
        log.received("e1", r, 0).probe("e1", 0.1, "started").start("e1", 0.2).wait("e1", 10.1, "timeout", TIMEOUT).hold("e1", r, 10.2)
        by, _, _ = self.built(log)
        self.assertEqual(("timeout", 10.0, None, None), tuple(by[r][c] for c in WAIT_COLUMNS))
        self.run_all(log)
        row = self.csv_rows("out/entries.csv")[0]
        self.assertEqual(("timeout", "10.0", "", ""), tuple(row[c] for c in WAIT_COLUMNS))

    def test_a_speed_without_its_error_leaves_that_cell_empty(self):
        log = Log()
        r = region("b1", 1)
        log.received("e1", r, 0).start("e1", 0.2).wait("e1", 0.7, "got", "speed=1.20;waited=0.4s").request("e1", r, 0.8)
        by, _, _ = self.built(log)
        self.assertEqual(("got", 0.4, 1.2, None), tuple(by[r][c] for c in WAIT_COLUMNS))
        self.run_all(log)
        row = self.csv_rows("out/entries.csv")[0]
        self.assertEqual(("got", "0.4", "1.2", ""), tuple(row[c] for c in WAIT_COLUMNS))

    def test_the_last_line_of_an_os_event_is_the_one_used(self):
        log = Log()
        a, b, third = region("b1", 1), region("b2", 1), region("b3", 1)
        # one OS event worked on by two workers (two registration attempts): each of them waited and wrote a line
        log.received("e1", a, 0).received("e1", b, 0)
        log.wait("e1", 3.4, "got", GOT, attempt="attempt-1").wait("e1", 10.1, "timeout", TIMEOUT, attempt="attempt-2")
        # the other way round, and written in the same millisecond: the later line
        log.received("e2", third, 100)
        log.wait("e2", 110.1, "timeout", TIMEOUT, attempt="attempt-1").wait("e2", 110.1, "got", "speed=2.50;waited=10.0s", attempt="attempt-2")
        by, _, _ = self.built(log)
        for rid in (a, b):
            self.assertEqual(("timeout", 10.0, None, None), tuple(by[rid][c] for c in WAIT_COLUMNS))
        self.assertEqual(("got", 10.0, 2.5, None), tuple(by[third][c] for c in WAIT_COLUMNS))

    def test_an_entry_without_a_wait_has_empty_columns(self):
        log = Log()
        r, other = region("b1", 1), region("b2", 1)
        # the fix carried a speed, the switch was off, or an older build: nothing waited and nothing was written
        log.received("e1", r, 0, speed=4.2).start("e1", 0.2).request("e1", r, 0.3).result("e1", r, 0.4)
        log.received("e2", other, 10).wait("e2", 13.3, "got", GOT)
        by, _, _ = self.built(log)
        self.assertEqual({None}, {by[r][c] for c in WAIT_COLUMNS})
        self.assertEqual(4.2, by[r]["speed_mps"])  # the speed of the OS fix keeps its own column
        self.run_all(log)
        row = self.csv_rows("out/entries.csv")[0]
        self.assertEqual({""}, {row[c] for c in WAIT_COLUMNS})

    def test_wait_strings(self):
        w = A.parse_wait(GOT)
        self.assertEqual({"speed": 6.14, "sacc": 0.42, "waited": 3.2}, w)
        self.assertEqual([float, float, float], [type(w[k]) for k in ("speed", "sacc", "waited")])
        self.assertEqual({"waited": 10.0}, A.parse_wait(TIMEOUT))
        self.assertEqual({"speed": 0.0, "waited": 0.0}, A.parse_wait("speed=0.00;waited=0.0s"))
        # a value that does not read is dropped by itself, never an error
        self.assertEqual({"waited": 3.2}, A.parse_wait("speed=fast;sacc=-0.42;waited=3.2s;junk;odd=1"))
        self.assertEqual({"speed": 6.14}, A.parse_wait("speed=6.14;sacc=NaN;waited=soon"))
        self.assertEqual({"sacc": 0.42}, A.parse_wait("speed=6,14;sacc=0.42;waited=s"))
        self.assertEqual({"waited": 3.0}, A.parse_wait("waited=3;speed=" + "9" * 5000))
        self.assertEqual({}, A.parse_wait(""))
        self.assertEqual({}, A.parse_wait("none"))
        self.assertIsNone(A.parse_wait(None))
        self.assertIsNone(A.parse_wait(3.2))
        # the other parsers are as they were
        self.assertEqual({"steps": 7}, A.parse_motion("steps=7"))
        self.assertEqual({"fixes": 3}, A.parse_probe("fixes=3;waited=3.2s"))

    def test_the_summary_counts_waits_per_os_event(self):
        log = Log()
        a, b, c, d = (region(f"b{i}", 1) for i in range(1, 5))
        # two rows and two workers, one wait: the first worker gave up, the second started late and found a speed
        log.received("e1", a, 0).received("e1", b, 0)
        log.wait("e1", 10.1, "timeout", TIMEOUT, attempt="attempt-1").wait("e1", 12.1, "got", "speed=5.80;sacc=0.40;waited=12.0s", attempt="attempt-2")
        log.received("e2", c, 100).wait("e2", 103.3, "got", GOT)
        log.received("e3", d, 200).wait("e3", 210.1, "timeout", TIMEOUT)
        self.run_all(log)
        summary = (self.root / "out" / "summary.md").read_text(encoding="utf-8")
        self.assertIn("- 속도 기다림: got 2번, timeout 1번 (", summary)
        self.assertIn("중앙값: 7.6초(2번), `timeout`: 1번", summary)
        self.assertIn("| 진단 | speed_wait | 4 |", summary)  # the table of types counts lines
        self.assertIn("모르는 type: 없음", summary)
        self.assertIn("모르는 outcome: 없음", summary)
        # the heading no longer says the speed is kept out of the decision, and the text says where it is used
        self.assertIn("\n### 진입 뒤 GPS 속도 기록\n", summary)
        self.assertNotIn("판단에 쓰지 않음", summary)
        self.assertIn('센다. 개발자 설정의 "GPS 속도로 판단"이 켜져 있으면 진입 판단이 이 속도를 최대 10초 기다렸다가 쓴다(`speed_wait`).\n', summary)
        # one line at the end of the sub-section; the sections around it keep their place
        marks = [summary.index(h) for h in ("### 1분 걸음 확인", "### 진입 뒤 GPS 속도 기록", "- 속도 기록:", "- 속도 기다림:", "## 8. 전달")]
        self.assertEqual(sorted(marks), marks)

    def test_the_summary_says_so_when_there_is_no_wait(self):
        log = Log()
        r = region("b1", 1)
        log.received("e1", r, 0).probe("e1", 0.1, "started").start("e1", 0.2).request("e1", r, 0.3).result("e1", r, 0.4)
        log.probe("e1", 60.2, "finished", PROBE)  # the window was recorded, with the decision not waiting for it
        self.run_all(log)
        summary = (self.root / "out" / "summary.md").read_text(encoding="utf-8")
        self.assertIn("- 속도 기다림: 기록 없음 (", summary)
        self.assertNotIn("`waited`", summary)
        self.assertNotIn("| speed_wait |", summary)

    def test_a_wait_outcome_the_tool_does_not_know_is_listed_not_dropped(self):
        self.assertEqual({"got", "timeout"}, A.KNOWN_OUTCOMES["speed_wait"])
        self.assertEqual("진단", A.CATEGORY["speed_wait"])
        log = Log()
        r = region("b1", 1)
        log.received("e1", r, 0).wait("e1", 4.1, "late", "speed=6.14;waited=4.0s")
        self.run_all(log)
        summary = (self.root / "out" / "summary.md").read_text(encoding="utf-8")
        self.assertIn("모르는 outcome: speed_wait=late(1)", summary)
        self.assertIn("모르는 type: 없음", summary)
        self.assertIn("- 속도 기다림: late 1번 (", summary)
        self.assertIn("중앙값: 없음, `timeout`: 0번", summary)
        row = self.csv_rows("out/entries.csv")[0]
        self.assertEqual(("late", "4.0", "6.14", ""), tuple(row[c] for c in WAIT_COLUMNS))  # shown as written

    def test_a_line_without_an_event_id_reaches_no_entry_and_is_counted_by_itself(self):
        log = Log()
        r = region("b1", 1)
        log.received("e1", r, 0).wait("e1", 3.3, "got", GOT).wait(None, 50, "timeout", TIMEOUT).wait(None, 60, "timeout", TIMEOUT)
        by, _, _ = self.built(log)
        self.assertEqual(("got", 3.2), (by[r]["wait_outcome"], by[r]["wait_s"]))
        self.run_all(log)
        summary = (self.root / "out" / "summary.md").read_text(encoding="utf-8")
        self.assertIn("- 속도 기다림: got 1번, timeout 2번 (", summary)

    def test_the_columns_follow_the_probe_and_stay_out_of_the_label_sheet(self):
        i = A.ENTRY_COLUMNS.index("probe_span_s")
        self.assertEqual(WAIT_COLUMNS + ["motion"], A.ENTRY_COLUMNS[i + 1:i + 6])
        self.assertEqual(sorted(WAIT_COLUMNS[1:]), sorted(A.WAIT_COLUMNS.values()))
        self.assertEqual([], [c for c in WAIT_COLUMNS if c in A.LABEL_COLUMNS])
        self.assertEqual([], [c for c in A.LABEL_COLUMNS if "wait" in c])


# What every version would have done at one entry, as the app writes it (core/motion/Shadow.kt shadowEntries()): a line
# per version saying what that version read, then the two speeds every line was given. This one is a bus at 22 km/h.
GIVEN = ";speed=6.14;trail=2.03"
RIDING = "activity=vehicle;age=12s;prev=still;since=300s"
BUNDLE = {
    "steps60": ("hold:speed_above_threshold", "steps=48213;counting=61s" + GIVEN),
    "activity": ("hold:activity_vehicle", RIDING + GIVEN),
    "activity-poll": ("hold:speed_above_threshold", "activity=walking;age=40s;prev=vehicle;since=95s" + GIVEN),
    "hybrid": ("hold:activity_vehicle", "steps=48213;counting=61s;" + RIDING + GIVEN),
}
# A slow arrival without any speed: the versions that count steps wait for their step check, the other two alert.
WALK = {
    "steps60": ("check_steps", "steps=100;counting=0s"),
    "activity": ("alert_now", "none"),
    "activity-poll": ("alert_now", "activity=walking;age=20s;prev=still;since=80s"),
    "hybrid": ("check_steps", "steps=100;counting=0s"),
}
STEP_CHECK = "counted=12;window=60s;counting=61s;rate=12.0"  # core/motion/Shadow.kt shadowStepCheck()
SHADOW_CELLS = ["shadow_steps60", "shadow_activity", "shadow_activity_poll", "shadow_hybrid", "judged_speed_mps", "trail_speed_mps",
                "shadow_step_count", "trans_activity", "trans_age_s", "trans_prev_activity", "trans_since_s", "poll_activity",
                "poll_age_s", "step60_outcome", "step60_per_min"]
# What became of the entry under each version (its shadow holds), and how many seconds after the OS event.
END_CELLS = ["end_steps60", "end_s_steps60", "end_activity", "end_s_activity", "end_activity_poll", "end_s_activity_poll",
             "end_hybrid", "end_s_hybrid"]
FORBIDDEN = ("%", "정확", "우수", "점수", "순위", "더 좋")  # counts and nothing else: no share, no score, no ranking
BUNDLE_CELLS = ("hold:speed_above_threshold", "hold:activity_vehicle", "hold:speed_above_threshold", "hold:activity_vehicle",
                6.14, 2.03, 48213, "vehicle", 12, "still", 300, "walking", 40)
WALK_CELLS = ("check_steps", "alert_now", "alert_now", "check_steps", None, None, 100, None, None, None, None, "walking", 20)


class Shadow(Case):
    """shadow_entry: what every version would have done at an entry, a bundle of one line per version from each worker.
    shadow_step_check: the steps counted in the minute after. Both are shown next to what the app did, never as it."""

    def cells(self, row):
        return tuple(row[c] for c in SHADOW_CELLS[:13])

    def test_a_bundle_is_on_every_entry_of_its_os_event(self):
        log = Log()
        a, b, other = region("brandA", 1), region("brandB", 1), region("brandC", 1)
        riding = "steps=48213;counting=61s;" + RIDING
        log.received("ev", a, 0).received("ev", b, 0).start("ev", 0.2).shadow("ev", 0.3)
        log.hold("ev", a, 0.4, variant="hybrid", motion=riding, reason="activity_vehicle", attempt="attempt-1")
        log.hold("ev", b, 0.5, variant="hybrid", motion=riding, reason="activity_vehicle", attempt="attempt-1")
        log.step_check("ev", 60.4, "walking", STEP_CHECK)
        log.received("ev2", other, 100).start("ev2", 100.2).request("ev2", other, 100.3).result("ev2", other, 100.4)  # switched off
        by, _, _ = self.built(log)
        for rid in (a, b):
            self.assertEqual(BUNDLE_CELLS + ("walking", 12.0), tuple(by[rid][c] for c in SHADOW_CELLS))
            self.assertEqual([float, float, int, int, int, int, float],
                             [type(by[rid][c]) for c in ("judged_speed_mps", "trail_speed_mps", "shadow_step_count", "trans_age_s",
                                                         "trans_since_s", "poll_age_s", "step60_per_min")])
            self.assertEqual("", by[rid]["flags"])  # the line of the version that ran says what the app did
            self.assertEqual(("hybrid", riding), (by[rid]["variant"], by[rid]["motion"]))  # the real ones, not a line's
        self.assertEqual({None}, {by[other][c] for c in SHADOW_CELLS})
        # the lines fill only their own columns: every other one is what it is without them
        plain = Log()
        plain.events = [e for e in log.events if not e["type"].startswith("shadow_")]
        without, _, _ = self.built(plain)
        rest = [c for c in A.ENTRY_COLUMNS if c not in SHADOW_CELLS + END_CELLS]
        for rid in (a, b, other):
            self.assertEqual([without[rid][c] for c in rest], [by[rid][c] for c in rest])
            self.assertEqual({None}, {without[rid][c] for c in SHADOW_CELLS + END_CELLS})
        self.run_all(log)
        rows = self.csv_rows("out/entries.csv")
        written = ("hold:speed_above_threshold", "hold:activity_vehicle", "hold:speed_above_threshold", "hold:activity_vehicle",
                   "6.14", "2.03", "48213", "vehicle", "12", "still", "300", "walking", "40", "walking", "12.0")
        self.assertEqual([written, written, ("",) * 15], [tuple(r[c] for c in SHADOW_CELLS) for r in rows])

    def test_a_row_takes_the_bundle_of_the_worker_that_handled_it(self):
        log = Log()
        a, b = region("b1", 1), region("b2", 1)
        # one OS event worked on by two workers (two registration attempts): each read for itself and wrote a bundle
        log.received("ev", a, 0).received("ev", b, 0).start("ev", 0.2)
        log.shadow("ev", 0.3, WALK, attempt="attempt-1").shadow("ev", 0.4, BUNDLE, attempt="attempt-2")
        log.request("ev", a, 0.5, variant="activity", attempt="attempt-1").result("ev", a, 0.6)
        log.hold("ev", b, 0.7, variant="activity", motion=RIDING, reason="activity_vehicle", attempt="attempt-2")
        by, _, _ = self.built(log)
        self.assertEqual(WALK_CELLS, self.cells(by[a]))    # the first bundle, although a later one exists
        self.assertEqual(BUNDLE_CELLS, self.cells(by[b]))
        self.assertEqual(["", ""], [by[r]["flags"] for r in (a, b)])
        # a step check that was skipped says whose it was as well
        other = Log()
        r = region("b3", 1)
        other.received("ev", r, 0).start("ev", 0.2).shadow("ev", 0.3, WALK, attempt="attempt-1").shadow("ev", 0.4, BUNDLE, attempt="attempt-2")
        other.add("hold_skipped", 0.5, "daily_cap", eventId="ev", regionId=r, reason="geofence", variant="steps60",
                  motion="steps=100;counting=0s", attemptId="attempt-1")
        other.suppressed("ev", r, 0.6, "daily_cap", variant="steps60", motion="steps=100;counting=0s", attempt="attempt-1")
        by, _, _ = self.built(other)
        self.assertEqual((WALK_CELLS, "HOLD_SKIPPED", ""), (self.cells(by[r]), by[r]["decision_path"], by[r]["flags"]))

    def test_the_last_bundle_stands_in_when_the_attempt_is_unknown(self):
        log = Log()
        unknown, unmatched, bare, plain, mixed = (region(f"b{i}", 1) for i in range(1, 6))
        # the region's own record carries no attempt id
        log.received("e1", unknown, 0).start("e1", 0.2).shadow("e1", 0.3, WALK, attempt="attempt-1").shadow("e1", 0.4, BUNDLE, attempt="attempt-2")
        log.hold("e1", unknown, 0.5, variant="activity", motion=RIDING, reason="activity_vehicle")
        # it carries one that no bundle has
        log.received("e2", unmatched, 100).start("e2", 100.2).shadow("e2", 100.3, BUNDLE, attempt="attempt-1").shadow("e2", 100.4, WALK, attempt="attempt-2")
        log.request("e2", unmatched, 100.5, variant="activity", attempt="attempt-9").result("e2", unmatched, 100.6)
        # nothing was recorded for the region at all: the columns are filled, and nothing is compared
        log.received("e3", bare, 200).start("e3", 200.2).shadow("e3", 200.3, WALK, attempt="attempt-1").shadow("e3", 200.4, BUNDLE, attempt="attempt-2")
        # the lines themselves carry no attempt id: they are one bundle
        log.received("e4", plain, 300).start("e4", 300.2).shadow("e4", 300.3, WALK, attempt=None)
        log.request("e4", plain, 300.5, variant="activity", attempt="attempt-1").result("e4", plain, 300.6)
        # two workers writing at the same time: the last bundle is the one the latest line belongs to, whole
        halves = [dict(list(WALK.items())[:2]), dict(list(WALK.items())[2:])]
        log.received("e5", mixed, 400).start("e5", 400.2).shadow("e5", 400.3, halves[0], attempt="attempt-1").shadow("e5", 400.4, BUNDLE, attempt="attempt-2")
        log.shadow("e5", 400.5, halves[1], attempt="attempt-1")
        by, _, _ = self.built(log)
        self.assertEqual([BUNDLE_CELLS, WALK_CELLS, BUNDLE_CELLS, WALK_CELLS, WALK_CELLS],
                         [self.cells(by[r]) for r in (unknown, unmatched, bare, plain, mixed)])
        self.assertEqual(["", "", "variant_missing;no_record", "", "variant_missing;no_record"],
                         [by[r]["flags"] for r in (unknown, unmatched, bare, plain, mixed)])

    def test_a_version_written_twice_in_a_bundle_counts_by_its_last_line(self):
        log = Log()
        again, partly = region("b1", 1), region("b2", 1)
        # the worker ran again and wrote its four lines again
        log.received("e1", again, 0).shadow("e1", 0.3, WALK, retry=0).shadow("e1", 30.3, BUNDLE, retry=1)
        # it ran again and got one line out
        log.received("e2", partly, 100).shadow("e2", 100.3, WALK).shadow("e2", 130.3, {"activity": ("hold:activity_vehicle", RIDING)}, retry=1)
        by, _, _ = self.built(log)
        self.assertEqual(BUNDLE_CELLS, self.cells(by[again]))
        self.assertEqual(("check_steps", "hold:activity_vehicle", "alert_now", "check_steps", None, None, 100, "vehicle", 12, "still", 300,
                          "walking", 20), self.cells(by[partly]))

    def test_the_hybrid_line_stands_in_for_a_line_that_is_not_there(self):
        log = Log()
        both, steps_only, none = region("b1", 1), region("b2", 1), region("b3", 1)
        log.received("e1", both, 0).shadow("e1", 0.3, {"hybrid": BUNDLE["hybrid"]})
        log.received("e2", steps_only, 100).shadow("e2", 100.3, {"steps60": WALK["steps60"], "activity-poll": WALK["activity-poll"]})
        log.received("e3", none, 200).shadow("e3", 200.3, {v: ("alert_now", "none") for v in WALK})
        by, _, _ = self.built(log)
        self.assertEqual((None, None, None, "hold:activity_vehicle", 6.14, 2.03, 48213, "vehicle", 12, "still", 300, None, None),
                         self.cells(by[both]))
        self.assertEqual(("check_steps", None, "alert_now", None, None, None, 100, None, None, None, None, "walking", 20),
                         self.cells(by[steps_only]))
        self.assertEqual(("alert_now",) * 4 + (None,) * 9, self.cells(by[none]))  # nothing was read and no speed was given

    def test_a_value_that_does_not_read_is_an_empty_cell(self):
        log = Log()
        r = region("b1", 1)
        log.received("e1", r, 0).shadow("e1", 0.3, {
            "steps60": ("check_steps", "steps=many;counting=61s;speed=fast;trail=2.03"),
            "activity": ("alert_now", "activity=;age=soon;prev=still;since=300s"),
            "activity-poll": (None, None),
            "hybrid": ("check_steps", 7),
        })
        log.step_check("e1", 60.4, "unknown", "counted=some;window=60s;rate=NaN")
        by, _, _ = self.built(log)
        self.assertEqual(("check_steps", "alert_now", None, "check_steps", None, 2.03, None, None, None, "still", 300, None, None,
                          "unknown", None), tuple(by[r][c] for c in SHADOW_CELLS))
        self.run_all(log)
        row = self.csv_rows("out/entries.csv")[0]
        self.assertEqual(("check_steps", "alert_now", "", "check_steps", "", "2.03", "", "", "", "still", "300", "", "", "unknown", ""),
                         tuple(row[c] for c in SHADOW_CELLS))

    def test_shadow_strings(self):
        s = A.parse_shadow(BUNDLE["hybrid"][1])
        self.assertEqual({"steps": 48213, "counting": 61, "activity": "vehicle", "age": 12, "prev": "still", "since": 300,
                          "speed": 6.14, "trail": 2.03}, s)
        self.assertEqual([int, int, int, int, float, float], [type(s[k]) for k in ("steps", "counting", "age", "since", "speed", "trail")])
        self.assertEqual({"steps": 0, "counting": 0}, A.parse_shadow("steps=0;counting=0s"))
        self.assertEqual({"speed": 0.0}, A.parse_shadow("speed=0.00"))          # nothing read, a speed given
        self.assertEqual({"trail": 2.03}, A.parse_shadow("trail=2.03"))
        self.assertEqual({}, A.parse_shadow("none"))                            # nothing read and no speed
        self.assertEqual({}, A.parse_shadow(""))
        self.assertIsNone(A.parse_shadow(None))
        self.assertIsNone(A.parse_shadow(6.14))
        # a value that does not read is dropped by itself, never an error
        self.assertEqual({}, A.parse_shadow("steps=many;counting=soon;activity=VEHICLE;age=-3s;prev=;since=1.5s;speed=fast;trail=NaN;junk;odd=1"))
        self.assertEqual({"steps": 7, "activity": "still", "age": 3, "trail": 2.03},
                         A.parse_shadow("steps=7;counting=x;activity=still;age=3s;speed=6,14;trail=2.03"))
        self.assertEqual({"age": 3}, A.parse_shadow("age=3s;steps=" + "9" * 5000 + ";speed=" + "9" * 400))
        c = A.parse_step_check(STEP_CHECK)
        self.assertEqual({"counted": 12, "window": 60, "counting": 61, "rate": 12.0}, c)
        self.assertEqual([int, int, int, float], [type(c[k]) for k in ("counted", "window", "counting", "rate")])
        self.assertEqual({"window": 60}, A.parse_step_check("window=60s"))      # nothing else was known
        self.assertEqual({"counted": 0, "window": 60, "counting": 61, "rate": 0.0}, A.parse_step_check("counted=0;window=60s;counting=61s;rate=0.0"))
        self.assertEqual({"counting": 61}, A.parse_step_check("rate=fast;counted=-1;window=s;counting=61;junk;steps=4"))
        self.assertEqual({}, A.parse_step_check(""))
        self.assertIsNone(A.parse_step_check(None))                             # a minute that was cut short has no numbers
        self.assertIsNone(A.parse_step_check(12))
        # the other parsers are as they were
        self.assertEqual({"steps": 7, "speed": "6.14"}, A.parse_motion("steps=7;speed=6.14"))
        self.assertEqual({"speed": 6.14}, A.parse_wait("speed=6.14;trail=2.03;steps=7"))
        self.assertEqual({"fixes": 3}, A.parse_probe("fixes=3;counted=12;rate=12.0"))

    def test_the_line_of_the_version_that_ran_is_checked_against_what_the_app_did(self):
        def flagged(variant, said, did, why=None, lines=None):
            log = Log()
            r = region("b1", 1)
            log.received("e1", r, 0).start("e1", 0.2)
            log.shadow("e1", 0.3, {**WALK, variant: (said, "none")} if lines is None else lines)
            if did == "hold":
                log.hold("e1", r, 0.4, variant=variant, reason=why, attempt="attempt-1")
            elif did == "skip":
                log.add("hold_skipped", 0.4, why, eventId="e1", regionId=r, reason="geofence", variant=variant, motion="steps=100;counting=0s",
                        attemptId="attempt-1")
                log.suppressed("e1", r, 0.5, why, variant=variant, attempt="attempt-1")
            elif did == "alert":
                log.request("e1", r, 0.4, variant=variant, attempt="attempt-1").result("e1", r, 0.5)
            elif did == "suppressed":
                log.suppressed("e1", r, 0.4, why, variant=variant, attempt="attempt-1")
            by, _, _ = self.built(log)
            return "shadow_mismatch" in by[r]["flags"].split(";")

        for variant, said, did, why, differs in (
            ("steps60", "check_steps", "hold", "step_check", False),
            ("hybrid", "check_steps", "skip", "brand_cooldown", False),            # no alert could go out: no hold either
            ("steps60", "check_steps", "alert", None, True),
            ("steps60", "check_steps", "hold", "speed_above_threshold", True),
            ("activity", "hold:activity_vehicle", "hold", "activity_vehicle", False),
            ("steps60", "hold:speed_above_threshold", "hold", "speed_above_threshold", False),
            ("hybrid", "hold:hold", "hold", "hold", False),                         # a hold without a reason of its own
            ("activity", "hold:activity_vehicle", "hold", "speed_above_threshold", True),
            ("activity", "hold:activity_vehicle", "alert", None, True),             # what a target that was not found looks like
            ("steps60", "hold:speed_above_threshold", "skip", "daily_cap", True),
            ("activity", "alert_now", "alert", None, False),
            ("activity-poll", "alert_now", "suppressed", "daily_cap", False),       # stopped by a limit: still "alert now"
            ("activity", "alert_now", "hold", "activity_vehicle", True),
            ("steps60", "alert_now", "skip", "daily_cap", True),
            ("activity", "alert_now", "nothing", None, False),                      # no record of what the app did
            ("activity", "perhaps", "alert", None, False),                          # an outcome this tool does not know
            ("activity", None, "alert", None, False),
        ):
            with self.subTest(variant=variant, said=said, did=did, why=why):
                self.assertEqual(differs, flagged(variant, said, did, why))
        # only the line of the version that ran is compared: the others may say anything
        self.assertFalse(flagged("activity", None, "alert", lines=WALK))
        self.assertFalse(flagged("steps60", None, "hold", "step_check", lines=WALK))
        # no line of that version, a version that is not on the list, or no version on the record: nothing to compare
        self.assertFalse(flagged("activity", None, "hold", "activity_vehicle", lines={"steps60": WALK["steps60"]}))
        self.assertFalse(flagged("newest", None, "hold", "activity_vehicle", lines=WALK))
        self.assertFalse(flagged(None, None, "hold", "activity_vehicle", lines=WALK))
        self.assertTrue(flagged("newest", None, "alert", lines={**WALK, "newest": ("hold:activity_vehicle", "none")}))
        # the plain rules
        self.assertFalse(A.shadow_differs("check_steps", "HOLD_ALERT", "step_check"))
        self.assertFalse(A.shadow_differs("check_steps", "HOLD_SKIPPED", None))
        self.assertTrue(A.shadow_differs("check_steps", "ALERT_NOW", None))
        self.assertFalse(A.shadow_differs("hold:x", "HOLD_OPEN", "x"))
        self.assertTrue(A.shadow_differs("hold:x", "HOLD_OPEN", "y"))
        self.assertTrue(A.shadow_differs("alert_now", "HOLD_DISCARD", "x"))
        self.assertFalse(A.shadow_differs("alert_now", "ALERT_NOW", None))

    def test_a_mismatch_is_written_next_to_the_other_flags(self):
        log = Log()
        r = region("b1", 1)
        log.received("e1", r, 0).shadow("e1", 0.3, WALK)  # no worker start in this log
        log.request("e1", r, 0.4, variant="steps60", motion="steps=100;counting=0s", attempt="attempt-1").result("e1", r, 0.5)
        self.run_all(log)
        row = self.csv_rows("out/entries.csv")[0]
        self.assertEqual(("no_worker_start;shadow_mismatch", "ALERT_NOW", "check_steps"), (row["flags"], row["decision_path"], row["shadow_steps60"]))

    def test_the_step_line_of_an_os_event_is_on_each_of_its_entries(self):
        log = Log()
        a, b, cut, twice, none = (region(f"b{i}", 1) for i in range(1, 6))
        log.received("e1", a, 0).received("e1", b, 0).step_check("e1", 60.4, "few", "counted=3;window=60s;counting=61s;rate=3.0")
        log.received("e2", cut, 100).step_check("e2", 130, "interrupted")
        # the service was stopped and started again within the minute: the later line
        log.received("e3", twice, 200).step_check("e3", 230, "interrupted").step_check("e3", 290, "walking", "counted=95;window=60s;counting=61s;rate=95.0")
        log.received("e4", none, 300)
        log.step_check(None, 400, "walking", STEP_CHECK)  # a line without an event id reaches no entry
        by, _, _ = self.built(log)
        self.assertEqual([("few", 3.0), ("few", 3.0), ("interrupted", None), ("walking", 95.0), (None, None)],
                         [(by[r]["step60_outcome"], by[r]["step60_per_min"]) for r in (a, b, cut, twice, none)])
        self.assertEqual({None}, {by[r][c] for r in by for c in SHADOW_CELLS[:13]})  # a step line fills only its two columns

    def sample(self):
        """What the app did at four entries (a step check that alerted, an alert at once, a skipped step check, a hold on a
        bus), and the lines a build that records every version would have written next to them."""
        log = Log()
        a, b, c, d = (region(f"b{i}", 1) for i in range(1, 5))
        riding = "steps=48213;counting=61s;" + RIDING
        log.registered(-10, [a, b, c, d])
        log.received("e1", a, 0).start("e1", 0.2).hold("e1", a, 0.5, motion="steps=100;counting=0s", attempt="attempt-1")
        log.recheck("e1", a, 61.5, "alert", motion="steps=180;counting=61s")
        log.request("e1", a, 61.6, variant="steps60").result("e1", a, 61.7).settled("e1", a, 61.8)
        log.received("e2", b, 100).start("e2", 100.2)
        log.request("e2", b, 100.5, motion="activity=walking;age=30s;prev=still;since=40s", attempt="attempt-1").result("e2", b, 100.6)
        log.received("e3", c, 200).start("e3", 200.2)
        log.add("hold_skipped", 200.4, "daily_cap", eventId="e3", regionId=c, reason="geofence", variant="steps60", motion="steps=0;counting=0s",
                attemptId="attempt-1")
        log.suppressed("e3", c, 200.5, "daily_cap", variant="steps60", motion="steps=0;counting=0s", limit=LIMIT, attempt="attempt-1")
        log.received("e4", d, 300).start("e4", 300.2).hold("e4", d, 300.5, variant="hybrid", motion=riding, reason="activity_vehicle", attempt="attempt-1")
        log.add("motion_register", 350, "registered", reason="transitions").add("motion_register", 350.1, "registered", reason="poll")
        log.add("motion_report", 351, "vehicle", reason="transition").add("motion_report", 400, "vehicle", reason="poll")
        log.add("step_probe", 500, "counted", reason="debug", motion="counted=42;window=30s;counting=31s")
        log.add("motion_report", 5000, "still", reason="transition")  # the log goes on after the last line added below
        plain = Log()
        plain.events = list(log.events)
        zero = {"steps60": ("check_steps", "steps=0;counting=0s"), "activity": ("alert_now", "none"),
                "activity-poll": ("alert_now", "none"), "hybrid": ("check_steps", "steps=0;counting=0s")}
        log.shadow("e1", 0.3, WALK).step_check("e1", 60.4, "walking", "counted=80;window=60s;counting=61s;rate=80.0")
        log.shadow("e2", 100.3, WALK).step_check("e2", 160.4, "few", "counted=2;window=60s;counting=61s;rate=2.0")
        log.shadow("e3", 200.3, zero).step_check("e3", 230, "interrupted")
        log.shadow("e4", 300.3, BUNDLE, attempt="attempt-1").shadow("e4", 300.4, BUNDLE, attempt="attempt-2")
        log.step_check("e4", 360.4, "unknown", "window=60s")
        # ... and what a build that follows every version's holds to the end writes as well: the versions that count
        # steps would have held the first three entries, every version the fourth. None of it is what the app did.
        for v in ("steps60", "hybrid"):
            log.shadow_hold("e1", a, 0.4, v).shadow_hold("e2", b, 100.4, v).shadow_hold("e3", c, 200.4, v, motion="steps=0;counting=0s")
        log.shadow_close("e1", a, 61.5).shadow_recheck("e1", a, 61.5, "recheck", "hybrid", motion="steps=180;counting=61s;rate=78.69;fix=none")
        log.shadow_close("e2", b, 161.5, drop="outside_recheck_range").shadow_close("e3", c, 261.5)
        for v, (outcome, motion) in BUNDLE.items():
            log.shadow_hold("e4", d, 300.45, v, outcome[len("hold:"):], motion.replace(GIVEN, ""))
        log.shadow_recheck("e4", d, 480.5, "recheck", "hybrid", motion="steps=48213;counting=241s;" + POSITIONED)
        log.shadow_close("e4", d, 2200, "hybrid", drop="expired").shadow_drop("e4", d, 2300, "switched_off", "activity")
        log.shadow_error(400, "read").shadow_recheck("e9", region("b9", 1), 450, "recheck")  # a failed pass, a line without its hold
        return plain, log, (a, b, c, d)

    def test_what_the_app_did_is_counted_as_before(self):
        plain, log, regions = self.sample()
        before, episodes_before, extras_before = self.built(plain)
        after, episodes_after, extras_after = self.built(log)
        rest = [c for c in A.ENTRY_COLUMNS if c not in SHADOW_CELLS + END_CELLS]
        for rid in regions:
            self.assertEqual([before[rid][c] for c in rest], [after[rid][c] for c in rest])   # flags, version and motion among them
            self.assertEqual({None}, {before[rid][c] for c in SHADOW_CELLS + END_CELLS})
        # the lines were read, all the same: every version has an end at every entry
        self.assertEqual([("HOLD_ALERT", "ALERT_NOW", "ALERT_NOW", "HOLD_LOST"), ("HOLD_DISCARD", "ALERT_NOW", "ALERT_NOW", "HOLD_LOST"),
                          ("HOLD_ALERT", "ALERT_NOW", "ALERT_NOW", "HOLD_LOST"), ("HOLD_LOST", "HOLD_CUT", "HOLD_LOST", "HOLD_DISCARD")],
                         [tuple(after[rid][c] for c in END_CELLS[::2]) for rid in regions])
        self.assertEqual(["steps60", "activity", "steps60", "hybrid"], [after[r]["variant"] for r in regions])
        self.assertEqual([(ep["label"], ep["path"], ep["steps_per_min"], ep["steps_trusted"]) for ep in episodes_before],
                         [(ep["label"], ep["path"], ep["steps_per_min"], ep["steps_trusted"]) for ep in episodes_after])
        shadow_before, shadow_after = extras_before.pop("shadow"), extras_after.pop("shadow")
        self.assertEqual(extras_before, extras_after)
        self.assertEqual(([], 0, 0, 0), (shadow_before["episodes"], shadow_before["stray"], shadow_before["repeated"], shadow_before["loose"]))
        self.assertEqual((10, 1, 0, 0), (len(shadow_after["episodes"]), shadow_after["stray"], shadow_after["repeated"], shadow_after["loose"]))
        self.assertEqual(A.alert_attempts(list(before.values()), episodes_before), A.alert_attempts(list(after.values()), episodes_after))

        def outputs(one):
            root = Path(tempfile.mkdtemp(prefix="analyze-test-"))
            self.addCleanup(shutil.rmtree, root, True)
            write_pull(root, "20270115-170000", one.lines())
            with contextlib.redirect_stdout(io.StringIO()):
                A.merge(root)
                self.assertEqual(0, A.classify(root))
            return {rel: (root / rel).read_text(encoding="utf-8-sig") for rel in ("out/summary.md", "out/motion_reports.csv", "labels.csv")}

        def what_the_app_did(summary):
            """The summary without the sub-section on these lines (the tables of the shadow holds are in it) and without
            the three places that count lines of the log."""
            self.assertNotIn("### 네 방식의 결말 × 정답", summary)  # the other new part needs labels: there are none here
            head, tail = summary.split("### 판단 방식 동시 기록\n", 1)
            lines = (head + tail[tail.index("## 8. 전달"):]).split("\n")
            return [x for x in lines if not x.startswith(("- 이벤트 ", "| 20270115-170000 |")) and "| shadow_" not in x]

        without, with_lines = outputs(plain), outputs(log)
        self.assertEqual(without["out/motion_reports.csv"], with_lines["out/motion_reports.csv"])
        self.assertEqual(without["labels.csv"], with_lines["labels.csv"])
        self.assertEqual(what_the_app_did(without["out/summary.md"]), what_the_app_did(with_lines["out/summary.md"]))
        for summary in (without["out/summary.md"], with_lines["out/summary.md"]):
            # the steps the app read: two holds, a recheck, and a skipped check with its suppressed alert. Not one line more.
            self.assertIn("- 로그 전체에서 steps 값이 적힌 읽기 5건 중 양수 3건, 0 2건 (진입·재확인 이벤트 모두)", summary)
            self.assertIn("| steps60 | 2 | 1 | 0 | 1 | 0 |", summary)  # entries by version and delivery: no line became an entry
            self.assertNotIn("variant_changed", summary)
            self.assertNotIn("버전 값이 없는 진입", summary)
        self.assertIn("- 이벤트 25건, 읽지 못한 줄 0건", without["out/summary.md"])
        self.assertIn("- 이벤트 72건, 읽지 못한 줄 0건", with_lines["out/summary.md"])  # 20 lines, 4 step lines, 23 of the holds
        self.assertNotIn("가상", without["out/summary.md"])
        self.assertIn("| steps60 | 0 | 2 | 1 | 0 | 1 | 0 | 0 |", with_lines["out/summary.md"])  # the shadow ends are in their own table
        self.assertIn("(`shadow_end_mismatch`): 0건", with_lines["out/summary.md"])

    def test_the_summary_counts_decisions_per_os_event(self):
        log = Log()
        a, b, c, d, e, f = (region(f"b{i}", 1) for i in range(1, 7))
        riding = "steps=48213;counting=61s;" + RIDING
        # two rows and two workers: the last bundle is the one counted. One of its rows alerted although its line says hold.
        log.received("e1", a, 0).received("e1", b, 0).shadow("e1", 0.3, WALK, attempt="attempt-1").shadow("e1", 0.4, BUNDLE, attempt="attempt-2")
        log.hold("e1", a, 0.5, variant="hybrid", motion=riding, reason="activity_vehicle", attempt="attempt-2")
        log.request("e1", b, 0.6, variant="hybrid", motion=riding, attempt="attempt-2").result("e1", b, 0.7)
        log.step_check("e1", 60.4, "walking", STEP_CHECK)
        log.received("e2", c, 100).shadow("e2", 100.3, WALK).hold("e2", c, 100.5, variant="hybrid", motion="steps=100;counting=0s", attempt="attempt-1")
        log.step_check("e2", 160.4, "few", "counted=2;window=60s;counting=61s;rate=2.0")
        # every version said the same
        log.received("e3", d, 200).shadow("e3", 200.3, {v: ("alert_now", "none") for v in WALK})
        log.request("e3", d, 200.5, variant="hybrid", attempt="attempt-1").result("e3", d, 200.6)
        log.step_check("e3", 230, "interrupted").step_check("e3", 231, "interrupted")
        # a bundle short of two lines, and an entry with nothing recorded next to it
        log.received("e4", e, 300).shadow("e4", 300.3, {"steps60": WALK["steps60"], "hybrid": WALK["hybrid"]})
        log.received("e5", f, 400).request("e5", f, 400.5, variant="hybrid").result("e5", f, 400.6)
        # lines of an OS event whose entry is not in this log
        log.shadow("gone", 500, WALK).step_check("gone", 560, "few", "counted=2;window=60s;counting=61s;rate=2.0")
        self.run_all(log)
        summary = (self.root / "out" / "summary.md").read_text(encoding="utf-8")
        self.assertIn("- 동시 기록이 있는 OS 이벤트: 4건 (진입 OS 이벤트 5건 중)", summary)
        self.assertIn("- 진입 줄이 없는 OS 이벤트의 동시 기록 5줄은 세지 않음", summary)
        self.assertIn("| 방식 | alert_now | check_steps | hold:activity_vehicle | hold:speed_above_threshold |\n|---|---|---|---|---|\n"
                      "| steps60 | 1 | 2 | 0 | 1 |\n| activity | 2 | 0 | 1 | 0 |\n| activity-poll | 2 | 0 | 0 | 1 |\n| hybrid | 1 | 2 | 1 | 0 |\n", summary)
        self.assertIn("- 네 방식의 판단이 모두 같았던 이벤트 1건, 달랐던 이벤트 2건, 네 방식의 줄이 다 있지는 않은 이벤트 1건\n", summary)
        self.assertIn("- 1분 뒤 걸음(`shadow_step_check`): few 1건, interrupted 1건, walking 1건 (", summary)
        self.assertIn("- 실제 방식의 줄과 실제 동작이 다른 진입(`shadow_mismatch`): 1건 (", summary)
        self.assertNotIn("실제 방식 것만", summary)  # what the paragraph said before the shadow holds
        self.assertIn("마지막 줄만 센다. 보류 뒤의 결말은 방식마다 가상 보류로 따라간다. 가상 보류는 알림을 보내지 않고 알림 한도도 보지 않는다.\n", summary)
        self.assertIn("(지점 행 단위. 대상 지점을 찾지 못해 보류가 되지 않은 진입은 다르게 보일 수 있다)\n- 가상 보류 기록 없음\n\n## 8. 전달", summary)
        self.assertNotIn("가상 결말", summary)  # no table without a line of the holds
        self.assertIn("| 동시 기록 | shadow_entry | 22 |", summary)  # the table of types counts lines
        self.assertIn("| 동시 기록 | shadow_step_check | 5 |", summary)
        self.assertIn("모르는 type: 없음", summary)
        self.assertIn("모르는 outcome: 없음", summary)
        # a sub-section of its own at the end of section 7; the ones around it keep their place
        marks = [summary.index(h) for h in ("### 진입 뒤 GPS 속도 기록", "- 속도 기다림:", "### 판단 방식 동시 기록",
                                            "- 동시 기록이 있는 OS 이벤트", "## 8. 전달")]
        self.assertEqual(sorted(marks), marks)
        rows = self.csv_rows("out/entries.csv")
        self.assertEqual([False, True, False, False, False, False], ["shadow_mismatch" in r["flags"].split(";") for r in rows])
        # counts and nothing else: no share, no score, no ranking of the versions
        section = summary[summary.index("### 판단 방식 동시 기록"):summary.index("## 8. 전달")]
        for word in FORBIDDEN:
            self.assertNotIn(word, section)

    def test_the_summary_says_so_when_nothing_was_recorded_side_by_side(self):
        log = Log()
        r = region("b1", 1)
        log.received("e1", r, 0).start("e1", 0.1).request("e1", r, 0.2).result("e1", r, 0.3)
        self.run_all(log)
        summary = (self.root / "out" / "summary.md").read_text(encoding="utf-8")
        self.assertIn("\n### 판단 방식 동시 기록\n\n- 동시 기록 없음\n\n## 8. 전달\n", summary)
        self.assertNotIn("shadow_", summary)

    def test_all_versions_agreeing_and_no_step_line(self):
        log = Log()
        r = region("b1", 1)
        log.received("e1", r, 0).shadow("e1", 0.3, {v: ("hold:speed_above_threshold", "speed=6.14") for v in WALK})
        self.run_all(log)
        summary = (self.root / "out" / "summary.md").read_text(encoding="utf-8")
        self.assertIn("| 방식 | alert_now | check_steps | hold:speed_above_threshold |\n|---|---|---|---|\n| steps60 | 0 | 0 | 1 |\n", summary)
        self.assertIn("- 네 방식의 판단이 모두 같았던 이벤트 1건, 달랐던 이벤트 0건\n", summary)
        self.assertIn("- 1분 뒤 걸음(`shadow_step_check`): 기록 없음 (", summary)
        self.assertIn("(`shadow_mismatch`): 0건", summary)
        self.assertNotIn("세지 않음", summary)

    def test_outcomes_and_versions_the_tool_does_not_know_are_listed_not_dropped(self):
        self.assertEqual({"walking", "few", "unknown", "interrupted"}, A.KNOWN_OUTCOMES["shadow_step_check"])
        self.assertNotIn("shadow_entry", A.KNOWN_OUTCOMES)  # hold:<reason> is an open set
        self.assertEqual(("동시 기록", "동시 기록"), (A.CATEGORY["shadow_entry"], A.CATEGORY["shadow_step_check"]))
        log = Log()
        r = region("b1", 1)
        lines = {**WALK, "activity": ("hold:something_new", "none"), "hybrid": ("wait_and_see", "none"), "newest": ("alert_now", "none")}
        log.received("e1", r, 0).shadow("e1", 0.3, lines).step_check("e1", 60.4, "paused", STEP_CHECK)
        self.run_all(log)
        summary = (self.root / "out" / "summary.md").read_text(encoding="utf-8")
        self.assertIn("모르는 outcome: shadow_step_check=paused(1)", summary)
        self.assertIn("모르는 type: 없음", summary)
        self.assertIn("| 방식 | alert_now | check_steps | hold:something_new | wait_and_see |\n|---|---|---|---|---|\n"
                      "| steps60 | 0 | 1 | 0 | 0 |\n| activity | 0 | 0 | 1 | 0 |\n| activity-poll | 1 | 0 | 0 | 0 |\n"
                      "| hybrid | 0 | 0 | 0 | 1 |\n| newest | 1 | 0 | 0 | 0 |\n", summary)
        self.assertIn("- 1분 뒤 걸음(`shadow_step_check`): paused 1건 (", summary)
        row = self.csv_rows("out/entries.csv")[0]
        self.assertEqual(("hold:something_new", "wait_and_see", "paused", "12.0"),
                         (row["shadow_activity"], row["shadow_hybrid"], row["step60_outcome"], row["step60_per_min"]))  # shown as written

    def test_the_columns_come_before_the_flags_and_stay_out_of_the_label_sheet(self):
        i = A.ENTRY_COLUMNS.index("flags")
        self.assertEqual(END_CELLS, A.ENTRY_COLUMNS[i - 8:i])
        self.assertEqual(["limit_region_h"] + SHADOW_CELLS, A.ENTRY_COLUMNS[i - 24:i - 8])
        self.assertEqual(["flags", "scenario", "alight_ms", "note"], A.ENTRY_COLUMNS[i:])
        self.assertEqual(len(A.ENTRY_COLUMNS), len(set(A.ENTRY_COLUMNS)))
        self.assertEqual(SHADOW_CELLS[:4], list(A.SHADOW_COLUMNS.values()))
        self.assertEqual(list(A.VARIANT_READS), list(A.SHADOW_COLUMNS))  # a column for every version, in the app's order
        self.assertEqual(list(A.VARIANT_READS), list(A.END_COLUMNS))     # and two for its end, in the same order
        self.assertEqual(END_CELLS, [c for pair in A.END_COLUMNS.values() for c in pair])
        self.assertEqual([], [c for c in A.LABEL_COLUMNS if c in SHADOW_CELLS + END_CELLS or "shadow" in c or c.startswith("end")])
        log = Log()
        r = region("b1", 1)
        log.received("e1", r, 0).shadow("e1", 0.3).step_check("e1", 60.4, "few", "counted=2;window=60s;counting=61s;rate=2.5")
        for v, (outcome, motion) in BUNDLE.items():
            log.shadow_hold("e1", r, 0.4, v, outcome[len("hold:"):], motion.replace(GIVEN, ""))
        log.shadow_recheck("e1", r, 180.4, "recheck", "activity", motion=POSITIONED).shadow_close("e1", r, 360.4, "activity")
        log.shadow_close("e1", r, 420.4, "hybrid", drop="outside_recheck_range").shadow_drop("e1", r, 500, "switched_off", "steps60")
        self.run_all(log)
        row = self.csv_rows("out/entries.csv")[0]
        self.assertEqual(("HOLD_CUT", "", "HOLD_ALERT", "360.4", "HOLD_OPEN", "", "HOLD_DISCARD", "420.4"), tuple(row[c] for c in END_CELLS))
        self.assertEqual(A.LABEL_COLUMNS, list(self.csv_rows("labels.csv")[0]))
        sheet = (self.root / "labels.csv").read_text(encoding="utf-8-sig")
        for hidden in ("shadow", "hold:", "vehicle", "6.14", "2.03", "48213", "few", "2.5", "HOLD_", "ALERT", "360.4", "420.4", "would", "switched"):
            self.assertNotIn(hidden, sheet)  # the sheet stays blind to what any version would have done, and to how it ended


class ShadowHolds(Case):
    """shadow_hold, shadow_recheck, shadow_alert, shadow_drop: what would have become of an entry under every version.
    Each version's holds fold the way real holds do, and end apart from the others. Shown next to what the app did."""

    def ends(self, row):
        return tuple(row[c] for c in END_CELLS)

    def test_holds_of_one_group_fold_into_one_episode_per_version(self):
        log = Log()
        first, second, other = region("brandX", 1), region("brandX", 2), region("brandY", 1)
        log.received("e1", first, 0).received("e1", other, 0).start("e1", 0.2).shadow("e1", 0.3, WALK)
        for v in ("steps60", "hybrid"):  # the two versions that wait for their step check hold; the other two alert
            log.shadow_hold("e1", first, 0.4, v).shadow_hold("e1", other, 0.4, v)
        log.received("e2", second, 30).start("e2", 30.2).shadow("e2", 30.3, WALK)
        for v in ("steps60", "hybrid"):
            log.shadow_hold("e2", second, 30.4, v)
        # a hold carries its latest entry's ids, so the lines of brandX are written under e2
        log.shadow_close("e1", other, 60.4)                                       # steps60, brandY: an alert after a minute
        log.shadow_recheck("e2", second, 90.4, "recheck")
        log.shadow_close("e2", second, 200, "hybrid", drop="outside_recheck_range")  # hybrid ends first, and only its own hold
        log.shadow_close("e2", second, 270.4)                                     # steps60, brandX
        by, real, extras = self.built(log)
        sh = extras["shadow"]
        self.assertEqual([("steps60", ("b", "brandX"), 2, 2, "alert", "HOLD_ALERT"), ("steps60", ("b", "brandY"), 1, 1, "alert", "HOLD_ALERT"),
                          ("hybrid", ("b", "brandX"), 2, 1, "discard", "HOLD_DISCARD"), ("hybrid", ("b", "brandY"), 1, 0, "open", "HOLD_OPEN")],
                         [(ep["variant"], ep["group"], len(ep["holds"]), len(ep["rechecks"]), ep["end"], ep["path"]) for ep in sh["episodes"]])
        self.assertEqual((0, 0, 0), (sh["stray"], sh["repeated"], sh["loose"]))
        # rows folded into one hold share its end, each timed from its own OS event
        self.assertEqual(("HOLD_ALERT", 270.4, "ALERT_NOW", 0.3, "ALERT_NOW", 0.3, "HOLD_DISCARD", 200.0), self.ends(by[first]))
        self.assertEqual(("HOLD_ALERT", 240.4, "ALERT_NOW", 0.3, "ALERT_NOW", 0.3, "HOLD_DISCARD", 170.0), self.ends(by[second]))
        self.assertEqual(("HOLD_ALERT", 60.4, "ALERT_NOW", 0.3, "ALERT_NOW", 0.3, "HOLD_OPEN", None), self.ends(by[other]))
        self.assertEqual([float, float, float], [type(by[first][c]) for c in ("end_s_steps60", "end_s_activity", "end_s_hybrid")])
        # nothing of it is a real hold, a real alert or a flag
        self.assertEqual([], real)
        self.assertEqual({"NO_RECORD"}, {by[r]["decision_path"] for r in by})
        self.assertEqual({"variant_missing;no_record"}, {by[r]["flags"] for r in by})

    def test_a_hold_after_thirty_minutes_starts_a_new_episode_and_an_open_one_is_told_by_the_end_of_the_log(self):
        log = Log()
        first, second, lost, late = region("brandY", 1), region("brandY", 2), region("brandZ", 1), region("brandY", 3)
        log.received("e1", first, 0).shadow("e1", 0.3, WALK).shadow_hold("e1", first, 0.4)
        log.received("e0", lost, 100).shadow("e0", 100.3, WALK).shadow_hold("e0", lost, 100.4)
        log.received("e3", late, 1700).shadow("e3", 1700.3, WALK).shadow_hold("e3", late, 1700.4)   # within the 30 minutes: folded
        log.received("e2", second, 2000).shadow("e2", 2000.3, WALK).shadow_hold("e2", second, 2000.4)
        by, _, extras = self.built(log)
        episodes = extras["shadow"]["episodes"]
        self.assertEqual([(2, "replaced", "HOLD_LOST"), (1, "open", "HOLD_LOST"), (1, "open", "HOLD_OPEN")],
                         [(len(ep["holds"]), ep["end"], ep["path"]) for ep in episodes])
        # replaced by a later hold; the log goes on for 1900 s after the hold; the log ends with it
        self.assertEqual([("HOLD_LOST", None), ("HOLD_LOST", None), ("HOLD_LOST", None), ("HOLD_OPEN", None)],
                         [(by[r]["end_steps60"], by[r]["end_s_steps60"]) for r in (first, late, lost, second)])
        # right at the edge: 30 minutes to the millisecond is still the same hold, and still open
        edge = Log()
        edge.received("e1", first, 0).shadow_hold("e1", first, 0).received("e2", second, 1800).shadow_hold("e2", second, 1800)
        by, _, extras = self.built(edge)
        self.assertEqual([(2, "HOLD_OPEN")], [(len(ep["holds"]), ep["path"]) for ep in extras["shadow"]["episodes"]])
        self.assertEqual(["HOLD_OPEN", "HOLD_OPEN"], [by[r]["end_steps60"] for r in (first, second)])

    def test_a_hold_ends_at_an_alert_a_drop_or_the_switch(self):
        log = Log()
        a, b, c, d, e = (region(f"b{i}", 1) for i in range(1, 6))
        for i, rid in enumerate((a, b, c, d, e)):
            log.received(f"e{i}", rid, i * 10).shadow(f"e{i}", i * 10 + 0.3, WALK).shadow_hold(f"e{i}", rid, i * 10 + 0.4)
        log.shadow_recheck("e0", a, 60.4, "alert", worker="speed-probe").shadow_alert("e0", a, 60.5)  # the first step check
        log.shadow_recheck("e1", b, 190.4, "recheck", motion=POSITIONED).shadow_close("e1", b, 1900, drop="expired")
        log.shadow_close("e2", c, 200.4, drop="outside_recheck_range")
        log.shadow_drop("e3", d, 300, "switched_off")
        log.shadow_recheck("e4", e, 400, "drop").shadow_drop("e4", e, 400, "vanished")  # a reason this tool does not know: a drop all the same
        by, _, extras = self.built(log)
        self.assertEqual(["alert", "discard", "discard", "cut", "discard"], [ep["end"] for ep in extras["shadow"]["episodes"]])
        self.assertEqual([("HOLD_ALERT", 60.5), ("HOLD_DISCARD", 1890.0), ("HOLD_DISCARD", 180.4), ("HOLD_CUT", None), ("HOLD_DISCARD", 360.0)],
                         [(by[r]["end_steps60"], by[r]["end_s_steps60"]) for r in (a, b, c, d, e)])
        self.assertEqual({("NO_HOLD", None)}, {(by[r]["end_hybrid"], by[r]["end_s_hybrid"]) for r in by})  # only steps60 has holds here
        self.assertEqual(0, extras["shadow"]["stray"])

    def test_lines_without_an_open_hold_are_counted_apart(self):
        log = Log()
        r, other = region("b1", 1), region("b2", 1)
        log.shadow_recheck("e0", r, 5, "alert").shadow_alert("e0", r, 5)              # the hold's own line is not in this log
        log.received("e1", r, 10).shadow("e1", 10.3, WALK).shadow_hold("e1", r, 10.4)
        log.shadow_close("e1", r, 70.4)
        log.shadow_close("e1", r, 75)                                                 # the process died before the result was stored
        log.shadow_drop("e7", r, 80)                                                  # some other hold's line
        log.shadow_recheck("e1", r, 85, "recheck", "hybrid")                          # a version without a hold of its own
        log.shadow_recheck("e9", other, 90, "recheck").shadow_recheck("e9", "place-1", 95, "recheck")
        by, _, extras = self.built(log)
        sh = extras["shadow"]
        self.assertEqual((8, 2, 1), (sh["stray"], sh["repeated"], len(sh["episodes"])))
        self.assertEqual(("HOLD_ALERT", 60.4), (by[r]["end_steps60"], by[r]["end_s_steps60"]))  # the first end stands
        # a new hold of the group is a new episode, and the lines after it are its own again
        log.received("e2", r, 100).shadow("e2", 100.3, WALK).shadow_hold("e2", r, 100.4).shadow_close("e2", r, 160.4, drop="outside_recheck_range")
        log.shadow_close("e1", r, 170)                                                # the first hold's lines once more: not this end's
        by, _, extras = self.built(log)
        sh = extras["shadow"]
        self.assertEqual((10, 2, ["HOLD_ALERT", "HOLD_DISCARD"]), (sh["stray"], sh["repeated"], [ep["path"] for ep in sh["episodes"]]))
        self.assertEqual(("HOLD_DISCARD", 60.4), (by[r]["end_steps60"], by[r]["end_s_steps60"]))  # one row per (OS event, region): e2's

    def test_lines_of_the_same_millisecond_keep_the_order_of_the_file(self):
        log = Log()
        r, other = region("b1", 1), region("b2", 1)
        log.received("e1", r, 0).shadow("e1", 0.3, WALK).shadow_hold("e1", r, 5).shadow_close("e1", r, 5)
        log.received("e2", other, 10).shadow("e2", 10.3, WALK).shadow_close("e2", other, 15).shadow_hold("e2", other, 15)
        by, _, extras = self.built(log)
        self.assertEqual([("HOLD_ALERT", 5.0), ("HOLD_OPEN", None)], [(by[x]["end_steps60"], by[x]["end_s_steps60"]) for x in (r, other)])
        self.assertEqual(2, extras["shadow"]["stray"])

    def test_a_target_that_was_not_found_is_an_alert_at_once(self):
        log = Log()
        gone, kept = region("brandA", 1), region("brandA", 2)
        log.received("e1", gone, 0).received("e1", kept, 0).start("e1", 0.2).shadow("e1", 0.3, WALK)
        log.shadow_hold("e1", gone, 0.9, outcome="no_target").shadow_hold("e1", kept, 0.9)
        log.shadow_hold("e1", gone, 0.9, "hybrid", "no_target")
        log.shadow_close("e1", kept, 60.9)
        log.shadow_recheck("e1", gone, 100, "recheck", "hybrid")  # nothing was held under hybrid: a line without a hold
        by, _, extras = self.built(log)
        sh = extras["shadow"]
        self.assertEqual([("steps60", 1, "HOLD_ALERT")], [(ep["variant"], len(ep["holds"]), ep["path"]) for ep in sh["episodes"]])
        self.assertEqual(1, sh["stray"])
        # timed by the shadow_hold line (the real path alerts there), not by the entry line; the region next to it is held
        self.assertEqual(("ALERT_NOW", 0.9, "ALERT_NOW", 0.3, "ALERT_NOW", 0.3, "ALERT_NOW", 0.9), self.ends(by[gone]))
        self.assertEqual(("HOLD_ALERT", 60.9, "ALERT_NOW", 0.3, "ALERT_NOW", 0.3, "NO_HOLD", None), self.ends(by[kept]))

    def test_without_a_hold_the_entry_line_says_how_it_ended(self):
        log = Log()
        walked, old, bare, odd = (region(f"b{i}", 1) for i in range(1, 5))
        log.received("e1", walked, 0).shadow("e1", 0.3, WALK)        # a build from before the shadow holds
        log.received("e2", old, 100).shadow("e2", 100.7, BUNDLE)
        log.received("e3", bare, 200).start("e3", 200.1).request("e3", bare, 200.2).result("e3", bare, 200.3)  # nothing recorded side by side
        log.received("e4", odd, 300).shadow("e4", 300.3, {"steps60": ("wait_and_see", "none"), "activity": (None, None)})
        by, _, extras = self.built(log)
        self.assertEqual(("NO_HOLD", None, "ALERT_NOW", 0.3, "ALERT_NOW", 0.3, "NO_HOLD", None), self.ends(by[walked]))
        self.assertEqual(("NO_HOLD", None) * 4, self.ends(by[old]))
        self.assertEqual((None,) * 8, self.ends(by[bare]))
        self.assertEqual((None,) * 8, self.ends(by[odd]))  # an outcome this tool does not know, no outcome, no line
        self.assertEqual(([], 0), (extras["shadow"]["episodes"], extras["shadow"]["stray"]))
        self.run_all(log)
        rows = self.csv_rows("out/entries.csv")
        self.assertEqual([("NO_HOLD", "", "ALERT_NOW", "0.3", "ALERT_NOW", "0.3", "NO_HOLD", ""), ("NO_HOLD", "") * 4, ("",) * 8, ("",) * 8],
                         [tuple(r[c] for c in END_CELLS) for r in rows])
        summary = (self.root / "out" / "summary.md").read_text(encoding="utf-8")
        self.assertIn("- 가상 보류 기록 없음\n", summary)
        self.assertNotIn("| shadow_hold |", summary)

    def test_a_row_takes_the_holds_of_the_worker_that_handled_it(self):
        log = Log()
        a, b, c, d = (region(f"b{i}", 1) for i in range(1, 5))
        # one OS event worked on by two workers: the first read a walk, the second a ride. Each made the holds of its own decisions.
        log.received("ev", a, 0).received("ev", b, 0).start("ev", 0.2)
        log.shadow("ev", 0.3, WALK, attempt="attempt-1").shadow("ev", 0.5, BUNDLE, attempt="attempt-2")
        for rid in (a, b):
            log.shadow_hold("ev", rid, 0.6, "activity", "activity_vehicle", RIDING, attempt="attempt-2")
        log.request("ev", a, 0.7, variant="activity", attempt="attempt-1").result("ev", a, 0.8)
        log.hold("ev", b, 0.9, variant="activity", motion=RIDING, reason="activity_vehicle", attempt="attempt-2")
        log.shadow_close("ev", a, 180.6, "activity", attempt="attempt-2").shadow_close("ev", b, 200, "activity", drop="outside_recheck_range", attempt="attempt-2")
        # the hold carries an attempt id the line does not have: it stands in when the line says the version held
        log.received("e3", c, 300).shadow("e3", 300.3, BUNDLE, attempt=None)
        log.shadow_hold("e3", c, 300.4, "activity", "activity_vehicle", RIDING, attempt="attempt-7").shadow_close("e3", c, 480.4, "activity", attempt="attempt-7")
        # the worker ran again and alerted, after holding the first time: the hold is there, and its end counts
        log.received("e4", d, 500).shadow("e4", 500.3, {"activity": ("hold:activity_vehicle", RIDING)}).shadow_hold("e4", d, 500.4, "activity", "activity_vehicle", RIDING)
        log.shadow("e4", 530.3, {"activity": ("alert_now", "none")}, retry=1).shadow_close("e4", d, 680.4, "activity")
        by, _, _ = self.built(log)
        self.assertEqual([("alert_now", "ALERT_NOW", 0.3), ("hold:activity_vehicle", "HOLD_DISCARD", 200.0),
                          ("hold:activity_vehicle", "HOLD_ALERT", 180.4), ("alert_now", "HOLD_ALERT", 180.4)],
                         [(by[r]["shadow_activity"], by[r]["end_activity"], by[r]["end_s_activity"]) for r in (a, b, c, d)])
        self.assertEqual(["", ""], [by[r]["flags"] for r in (a, b)])  # a alerted at once, b's real hold is still open: nothing to say

    def test_the_end_of_the_version_that_ran_is_checked_against_the_real_end(self):
        def flags(real, virtual, variant="steps60", mine="steps60"):
            """The flags of an entry that really went `real` under `variant`, with the shadow end `virtual` for `mine`."""
            log = Log()
            r = region("b1", 1)
            log.received("e1", r, 0).start("e1", 0.2)
            if virtual is not None:
                log.shadow("e1", 0.3, {**WALK, mine: ("alert_now" if virtual == "ALERT_NOW" else "check_steps", "steps=100;counting=0s")})
            if virtual not in (None, "ALERT_NOW", "NO_HOLD"):
                log.shadow_hold("e1", r, 0.4, mine)
            if real == "ALERT_NOW":
                log.request("e1", r, 0.5, variant=variant, attempt="attempt-1").result("e1", r, 0.6)
            elif real == "HOLD_SKIPPED":
                log.add("hold_skipped", 0.5, "daily_cap", eventId="e1", regionId=r, reason="geofence", variant=variant, attemptId="attempt-1")
                log.suppressed("e1", r, 0.6, "daily_cap", variant=variant, attempt="attempt-1")
            elif real != "NO_RECORD":
                log.hold("e1", r, 0.5, variant=variant, attempt="attempt-1")
            if real == "HOLD_ALERT":
                log.recheck("e1", r, 61.5, "alert", variant=variant).request("e1", r, 61.6, variant=variant).result("e1", r, 61.7).settled("e1", r, 61.8)
            elif real == "HOLD_DISCARD":
                log.recheck("e1", r, 61.5, "drop", variant=variant).discarded("e1", r, 61.6, "outside_recheck_range")
            if virtual == "HOLD_ALERT":
                log.shadow_close("e1", r, 60.4, mine)
            elif virtual == "HOLD_DISCARD":
                log.shadow_close("e1", r, 60.4, mine, drop="outside_recheck_range")
            elif virtual == "HOLD_CUT":
                log.shadow_drop("e1", r, 60.4, "switched_off", mine)
            if "HOLD_LOST" in (real, virtual):
                log.add("motion_report", 5000, "still", reason="transition")  # the log goes on for more than 30 minutes
            by, _, _ = self.built(log)
            self.assertEqual((real, virtual), (by[r]["decision_path"], by[r][A.END_COLUMNS[mine][0]]))
            return by[r]["flags"].split(";")

        compared = ("ALERT_NOW", "HOLD_ALERT", "HOLD_DISCARD")
        self.assertEqual(compared, A.END_COMPARED)
        for real in A.PATH_ORDER:
            for virtual in A.END_ORDER + [None]:
                if {real, virtual} == {"HOLD_OPEN", "HOLD_LOST"}:
                    continue  # one log cannot both end within 30 minutes and go on for longer
                with self.subTest(real=real, virtual=virtual):
                    differs = real in compared and virtual in compared and real != virtual
                    self.assertEqual(differs, "shadow_end_mismatch" in flags(real, virtual))
        self.assertEqual(7 * 8 - 2, sum(1 for real in A.PATH_ORDER for virtual in A.END_ORDER + [None] if {real, virtual} != {"HOLD_OPEN", "HOLD_LOST"}))
        # it comes after the flag on the entry line, which is checked by itself
        self.assertEqual(["shadow_mismatch", "shadow_end_mismatch"], flags("ALERT_NOW", "HOLD_ALERT"))
        self.assertEqual(["shadow_mismatch"], flags("ALERT_NOW", "NO_HOLD"))
        self.assertEqual(["shadow_end_mismatch"], flags("HOLD_DISCARD", "HOLD_ALERT"))
        self.assertEqual([""], flags("HOLD_ALERT", "HOLD_ALERT"))
        # only the end of the version that ran is compared: the other versions may end any way they like
        self.assertEqual([""], flags("ALERT_NOW", "HOLD_DISCARD", variant="activity", mine="hybrid"))
        self.assertEqual([""], flags("ALERT_NOW", "HOLD_ALERT", variant="activity-poll", mine="steps60"))
        # a version that is not on the list has no end to compare
        self.assertEqual([""], flags("ALERT_NOW", "HOLD_ALERT", variant="newest", mine="steps60"))

    def story(self):
        """Six entries of a build that follows every version's holds: two of one brand whose holds fold (the first
        arrived 100 s earlier), a ride every version held, a target that was not found, an entry with nothing recorded
        next to it, and one right at the end of the log. Then lines that reach no entry."""
        log = Log()
        a2, a, b, c, f, d = region("brandA", 2), region("brandA", 1), region("b2", 1), region("b3", 1), region("b5", 1), region("b4", 1)
        log.received("e0", a2, -100).start("e0", -99.8).shadow("e0", -99.7, WALK).hold("e0", a2, -99.5, motion="steps=100;counting=0s", attempt="attempt-1")
        log.received("e1", a, 0).start("e1", 0.2).shadow("e1", 0.3, WALK).hold("e1", a, 0.5, motion="steps=150;counting=100s", attempt="attempt-1")
        for v in ("steps60", "hybrid"):
            log.shadow_hold("e0", a2, -99.6, v).shadow_hold("e1", a, 0.4, v, motion="steps=150;counting=100s")
        log.shadow_close("e1", a, 50.4)                                           # steps60, brandA: both rows
        log.shadow_close("e1", a, 55)                                             # written again after the process died
        log.recheck("e1", a, 61.5, "alert", motion="steps=300;counting=161s").request("e1", a, 61.6, variant="steps60").result("e1", a, 61.7)
        log.settled("e1", a, 61.8)
        log.shadow_close("e1", a, 200, "hybrid", drop="outside_recheck_range")    # hybrid, brandA: both rows
        # a ride: every version would have held, and the real one alerted (say its target was looked up too late)
        log.received("e2", b, 100).start("e2", 100.2).shadow("e2", 100.3, BUNDLE)
        for v, (outcome, motion) in BUNDLE.items():
            log.shadow_hold("e2", b, 100.4, v, outcome[len("hold:"):], motion.replace(GIVEN, ""))
        log.request("e2", b, 100.5, variant="steps60", motion="steps=48213;counting=61s", attempt="attempt-1").result("e2", b, 100.6)
        log.shadow_recheck("e2", b, 280.4, "recheck", motion="steps=48213;counting=241s;rate=0.00;fix=skip")
        log.shadow_close("e2", b, 280.4, "activity").shadow_close("e2", b, 400.4).shadow_drop("e2", b, 450, "switched_off", "activity-poll")
        # no target: nothing to hold, the real path alerts
        log.received("e3", c, 200).start("e3", 200.2).shadow("e3", 200.3, WALK).shadow_hold("e3", c, 200.9, outcome="no_target")
        log.request("e3", c, 201, variant="steps60", motion="steps=100;counting=0s", attempt="attempt-1").result("e3", c, 201.1)
        log.received("e5", f, 300).start("e5", 300.2).request("e5", f, 300.3).result("e5", f, 300.4)
        log.shadow_error(500, "read").shadow_error(600, "store").shadow_error(601, "read")
        log.shadow_recheck("lost", region("brandG", 1), 700, "alert").shadow_alert("lost", region("brandG", 1), 700)  # no hold line in this log
        log.shadow_hold("gone", region("brandH", 1), 800).shadow_close("gone", region("brandH", 1), 900, drop="expired")  # no entry in this log
        log.received("e4", d, 2490).shadow("e4", 2490.3, WALK)
        for v in ("steps60", "hybrid"):
            log.shadow_hold("e4", d, 2490.4, v)
        return log, (a2, a, b, c, f, d)

    def test_the_story_row_by_row(self):
        log, (a2, a, b, c, f, d) = self.story()
        by, _, extras = self.built(log)
        self.assertEqual([("HOLD_ALERT", 150.4, "ALERT_NOW", 0.3, "ALERT_NOW", 0.3, "HOLD_DISCARD", 300.0),
                          ("HOLD_ALERT", 50.4, "ALERT_NOW", 0.3, "ALERT_NOW", 0.3, "HOLD_DISCARD", 200.0),
                          ("HOLD_ALERT", 300.4, "HOLD_ALERT", 180.4, "HOLD_CUT", None, "HOLD_LOST", None),
                          ("ALERT_NOW", 0.9, "ALERT_NOW", 0.3, "ALERT_NOW", 0.3, "NO_HOLD", None),
                          (None,) * 8,
                          ("HOLD_OPEN", None, "ALERT_NOW", 0.3, "ALERT_NOW", 0.3, "HOLD_OPEN", None)],
                         [self.ends(by[r]) for r in (a2, a, b, c, f, d)])
        self.assertEqual(["HOLD_ALERT", "HOLD_ALERT", "ALERT_NOW", "ALERT_NOW", "ALERT_NOW", "NO_RECORD"],
                         [by[r]["decision_path"] for r in (a2, a, b, c, f, d)])
        self.assertEqual([False, False, True, False, False, False], ["shadow_end_mismatch" in by[r]["flags"].split(";") for r in (a2, a, b, c, f, d)])
        sh = extras["shadow"]
        self.assertEqual((9, 4, 2, 3), (len(sh["episodes"]), sh["stray"], sh["repeated"], sh["loose"]))

    def test_the_summary_counts_ends_per_entry_row(self):
        log, _ = self.story()
        self.run_all(log)
        summary = (self.root / "out" / "summary.md").read_text(encoding="utf-8")
        self.assertIn("- 동시 기록이 있는 OS 이벤트: 5건 (진입 OS 이벤트 6건 중)", summary)
        self.assertIn("- 진입 줄이 없는 OS 이벤트의 동시 기록 3줄은 세지 않음", summary)      # the hold of `gone` and its two last lines
        self.assertIn("- 1분 뒤 걸음(`shadow_step_check`): 기록 없음 (", summary)               # no line of the holds is taken for a step line
        self.assertIn("- 가상 보류(`shadow_hold`) 11줄이 방식별 묶음 9개로 합쳐짐 (", summary)
        self.assertIn("대상 지점을 찾지 못한 `no_target` 1줄은 보류가 아니라 바로 알림\n", summary)
        self.assertIn("| 방식 | ALERT_NOW | HOLD_ALERT | HOLD_DISCARD | HOLD_OPEN | HOLD_LOST | HOLD_CUT | NO_HOLD |\n|---|---|---|---|---|---|---|---|\n"
                      "| steps60 | 1 | 3 | 0 | 1 | 0 | 0 | 0 |\n| activity | 4 | 1 | 0 | 0 | 0 | 0 | 0 |\n"
                      "| activity-poll | 4 | 0 | 0 | 0 | 0 | 1 | 0 |\n| hybrid | 0 | 0 | 2 | 1 | 1 | 0 | 1 |\n", summary)
        self.assertIn("| 방식 | 15초 이하 | 1분 이하 | 3분 이하 | 5분 이하 | 5분 초과 |\n|---|---|---|---|---|---|\n"
                      "| steps60 | 1 | 1 | 1 | 0 | 1 |\n| activity | 4 | 0 | 0 | 1 | 0 |\n"
                      "| activity-poll | 4 | 0 | 0 | 0 | 0 |\n| hybrid | 0 | 0 | 0 | 0 | 0 |\n", summary)
        self.assertIn("(짝 없는 줄): 4줄 (그중 끝난 묶음의 마지막 줄과 같은 보류의 줄 2줄:", summary)
        self.assertIn("- 가상 보류 처리 오류(`shadow_error`): read 2번, store 1번 (", summary)
        self.assertIn("(`shadow_end_mismatch`): 1건 (", summary)
        self.assertIn("가상 보류는 알림을 보내지 않고 알림 한도도 보지 않는다.\n", summary)
        self.assertNotIn("가상 보류 기록 없음", summary)
        for line in ("| 동시 기록 | shadow_hold | 12 |", "| 동시 기록 | shadow_recheck | 8 |", "| 동시 기록 | shadow_alert | 5 |",
                     "| 동시 기록 | shadow_drop | 3 |", "| 동시 기록 | shadow_error | 3 |", "| 동시 기록 | shadow_entry | 20 |"):
            self.assertIn(line, summary)  # the table of types counts lines
        self.assertIn("모르는 type: 없음", summary)
        self.assertIn("모르는 outcome: 없음", summary)
        # what the app did is counted from its own lines alone: the steps it read (two holds, a recheck, two alerts at
        # once) and its two holds in one episode. Not one line of the shadow holds is among them.
        self.assertIn("- 로그 전체에서 steps 값이 적힌 읽기 5건 중 양수 5건, 0 0건 (진입·재확인 이벤트 모두)", summary)
        self.assertIn("- 보류 2건이 묶음 1개로 합쳐짐.", summary)
        self.assertIn("- 보류가 없는데 나온 재확인·결말 이벤트: 0건", summary)
        # the tables of the holds close the sub-section; the ones around it keep their place
        marks = [summary.index(h) for h in ("### 판단 방식 동시 기록", "(`shadow_mismatch`)", "- 가상 보류(`shadow_hold`)", "방식 × 가상 결말",
                                            "방식 × 알림까지 걸린 시간", "(짝 없는 줄)", "(`shadow_error`)", "(`shadow_end_mismatch`)", "## 8. 전달")]
        self.assertEqual(sorted(marks), marks)
        # counts and nothing else: no share, no score, no ranking of the versions
        section = summary[summary.index("### 판단 방식 동시 기록"):summary.index("## 8. 전달")]
        self.assertIn("HOLD_DISCARD", section)
        for word in FORBIDDEN:
            self.assertNotIn(word, section)
        rows = self.csv_rows("out/entries.csv")
        self.assertEqual(["", "", "shadow_mismatch;shadow_end_mismatch", "shadow_mismatch", "", "variant_missing;no_worker_start;no_record"],
                         [r["flags"] for r in rows])
        self.assertEqual([("HOLD_ALERT", "150.4"), ("HOLD_ALERT", "50.4"), ("HOLD_ALERT", "300.4"), ("ALERT_NOW", "0.9"), ("", ""), ("HOLD_OPEN", "")],
                         [(r["end_steps60"], r["end_s_steps60"]) for r in rows])

    def test_the_summary_tells_the_ends_by_the_answers(self):
        log, regions = self.story()
        self.run_all(log)
        self.assertNotIn("네 방식의 결말", (self.root / "out" / "summary.md").read_text(encoding="utf-8"))  # no answers yet
        keys = {r["region_id"]: r["entry_key"] for r in self.csv_rows("out/keys.local.csv")}
        a2, a, b, c, f, d = (keys[rid] for rid in regions)
        # T0 is 17:00:00. The first ride's alert would have come at 17:00:50 under steps60: before 17:01:40, after 17:00:30.
        answers = {a2: ("버스", "17:01:40"), a: ("버스", "17:00:30"), b: ("지하철", ""), c: ("걷기", ""), f: ("걷기", ""), d: ("서있기", "")}
        sheet = self.csv_rows("labels.csv")
        for row in sheet:
            row["scenario"], row["alight_at"] = answers[row["entry_key"]]
        with open(self.root / "labels.csv", "w", encoding="utf-8-sig", newline="") as fh:
            w = csv.DictWriter(fh, fieldnames=A.LABEL_COLUMNS)
            w.writeheader()
            w.writerows(sheet)
        code, _ = self.run_all()
        self.assertEqual(0, code)
        summary = (self.root / "out" / "summary.md").read_text(encoding="utf-8")
        self.assertIn("| 방식 | 정답 | 내리기 전 알림 | 내린 뒤 알림 | 알림(하차 시각 없음) | 알림 없음(버림) | 안 끝남 |\n|---|---|---|---|---|---|---|\n"
                      "| steps60 | 버스 | 1 | 1 | 0 | 0 | 0 |\n| activity | 버스 | 2 | 0 | 0 | 0 | 0 |\n"
                      "| activity-poll | 버스 | 2 | 0 | 0 | 0 | 0 |\n| hybrid | 버스 | 0 | 0 | 0 | 2 | 0 |\n"
                      "| steps60 | 지하철 | 0 | 0 | 1 | 0 | 0 |\n| activity | 지하철 | 0 | 0 | 1 | 0 | 0 |\n"
                      "| activity-poll | 지하철 | 0 | 0 | 0 | 0 | 1 |\n| hybrid | 지하철 | 0 | 0 | 0 | 0 | 1 |\n", summary)
        # the walk without anything recorded next to it (f) is in no cell
        self.assertIn("| 방식 | 정답 | 알림 | 알림 없음(버림) | 안 끝남 |\n|---|---|---|---|---|\n"
                      "| steps60 | 걷기 | 1 | 0 | 0 |\n| activity | 걷기 | 1 | 0 | 0 |\n| activity-poll | 걷기 | 1 | 0 | 0 |\n| hybrid | 걷기 | 0 | 0 | 1 |\n"
                      "| steps60 | 서있기 | 0 | 0 | 1 |\n| activity | 서있기 | 1 | 0 | 0 |\n| activity-poll | 서있기 | 1 | 0 | 0 |\n| hybrid | 서있기 | 0 | 0 | 1 |\n",
                      summary)
        # a sub-section of section 10, after the table of what the app did
        marks = [summary.index(h) for h in ("## 10. 정답 라벨", "버전 × 정답 × 판단 경로", "### 네 방식의 결말 × 정답", "버스·지하철.", "걷기·서있기.",
                                            "## 11. 품질 경고")]
        self.assertEqual(sorted(marks), marks)
        self.assertIn("| steps60 | 버스 | 0 | 2 | 0 |\n", summary)  # the real table next to it is as it was: both rides ended in a real alert
        part = summary[summary.index("### 네 방식의 결말 × 정답"):summary.index("## 11. 품질 경고")]
        for word in FORBIDDEN:
            self.assertNotIn(word, part)
        # the plain rule, edge included: an alert at the very moment of alighting is not before it
        row = {"scenario": "버스", "alight_ms": T0 + 50_400, "received_ms": T0, "end_steps60": "HOLD_ALERT", "end_s_steps60": 50.4,
               "end_hybrid": "HOLD_CUT", "end_s_hybrid": None, "end_activity": None, "end_s_activity": None}
        self.assertEqual(("내린 뒤 알림", "안 끝남", None), tuple(A.end_against_answer(row, v) for v in ("steps60", "hybrid", "activity")))
        self.assertEqual("내리기 전 알림", A.end_against_answer({**row, "alight_ms": T0 + 50_401}, "steps60"))
        self.assertEqual("알림(하차 시각 없음)", A.end_against_answer({**row, "alight_ms": None}, "steps60"))
        self.assertEqual("알림", A.end_against_answer({**row, "scenario": "걷기", "alight_ms": None}, "steps60"))
        self.assertEqual("알림 없음(버림)", A.end_against_answer({**row, "end_steps60": "HOLD_DISCARD"}, "steps60"))
        self.assertEqual(["안 끝남"] * 4, [A.end_against_answer({**row, "end_steps60": k}, "steps60") for k in ("HOLD_OPEN", "HOLD_LOST", "HOLD_CUT", "NO_HOLD")])

    def test_one_kind_of_answer_alone_has_one_table(self):
        log, regions = self.story()
        self.run_all(log)
        sheet = self.csv_rows("labels.csv")
        for row in sheet:
            row["scenario"] = "걷기"
        with open(self.root / "labels.csv", "w", encoding="utf-8-sig", newline="") as fh:
            w = csv.DictWriter(fh, fieldnames=A.LABEL_COLUMNS)
            w.writeheader()
            w.writerows(sheet)
        self.run_all()
        summary = (self.root / "out" / "summary.md").read_text(encoding="utf-8")
        self.assertIn("### 네 방식의 결말 × 정답", summary)
        self.assertIn("| steps60 | 걷기 | 4 | 0 | 1 |\n| activity | 걷기 | 5 | 0 | 0 |\n| activity-poll | 걷기 | 4 | 0 | 1 |\n| hybrid | 걷기 | 0 | 2 | 3 |\n", summary)
        self.assertNotIn("내리기 전", summary)
        self.assertNotIn("| 서있기 |", summary)

    def test_the_time_to_an_alert_is_binned_at_its_edges(self):
        self.assertEqual(["15초 이하", "15초 이하", "1분 이하", "1분 이하", "3분 이하", "3분 이하", "5분 이하", "5분 이하", "5분 초과"],
                         [A.end_bin(s) for s in (0.0, 15.0, 15.1, 60.0, 60.1, 180.0, 180.1, 300.0, 300.1)])
        self.assertEqual(["15초 이하", "1분 이하", "3분 이하", "5분 이하", "5분 초과"], A.END_BIN_ORDER)

    def test_the_types_are_known_and_an_outcome_the_tool_does_not_know_is_listed_not_dropped(self):
        new = ("shadow_hold", "shadow_recheck", "shadow_alert", "shadow_drop", "shadow_error")
        self.assertEqual({"동시 기록"}, {A.CATEGORY[t] for t in new})
        self.assertEqual(new, A.SHADOW_HOLD_TYPES)
        self.assertEqual(("shadow_entry", "shadow_step_check") + new, A.SHADOW_TYPES)
        self.assertEqual([{"alert", "recheck", "drop"}, {"would_alert"}, {"expired", "outside_recheck_range", "switched_off"},
                          {"store", "read", "schedule", "pass"}], [A.KNOWN_OUTCOMES[t] for t in new[1:]])
        self.assertNotIn("shadow_hold", A.KNOWN_OUTCOMES)  # the reasons of a hold are an open set
        self.assertEqual(A.KNOWN_OUTCOMES["vehicle_recheck"], A.KNOWN_OUTCOMES["shadow_recheck"])
        log = Log()
        a, b, c = (region(f"b{i}", 1) for i in range(1, 4))
        for i, rid in enumerate((a, b, c)):
            log.received(f"e{i}", rid, i * 10).shadow(f"e{i}", i * 10 + 0.3, WALK).shadow_hold(f"e{i}", rid, i * 10 + 0.4, outcome="some_new_reason")
        log.shadow_recheck("e0", a, 60, "maybe").shadow_alert("e0", a, 61, outcome="sent")
        log.shadow_drop("e1", b, 70, "vanished").shadow_error(80, "boom").shadow_error(81, "pass").shadow_error(82, "schedule")
        self.run_all(log)
        summary = (self.root / "out" / "summary.md").read_text(encoding="utf-8")
        self.assertIn("모르는 outcome: shadow_alert=sent(1), shadow_drop=vanished(1), shadow_error=boom(1), shadow_recheck=maybe(1)\n", summary)
        self.assertIn("모르는 type: 없음", summary)
        self.assertIn("- 가상 보류 처리 오류(`shadow_error`): boom 1번, pass 1번, schedule 1번 (", summary)
        self.assertIn("| steps60 | 0 | 1 | 1 | 1 | 0 | 0 | 0 |\n", summary)  # the lines still end their holds: an alert, a drop, one open
        self.assertIn("(짝 없는 줄): 0줄 (", summary)

    def test_only_a_shadow_error_still_says_what_there_is(self):
        log = Log()
        r = region("b1", 1)
        log.received("e1", r, 0).start("e1", 0.1).request("e1", r, 0.2).result("e1", r, 0.3).shadow_error(5, "store")
        self.run_all(log)
        summary = (self.root / "out" / "summary.md").read_text(encoding="utf-8")
        self.assertNotIn("동시 기록 없음", summary)
        self.assertIn("- 동시 기록이 있는 OS 이벤트: 0건 (진입 OS 이벤트 1건 중)", summary)
        self.assertIn("- 가상 보류(`shadow_hold`) 0줄이 방식별 묶음 0개로 합쳐짐", summary)
        self.assertIn("| steps60 | 0 | 0 | 0 | 0 | 0 | 0 | 0 |", summary)
        self.assertIn("- 가상 보류 처리 오류(`shadow_error`): store 1번 (", summary)
        self.assertEqual({""}, {self.csv_rows("out/entries.csv")[0][c] for c in END_CELLS})


class MotionReports(Case):
    """motion_report: both kinds of OS report can be registered at once, and each kind has its own rhythm."""

    def test_the_gap_is_to_the_previous_report_of_the_same_kind(self):
        log = Log()
        log.add("motion_register", 0, "registered", reason="transitions").add("motion_register", 0.1, "registered", reason="poll")
        log.add("motion_report", 1, "still", reason="transition")
        log.add("motion_report", 30, "still", reason="poll")
        log.add("motion_report", 90, "still", reason="poll")
        log.add("motion_report", 100, "walking", reason="transition")
        log.add("motion_report", 150, "walking", reason="poll")
        log.add("motion_report", 160, "vehicle")                        # a line that does not say its kind: a kind of its own
        log.add("motion_report", 400, "vehicle", reason="transition")
        log.add("motion_report", 410, "vehicle")
        path = self.root / "one.jsonl"
        path.write_text("".join(x + "\n" for x in log.lines()), encoding="utf-8")
        rows = A.build_motion_reports(A.load_events(path)[0])
        self.assertEqual([("transition", None), ("poll", None), ("poll", 60), ("transition", 99), ("poll", 60), (None, None),
                          ("transition", 300), (None, 250)], [(r["reason"], r["gap_s"]) for r in rows])
        self.assertEqual([True] + [False] * 7, [r["after_register"] for r in rows])  # as before: whichever kind was registered
        self.run_all(log)
        written = self.csv_rows("out/motion_reports.csv")
        self.assertEqual(["", "", "60", "99", "60", "", "300", "250"], [r["gap_s"] for r in written])
        self.assertEqual(["received_ms", "received_local", "state", "reason", "gap_s", "after_register"], list(written[0]))

    def test_one_kind_alone_is_as_it_was(self):
        log = Log()
        for at in (0, 60, 125, 1000):
            log.add("motion_report", at, "still", reason="poll")
        path = self.root / "one.jsonl"
        path.write_text("".join(x + "\n" for x in log.lines()), encoding="utf-8")
        self.assertEqual([None, 60, 65, 875], [r["gap_s"] for r in A.build_motion_reports(A.load_events(path)[0])])


class PhoneState(Case):
    """The summary's lines on the state the OS last reported: one file per kind of report in builds that ask for both."""

    def summary_with(self, **store):
        log = Log()
        r = region("b1", 1)
        log.received("e1", r, 0).start("e1", 0.1).request("e1", r, 0.2).result("e1", r, 0.3)
        write_pull(self.root, "20270115-170000", log.lines())
        folder = self.root / "20270115-170000" / "raw" / "files" / "store"
        folder.mkdir()
        for name, state in store.items():
            (folder / (name + ".json")).write_text(json.dumps(state), encoding="utf-8")
        self.run_all()
        return (self.root / "out" / "summary.md").read_text(encoding="utf-8")

    def test_both_files(self):
        summary = self.summary_with(
            motion_activity={"state": "VEHICLE", "sinceMs": T0, "seenMs": T0 + 60_000, "previous": "STILL", "source": "os"},
            motion_activity_poll={"state": "WALKING", "sinceMs": T0 + 5_000, "seenMs": T0 + 65_000, "previous": None, "source": "os"})
        self.assertIn("- OS가 마지막으로 알려 준 상태(전환용, motion_activity.json): VEHICLE, 시작 2027-01-15 17:00:00, 마지막 확인 2027-01-15 17:01:00\n"
                      "- OS가 마지막으로 알려 준 상태(주기용, motion_activity_poll.json): WALKING, 시작 2027-01-15 17:00:05, 마지막 확인 2027-01-15 17:01:05\n",
                      summary)

    def test_without_the_poll_file_the_line_is_as_it_was(self):
        summary = self.summary_with(motion_activity={"state": "VEHICLE", "sinceMs": T0, "seenMs": T0 + 60_000})
        self.assertIn("- OS가 마지막으로 알려 준 상태(motion_activity.json): VEHICLE, 시작 2027-01-15 17:00:00, 마지막 확인 2027-01-15 17:01:00\n", summary)
        self.assertEqual(1, summary.count("OS가 마지막으로 알려 준 상태"))
        self.assertNotIn("주기용", summary)

    def test_the_poll_file_alone(self):
        summary = self.summary_with(motion_activity_poll={"state": "STILL", "sinceMs": T0, "seenMs": T0})
        self.assertIn("- OS가 마지막으로 알려 준 상태(주기용, motion_activity_poll.json): STILL, 시작 2027-01-15 17:00:00", summary)
        self.assertEqual(1, summary.count("OS가 마지막으로 알려 준 상태"))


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

    def test_nothing_private_from_the_shadow_holds_either(self):
        log, a, b = self.sample()  # two regions of one brand: one group
        other = region("secretbrand", 424244)
        log.shadow("e1", 0.15, WALK).shadow("e2", 100.15, WALK)
        log.shadow_hold("e1", a, 0.18, "steps60").shadow_hold("e2", b, 100.18, "steps60")
        log.shadow_hold("e1", a, 0.18, "hybrid").shadow_hold("e2", b, 100.18, "activity", "no_target", "none")
        log.shadow_recheck("e2", b, 160.2, "recheck", motion="steps=180;counting=61s;rate=78.69;fix_age=3s;acc=8;speed=6.14;dist=420m")
        log.shadow_close("e2", b, 340.2).shadow_drop("e1", a, 400, "switched_off", "hybrid").shadow_error(500, "store")
        log.shadow_alert("e7", other, 600)                                         # a line without its hold
        log.shadow_hold("e8", other, 700).shadow_close("e8", other, 760, drop="expired")  # a hold of an entry that is not in the log
        self.run_all(log)
        rows = self.csv_rows("out/entries.csv")
        self.assertEqual([("HOLD_ALERT", "340.2", "HOLD_CUT", ""), ("HOLD_ALERT", "240.2", "NO_HOLD", "")],
                         [(r["end_steps60"], r["end_s_steps60"], r["end_hybrid"], r["end_s_hybrid"]) for r in rows])
        self.assertEqual(("ALERT_NOW", "0.2"), (rows[1]["end_activity"], rows[1]["end_s_activity"]))  # by its no_target line
        summary = (self.root / "out" / "summary.md").read_text(encoding="utf-8")
        self.assertIn("- 가상 보류(`shadow_hold`) 4줄이 방식별 묶음 3개로 합쳐짐", summary)
        self.assertIn("(짝 없는 줄): 1줄", summary)
        for rel in ("out/entries.csv", "out/summary.md", "out/motion_reports.csv", "labels.csv"):
            text = (self.root / rel).read_text(encoding="utf-8-sig")
            for secret in ("12.345678", "98.765432", "secretbrand", "424242", "424243", "424244", SHADOW_WORKER, "420m", "dist=", "fix_age"):
                self.assertNotIn(secret, text, f"{secret} in {rel}")
        keys = (self.root / "out" / "keys.local.csv").read_text(encoding="utf-8-sig")
        self.assertIn("secretbrand", keys)
        self.assertNotIn("424244", keys)  # the local key file maps entries, and these lines have none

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
        self.assertNotIn("네 방식의 결말", summary)  # no shadow end on any labelled entry: the section is as it was
        self.assertIn("| steps60 | 서있기 | 0 | 1 |\n\n## 11. 품질 경고", summary)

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
        self.assertEqual(12, len(cmds))
        self.assertEqual(["files/store/settings.json", "files/store/motion_activity.json", "files/store/motion_activity_poll.json"],
                         [args[4] for args in cmds.values() if args[1] == "run-as" and args[3] == "cat"])  # one file each, and both state files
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

    def pulled(self, store):
        """Runs pull() against a made-up phone whose files/store holds `store` (name -> bytes). Returns (folder, info, asked)."""
        root = Path(tempfile.mkdtemp(prefix="analyze-pull-"))
        self.addCleanup(shutil.rmtree, root, True)
        buf = io.BytesIO()
        with tarfile.open(fileobj=buf, mode="w") as tf:
            tf.addfile(tarfile.TarInfo("files/geofence-debug/events.jsonl"), io.BytesIO(b""))
        asked = []

        def adb_read(adb, serial, name, pkg=A.PACKAGE):
            asked.append(name)
            args = A.read_commands(pkg)[name]
            if name == "log":
                return 0, buf.getvalue(), b""
            if args[1] == "run-as" and args[3] == "cat":
                body = store.get(args[4].rsplit("/", 1)[-1])
                # a missing file: the error text comes back where the data would be
                return 0, body if body is not None else f"cat: {args[4]}: No such file or directory\n".encode(), b""
            return 0, b"1800000100\n" if name == "clock" else b"", b""

        with mock.patch.object(A, "adb_read", adb_read), mock.patch.object(A, "find_adb", lambda explicit=None: Path("adb")):
            out, info = A.pull("SERIAL", root)
        return out, info, asked

    def test_the_state_kept_from_each_kind_of_report_is_pulled(self):
        transitions = json.dumps({"state": "VEHICLE", "sinceMs": T0, "seenMs": T0 + 60_000}).encode()
        poll = json.dumps({"state": "WALKING", "sinceMs": T0 + 5_000, "seenMs": T0 + 65_000}).encode()
        out, info, asked = self.pulled({"settings.json": b"{}", "motion_activity.json": transitions, "motion_activity_poll.json": poll})
        store = out / "raw" / "files" / "store"
        self.assertEqual((transitions, poll), ((store / "motion_activity.json").read_bytes(), (store / "motion_activity_poll.json").read_bytes()))
        self.assertEqual([], info["absent"])
        self.assertEqual(1, asked.count("activity_poll"))
        self.assertIn("raw/files/store/motion_activity_poll.json", info["files"])

    def test_a_phone_without_the_poll_state_file_is_pulled_as_before(self):
        out, info, _ = self.pulled({"settings.json": b"{}", "motion_activity.json": b'{"state":"STILL","sinceMs":1,"seenMs":2}'})
        store = out / "raw" / "files" / "store"
        self.assertEqual(["motion_activity.json", "settings.json"], sorted(p.name for p in store.iterdir()))
        self.assertEqual(["motion_activity_poll.json"], info["absent"])  # said, and the error text is not kept as data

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
