"""Повторы подготовки образа не превращают отказ проверки в успешный тест."""
import contextlib
import importlib.util
import io
import json
from pathlib import Path
import sys
import tempfile
import unittest


SCRIPT = Path(__file__).resolve().parents[1] / "tools/prepare-screenshots.py"
SPEC = importlib.util.spec_from_file_location("prepare_screenshots", SCRIPT)
PREPARATION = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(PREPARATION)


class PreparationTest(unittest.TestCase):
    def run_preparation(self, results, offline_first=False):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        root = Path(temporary.name)
        (root / "results.json").write_text(json.dumps(results), encoding="utf-8")
        gradlew = root / "gradlew"
        gradlew.write_text(f"#!{sys.executable}\n" + '''
import json
from pathlib import Path
import sys
expected = ["--console=plain", ":shell:prepareRobolectricImage", ":shell:prepareScreenshotDependencies", "-Pdpmeta.screenshots"]
assert sys.argv[1:] in (expected, expected + ["--offline"])
with Path("modes").open("a") as modes:
    modes.write(("offline" if "--offline" in sys.argv else "online") + "\\n")
count = Path("calls")
attempt = int(count.read_text()) if count.exists() else 0
count.write_text(str(attempt + 1))
code, output = json.loads(Path("results.json").read_text())[attempt]
print(output)
sys.exit(code)
''', encoding="utf-8")
        gradlew.chmod(0o700)
        delays = []
        with contextlib.redirect_stdout(io.StringIO()):
            code = PREPARATION.prepare(root, root / "logs", sleep=delays.append, offline_first=offline_first)
        self.modes = (root / "modes").read_text().splitlines()
        logs = [p.read_text(encoding="utf-8") for p in sorted((root / "logs").glob("*.log"))]
        return code, int((root / "calls").read_text()), delays, logs

    def test_success_needs_one_preparation(self):
        self.assertEqual(self.run_preparation([(0, "UP-TO-DATE")]),
                         (0, 1, [], ["UP-TO-DATE\n"]))

    def test_offline_cache_hit_never_uses_network(self):
        self.assertEqual(self.run_preparation([(0, "verified")], offline_first=True)[:3], (0, 1, []))
        self.assertEqual(self.modes, ["offline"])

    def test_offline_miss_then_transient_http_then_success(self):
        missing = "No cached version of org.robolectric:robolectric:4.17 available for offline mode."
        failure = "Received status code 429 from server: Too Many Requests"
        code, calls, delays, logs = self.run_preparation(
            [(1, missing), (1, failure), (0, "verified"), (0, "offline verified")], offline_first=True)
        self.assertEqual((code, calls, delays), (0, 4, [15]))
        self.assertEqual(self.modes, ["offline", "online", "online", "offline"])
        self.assertEqual(logs, [missing + "\n", failure + "\n", "verified\n", "offline verified\n"])

    def test_online_success_without_reproducible_offline_preparation_fails(self):
        missing = "No cached version available for offline mode"
        code, calls, delays, logs = self.run_preparation(
            [(1, missing), (0, "verified"), (2, missing)], offline_first=True)
        self.assertEqual((code, calls, delays), (2, 3, []))
        self.assertEqual(self.modes, ["offline", "online", "offline"])
        self.assertEqual(logs[-1], missing + "\n")

    def test_offline_checksum_failure_never_goes_online(self):
        output = "No cached version available for offline mode\nDependency verification failed"
        self.assertEqual(self.run_preparation([(2, output)], offline_first=True)[:3], (2, 1, []))
        self.assertEqual(self.modes, ["offline"])

    def test_offline_unrelated_failure_never_goes_online(self):
        self.assertEqual(self.run_preparation([(2, "Script compilation error")], offline_first=True)[:3], (2, 1, []))
        self.assertEqual(self.modes, ["offline"])

    def test_offline_missing_configuration_is_not_a_cache_miss(self):
        output = "Configuration with name 'debugUnitTestCompileClasspath' not found."
        self.assertEqual(self.run_preparation([(1, output)], offline_first=True)[:3], (1, 1, []))
        self.assertEqual(self.modes, ["offline"])

    def test_mixed_cache_miss_and_configuration_failure_stops(self):
        output = ("No cached version available for offline mode\n"
                  "Configuration with name 'debugUnitTestCompileClasspath' not found.")
        self.assertEqual(self.run_preparation([(1, output)], offline_first=True)[:3], (1, 1, []))
        self.assertEqual(self.modes, ["offline"])

    def test_transient_http_does_not_mask_tls_or_disk_failure(self):
        for permanent in ("PKIX path building failed", "SSLHandshakeException", "No space left on device"):
            with self.subTest(permanent=permanent):
                output = "Received status code 429 from server: Too Many Requests\n" + permanent
                self.assertEqual(self.run_preparation([(1, output)])[:3], (1, 1, []))

    def test_rate_limit_then_success_preserves_both_logs(self):
        failure = "Received status code 429 from server: Too Many Requests"
        self.assertEqual(self.run_preparation([(1, failure), (0, "verified")]),
                         (0, 2, [15], [failure + "\n", "verified\n"]))

    def test_gateway_failure_stops_after_three_attempts(self):
        for status in (429, 502, 503, 504):
            with self.subTest(status=status):
                failure = f"Received status code {status} from server: temporarily unavailable"
                code, count, delays, logs = self.run_preparation([(1, failure)] * 3)
                self.assertEqual((code, count, delays), (1, 3, [15, 30]))
                self.assertEqual(logs, [failure + "\n"] * 3)

    def test_permanent_failure_is_not_retried(self):
        for output in ("Dependency verification failed for configuration ':shell:robolectricAndroid'",
                       "checksum mismatch", "Script compilation error", "e: unresolved reference",
                       "Received status code 404 from server: Not Found", "PKIX path building failed",
                       "No space left on device", "BUILD FAILED"):
            with self.subTest(output=output):
                self.assertEqual(self.run_preparation([(2, output)])[:3], (2, 1, []))

    def test_verification_failure_wins_over_transient_http(self):
        output = "Received status code 429 from server: Too Many Requests\nDependency verification failed"
        self.assertEqual(self.run_preparation([(1, output)])[:3], (1, 1, []))

    def test_mixed_http_failures_are_not_retried(self):
        output = "Received status code 503 from server: Unavailable\nReceived status code 401 from server: Unauthorized"
        self.assertEqual(self.run_preparation([(1, output)])[:3], (1, 1, []))


if __name__ == "__main__":
    unittest.main()
