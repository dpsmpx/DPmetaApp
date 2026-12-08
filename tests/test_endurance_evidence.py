"""Короткие и незавершённые отчёты не закрывают требование выносливости."""
import importlib.util
from pathlib import Path
import unittest

SPEC = importlib.util.spec_from_file_location("final_stability", Path(__file__).resolve().parents[1] / "dpai/tools/audit/final_stability.py")
AUDIT = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(AUDIT)


def report(minutes=1440, status="PASS", last=None, done=20, violations=0, orphans=0):
    last = minutes if last is None else last
    return (f"# Выносливость — {minutes} мин (ТЗ, §116, §117)\n"
            f"Статус: {status}\n"
            "| 0 | 10 | 1 | 1 | 0 | 20 | 0 | 0 | 1 | 1 | 0 | 0 | 0 |\n"
            f"| {last} | 12 | 2 | 4 | {done} | 20 | 0 | 0 | 2 | 1 | 1 | {violations} | {orphans} |\n")


class EnduranceEvidenceTest(unittest.TestCase):
    def test_only_completed_full_duration_counts(self):
        self.assertEqual("PASS", AUDIT.endurance_status(report()))
        self.assertEqual("PASS", AUDIT.endurance_status(report(minutes=2880)))
        self.assertEqual("GAP", AUDIT.endurance_status(report(minutes=1)))
        self.assertEqual("GAP", AUDIT.endurance_status(report(last=1439)))
        self.assertEqual("GAP", AUDIT.endurance_status(report(status="RUNNING")))
        self.assertEqual("GAP", AUDIT.endurance_status(report().replace("Статус: PASS\n", "")))

    def test_failed_or_contradictory_evidence_is_not_pass(self):
        self.assertEqual("FAIL", AUDIT.endurance_status(report(status="FAIL")))
        self.assertEqual("FAIL", AUDIT.endurance_status(report(violations=1)))
        self.assertEqual("FAIL", AUDIT.endurance_status(report(orphans=1)))
        self.assertEqual("FAIL", AUDIT.endurance_status(report(done=0)))
        self.assertEqual("GAP", AUDIT.endurance_status(report() + "Статус: RUNNING\n"))
        self.assertEqual("GAP", AUDIT.endurance_status(report().replace("| 1440 |", "| 1440 | повреждено |")))


if __name__ == "__main__":
    unittest.main()
