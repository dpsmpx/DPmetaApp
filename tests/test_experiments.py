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

    def test_duplicate_and_invalid_values_fail_closed(self):
        for rows in ([row("A"), row("A")], [row("X")], [row("A", calls=True)],
                     [row("A", costUsd="NaN")], [row("A", tokens={"known": -1})]):
            with self.subTest(rows=rows), self.assertRaises(ValueError):
                MODULE.compare(rows)


if __name__ == "__main__":
    unittest.main()
