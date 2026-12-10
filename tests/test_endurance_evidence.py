"""Короткие и незавершённые отчёты не закрывают требование выносливости."""
import importlib.util
from pathlib import Path
import tempfile
import unittest

SPEC = importlib.util.spec_from_file_location("final_stability", Path(__file__).resolve().parents[1] / "dpai/tools/audit/final_stability.py")
AUDIT = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(AUDIT)


def report(minutes=1440, status="PASS", last=None, done=20, violations=0, orphans=0):
    last = minutes if last is None else last
    period = min(60, max(1, minutes // 24))
    moments = [*range(0, last, period), last]
    lines = [f"# Выносливость — {minutes} мин (ТЗ, §116, §117)",
             f"Статус: {status}", "Тактов: 100000; обрывов: 2; восстановлений: 2"]
    for i, minute in enumerate(moments):
        lines.append(f"| {minute} | 10 | {i+1} | {i+1} | {done*i} | 20 | 0 | 0 | {i+1} | 1 | {int(i > 0)} | {violations} | {orphans} |")
    return "\n".join(lines) + "\n"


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


    def test_duplicate_and_invalid_status_lines(self):
        for suffix in ("Статус: UNKNOWN\n", "Статус: PASS\n"):
            self.assertEqual("GAP", AUDIT.endurance_status(report() + suffix))
        self.assertEqual("FAIL", AUDIT.endurance_status(report() + "Статус: FAIL\n"))

    def test_duplicate_duration_rejected(self):
        self.assertEqual("GAP", AUDIT.endurance_status(report() + report().splitlines()[0] + "\n"))

    def test_chaos_evidence_required(self):
        for replacement, expected in (("", "GAP"), ("Тактов: 100000; обрывов: 0; восстановлений: 0", "FAIL"),
                                      ("Тактов: 100000; обрывов: 2; восстановлений: 1", "FAIL")):
            with self.subTest(replacement=replacement):
                self.assertEqual(expected, AUDIT.endurance_status(
                    report().replace("Тактов: 100000; обрывов: 2; восстановлений: 2", replacement)))

    def test_restarts_required(self):
        lines = report().splitlines()
        for i in range(3, len(lines)):
            fields = lines[i].split("|")
            fields[11] = " 0 "
            lines[i] = "|".join(fields)
        self.assertEqual("FAIL", AUDIT.endurance_status("\n".join(lines)))

    def test_sparse_long_run_is_not_accepted(self):
        lines = report().splitlines()
        self.assertEqual("GAP", AUDIT.endurance_status("\n".join(lines[:4] + lines[-1:])))

    def test_malformed_row_cannot_be_ignored(self):
        self.assertEqual("GAP", AUDIT.endurance_status(report().replace("| 60 |", "| bad |", 1)))

    def test_cumulative_counters_do_not_go_backwards(self):
        for index in (4, 9, 11):
            lines = report().splitlines()
            fields = lines[6].split("|")
            fields[index] = " 0 "
            lines[6] = "|".join(fields)
            with self.subTest(index=index):
                self.assertEqual("FAIL", AUDIT.endurance_status("\n".join(lines)))

    def test_junit_attribute_order_and_escaped_output(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "report.xml"
            path.write_text('<testsuite><testcase classname="sample.Check" time="0" name="works()">'
                            '<system-out>&lt;failure&gt;</system-out></testcase>'
                            '<testcase name="fails()" classname="sample.Check"><error/></testcase>'
                            '</testsuite>', encoding="utf-8")
            results = {}
            AUDIT.read_junit(path, results)
            self.assertEqual({"Check.works": "PASS", "Check.fails": "FAIL"}, results)

    def test_duplicate_junit_results_keep_worst_status(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "report.xml"
            for status, expected in (("<skipped/>", "SKIPPED"), ("<failure/>", "FAIL")):
                path.write_text(f'<testsuites><testsuite><testcase name="same" classname="x.Check">{status}</testcase>'
                                '<testcase name="same" classname="x.Check"/></testsuite></testsuites>', encoding="utf-8")
                results = {}
                AUDIT.read_junit(path, results)
                self.assertEqual(expected, results["Check.same"])

    def test_mixed_skipped_evidence_is_not_pass(self):
        self.assertEqual("SKIPPED", AUDIT.evidence_status(["Check"], {"Check.a": "PASS", "Check.b": "SKIPPED"}))
        self.assertEqual("FAIL", AUDIT.evidence_status(["Check"], {"Check.a": "FAIL", "Check.b": "SKIPPED"}))
        self.assertEqual("PASS", AUDIT.evidence_status(["Check"], {"Check.a": "PASS"}))


if __name__ == "__main__":
    unittest.main()
