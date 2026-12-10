"""Синтетические замеры: не результаты живых экспериментов."""
import importlib.util
import json
import subprocess
import sys
import tempfile
from pathlib import Path
import unittest

SPEC = importlib.util.spec_from_file_location("compare_experiments", Path(__file__).resolve().parents[1] / "tools/compare-experiments.py")
MODULE = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(MODULE)


def row(mode, token_count=100, verdict="PASS", repeat=1, revision="rev1", environment="phone", **changes):
    usage = {
        "format": "dpai.experiment-usage", "version": 1, "calls": 2,
        "tokens": {"known": token_count}, "durationMs": 1000,
        "costUsd": "0.10", "observedUsd": "0.10", "costPartial": False,
        "costEstimated": False, "acceptance": verdict, "retries": 0, "reviewFindings": 0,
    }
    usage.update(changes)
    return {"case": "fixture", "revision": revision, "environment": environment,
            "repeat": repeat, "mode": mode, "usage": usage}


class ExperimentsTest(unittest.TestCase):
    def test_matched_comparison_counts_failed_work(self):
        report = MODULE.compare([row("A"), row("B", 80), row("A", repeat=2),
                                 row("B", 30, "FAIL", repeat=2, retries=2)])
        b = report["comparisons"]["B"]
        self.assertEqual(2, b["matched"])
        self.assertEqual(1, b["bothPassed"])
        self.assertEqual(1, b["baselineOnlyPassed"])
        self.assertEqual(-90, b["allMatched"]["tokens"]["difference"])
        self.assertEqual(-20, b["bothPassedMetrics"]["tokens"]["difference"])
        self.assertEqual(1, report["quality"]["B"]["FAIL"])
        self.assertEqual(2, report["quality"]["B"]["retries"])

    def test_revision_environment_and_repeat_are_not_interchangeable(self):
        b = MODULE.compare([row("A"), row("B", revision="rev2"), row("B", environment="pc"),
                            row("B", repeat=2)])["comparisons"]["B"]
        self.assertEqual(0, b["matched"])
        self.assertEqual(4, b["unpairedGroups"])
        self.assertIsNone(b["allMatched"]["tokens"]["difference"])

    def test_unknown_tokens_and_partial_cost_are_not_zero(self):
        b = MODULE.compare([row("A"), row("B", tokens={"known": 10, "incomplete": True},
                                          costPartial=True)])["comparisons"]["B"]
        self.assertEqual(0, b["allMatched"]["tokens"]["pairs"])
        self.assertIsNone(b["observedCost"]["difference"])
        self.assertEqual(1, b["allMatched"]["calls"]["pairs"])

    def test_estimates_and_observations_are_separated(self):
        b = MODULE.compare([row("A"), row("B", costEstimated=True, observedUsd=None),
                            row("A", repeat=2, costEstimated=True, observedUsd=None),
                            row("B", repeat=2, costEstimated=True, observedUsd=None, costUsd="0.03")])["comparisons"]["B"]
        self.assertEqual(0, b["observedCost"]["pairs"])
        self.assertEqual(1, b["estimatedCost"]["pairs"])
        self.assertEqual(MODULE.Decimal("-0.07"), b["estimatedCost"]["difference"])

    def test_resources_are_optional_and_compared_only_in_matching_pairs(self):
        def measured(elapsed, cpu, rss):
            return {"format": "dpai.experiment-resources", "version": 1,
                    "scope": "linux-waited-children", "elapsedMs": elapsed,
                    "cpuMs": cpu, "peakRssKiB": rss, "exitCode": 0}
        a = dict(row("A"), resources=measured(500, 300, 2048))
        b = dict(row("B"), resources=measured(400, 200, 3072))
        comparison = MODULE.compare([a, b, row("A", repeat=2), row("B", repeat=2)])["comparisons"]["B"]
        self.assertEqual(2, comparison["matched"])
        self.assertEqual(1, comparison["resourcesAllMatched"]["elapsedMs"]["pairs"])
        self.assertEqual(-100, comparison["resourcesAllMatched"]["elapsedMs"]["difference"])
        self.assertEqual(1024, comparison["resourcesBothPassed"]["peakRssKiB"]["difference"])
        b["resources"]["scope"] = "remote-unknown"
        with self.assertRaises(ValueError):
            MODULE.compare([a, b])

    @unittest.skipUnless(sys.platform == "linux", "RSS в КиБ определяется для Linux")
    def test_resource_measurement_preserves_exit_code_and_does_not_overwrite(self):
        script = Path(__file__).resolve().parents[1] / "tools/measure-experiment.py"
        with tempfile.TemporaryDirectory() as tmp:
            output = Path(tmp) / "measurement.json"
            command = [sys.executable, str(script), "--output", str(output), "--",
                       sys.executable, "-c", "raise SystemExit(7)"]
            run = subprocess.run(command, capture_output=True, check=False)
            self.assertEqual(7, run.returncode, run.stderr)
            snapshot = output.read_bytes()
            data = json.loads(snapshot)
            self.assertEqual(7, data["exitCode"])
            self.assertEqual("linux-waited-children", data["scope"])
            self.assertGreater(data["peakRssKiB"], 0)
            self.assertGreaterEqual(data["elapsedMs"], 0)
            self.assertGreaterEqual(data["cpuMs"], 0)
            self.assertEqual(1, subprocess.run(command, capture_output=True, check=False).returncode)
            self.assertEqual(snapshot, output.read_bytes())

    def test_plan_rotates_modes_and_excludes_unavailable_parallel_mode(self):
        spec = [{"case": "fixture", "revision": "rev1", "environment": "phone",
                 "repeats": 3, "modes": ["A", "B", "C"]}]
        plan = MODULE.make_plan(spec)
        self.assertEqual(["A", "B", "C", "B", "C", "A", "C", "A", "B"],
                         [s["mode"] for s in plan["slots"]])
        self.assertEqual(plan, MODULE.make_plan(spec))
        self.assertEqual(9, MODULE.coverage(plan, [])["planned"])
        self.assertFalse(MODULE.coverage(plan, [])["complete"])
        for bad in (spec * 2, [dict(spec[0], modes=["B"])],
                    [dict(spec[0], repeats=10001)], [dict(spec[0], modes=["A", "A"])]):
            with self.assertRaises(ValueError):
                MODULE.make_plan(bad)

    def test_coverage_reports_missing_failed_and_unplanned_runs(self):
        plan = MODULE.make_plan([{"case": "fixture", "revision": "rev1", "environment": "phone",
                                  "repeats": 1, "modes": ["A", "B"]}])
        partial = MODULE.coverage(plan, [row("A", verdict="FAIL")])
        self.assertEqual(1, partial["recorded"])
        self.assertEqual("B", partial["missing"][0]["mode"])
        self.assertTrue(MODULE.coverage(plan, [row("A", verdict="FAIL"), row("B")])["complete"])
        for bad in ([row("D")], [row("A", revision="rev2")], [row("A"), row("A")]):
            with self.assertRaises(ValueError):
                MODULE.coverage(plan, bad)

    def test_collect_uses_plan_identity_and_preserves_missing_slots(self):
        plan = MODULE.make_plan([{"case": "fixture", "revision": "rev1", "environment": "phone",
                                  "repeats": 1, "modes": ["A", "B"]}])
        with tempfile.TemporaryDirectory() as tmp:
            directory = Path(tmp)
            usage = directory / "00002.json"
            usage.write_text(json.dumps(row("B")["usage"]), encoding="utf-8")
            collected = MODULE.collect(plan, directory)
            self.assertEqual([row("B")], collected)
            self.assertEqual("A", MODULE.coverage(plan, collected)["missing"][0]["mode"])
            stray = directory / "00003.json"
            stray.write_text("{}", encoding="utf-8")
            with self.assertRaises(ValueError):
                MODULE.collect(plan, directory)
            stray.unlink()
            (directory / "00001.resources.json").write_text("{}", encoding="utf-8")
            with self.assertRaises(ValueError):
                MODULE.collect(plan, directory)

    def test_plan_and_snapshot_json_reject_duplicate_keys(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "duplicate.json"
            path.write_text('{"mode":"A","mode":"D"}', encoding="utf-8")
            with self.assertRaises(ValueError):
                MODULE.read_json(path)
        plan = MODULE.make_plan([{"case": "fixture", "revision": "rev1", "environment": "phone",
                                  "repeats": 1, "modes": ["A", "B"]}])
        plan["slots"][0]["slot"] = "../01"
        with self.assertRaises(ValueError):
            MODULE.read_plan(plan)

    def test_duplicate_and_invalid_values_fail_closed(self):
        for rows in ([row("A"), row("A")], [row("X")], [row("A", calls=True)],
                     [row("A", costUsd="NaN")], [row("A", tokens={"known": -1})]):
            with self.subTest(rows=rows), self.assertRaises(ValueError):
                MODULE.compare(rows)


    def test_blank_labels_rejected(self):
        for value in ("", " ", chr(9), chr(0x85), chr(0xD800)):
            with self.subTest(value=repr(value)), self.assertRaises(ValueError):
                MODULE.compare([dict(row("A"), case=value)])

    def test_zero_repeat_rejected(self):
        with self.assertRaises(ValueError):
            MODULE.compare([row("A", repeat=0)])

    def test_nonfinite_json_rejected(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "bad.json"
            for value in ("NaN", "Infinity", "-Infinity"):
                path.write_text(value, encoding="utf-8")
                with self.subTest(value=value), self.assertRaises(ValueError):
                    MODULE.read_json(path)

    def test_missing_repeat_rejected(self):
        plan = MODULE.make_plan([{"case": "fixture", "revision": "rev1", "environment": "phone",
                                  "repeats": 3, "modes": ["A", "B"]}])
        plan["slots"] = [s for s in plan["slots"] if s["repeat"] != 2]
        for i, slot in enumerate(plan["slots"], 1):
            slot["slot"] = f"{i:05d}"
        with self.assertRaises(ValueError):
            MODULE.read_plan(plan)

    def test_changed_mode_set_rejected(self):
        plan = MODULE.make_plan([{"case": "fixture", "revision": "rev1", "environment": "phone",
                                  "repeats": 2, "modes": ["A", "B"]}])
        plan["slots"][2]["mode"] = "C"
        with self.assertRaises(ValueError):
            MODULE.read_plan(plan)

    def test_wrong_rotation_rejected(self):
        plan = MODULE.make_plan([{"case": "fixture", "revision": "rev1", "environment": "phone",
                                  "repeats": 2, "modes": ["A", "B"]}])
        plan["slots"][2]["mode"], plan["slots"][3]["mode"] = "A", "B"
        with self.assertRaises(ValueError):
            MODULE.read_plan(plan)

    def test_multiple_cases_keep_canonical_order(self):
        specs = [{"case": name, "revision": "rev1", "environment": "phone",
                  "repeats": 2, "modes": ["B", "A"]} for name in ("first", "second")]
        plan = MODULE.make_plan(specs)
        self.assertEqual(plan["slots"], MODULE.read_plan(plan))
        plan["slots"][1], plan["slots"][4] = plan["slots"][4], plan["slots"][1]
        for i, slot in enumerate(plan["slots"], 1):
            slot["slot"] = f"{i:05d}"
        with self.assertRaises(ValueError):
            MODULE.read_plan(plan)

    def test_snapshot_directory_and_null_resource_rejected(self):
        plan = MODULE.make_plan([{"case": "fixture", "revision": "rev1", "environment": "phone",
                                  "repeats": 1, "modes": ["A"]}])
        with tempfile.TemporaryDirectory() as tmp:
            directory = Path(tmp)
            usage = directory / "00001.json"
            usage.mkdir()
            with self.assertRaises(ValueError):
                MODULE.collect(plan, directory)
            usage.rmdir()
            usage.write_text(json.dumps(row("A")["usage"]), encoding="utf-8")
            (directory / "00001.resources.json").write_text("null", encoding="utf-8")
            with self.assertRaises(ValueError):
                MODULE.collect(plan, directory)

    @unittest.skipUnless(sys.platform == "linux", "проверка ссылок на Linux")
    def test_snapshot_symlink_rejected_even_when_dangling(self):
        plan = MODULE.make_plan([{"case": "fixture", "revision": "rev1", "environment": "phone",
                                  "repeats": 1, "modes": ["A"]}])
        with tempfile.TemporaryDirectory() as tmp:
            directory = Path(tmp)
            target = directory / "target"
            (directory / "00001.json").symlink_to(target)
            with self.assertRaises(ValueError):
                MODULE.collect(plan, directory)
            target.write_text(json.dumps(row("A")["usage"]), encoding="utf-8")
            with self.assertRaises(ValueError):
                MODULE.collect(plan, directory)

    def test_empty_plan_report_and_strict_coverage_exit(self):
        plan = MODULE.make_plan([{"case": "fixture", "revision": "rev1", "environment": "phone",
                                  "repeats": 1, "modes": ["A"]}])
        script = Path(__file__).resolve().parents[1] / "tools/compare-experiments.py"
        with tempfile.TemporaryDirectory() as tmp:
            source = Path(tmp) / "runs.json"
            plan_path = Path(tmp) / "plan.json"
            source.write_text("[]", encoding="utf-8")
            plan_path.write_text(json.dumps(plan), encoding="utf-8")
            command = [sys.executable, str(script), str(source), "--plan", str(plan_path)]
            result = subprocess.run(command, capture_output=True, check=False)
            self.assertEqual(0, result.returncode, result.stderr)
            report = json.loads(result.stdout)
            self.assertEqual(0, report["quality"]["A"]["runs"])
            self.assertIsNone(report["comparisons"]["B"]["observedCost"]["difference"])
            self.assertFalse(report["coverage"]["complete"])
            strict = subprocess.run(command + ["--require-complete"], capture_output=True, check=False)
            self.assertEqual(2, strict.returncode, strict.stderr)
            self.assertEqual(report, json.loads(strict.stdout))
            source.write_text(json.dumps([row("A", verdict="FAIL")]), encoding="utf-8")
            strict = subprocess.run(command + ["--require-complete"], capture_output=True, check=False)
            self.assertEqual(0, strict.returncode, strict.stderr)
            self.assertEqual(1, json.loads(strict.stdout)["quality"]["A"]["FAIL"])
            invalid = subprocess.run([sys.executable, str(script), str(source), "--require-complete"],
                                     capture_output=True, check=False)
            self.assertEqual(2, invalid.returncode)


if __name__ == "__main__":
    unittest.main()
