"""Настоящий shell-шаг CI сохраняет только проверенный образ и требует все результаты UI."""
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import textwrap
import unittest


ROOT = Path(__file__).resolve().parents[1]


def interface_script():
    lines = (ROOT / ".github/workflows/apk.yml").read_text(encoding="utf-8").splitlines()
    start = lines.index("      - name: Verify interface themes and render screens")
    run = lines.index("        run: |", start)
    end = run + 1
    while end < len(lines) and (not lines[end].strip() or lines[end].startswith("          ")):
        end += 1
    return textwrap.dedent("\n".join(lines[run + 1:end]))


class InterfaceWorkflowTest(unittest.TestCase):
    def run_step(self, **options):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        root = Path(temp.name)
        (root / "tools").mkdir()
        (root / "tools/prepare-screenshots.py").write_text(
            "import os, sys\nassert '--offline-first' in sys.argv\n"
            "sys.exit(int(os.environ.get('PREPARE_EXIT', '0')))\n", encoding="utf-8")
        gradlew = root / "gradlew"
        gradlew.write_text(f"#!{sys.executable}\n" + '''
import os
from pathlib import Path
import sys
assert "--offline" in sys.argv, "UI tests must not resolve dependencies online"
assert "-Pdpmeta.screenshots" in sys.argv
cases = [sys.argv[index + 1].rsplit(".", 1)[-1] for index, value in enumerate(sys.argv) if value == "--tests"]
out = Path(os.environ["GITHUB_WORKSPACE"]) / "build/interface-screenshots"
reports = Path("shell/build/test-results/testDebugUnitTest")
reports.mkdir(parents=True, exist_ok=True)
exit_code = 0
with Path("calls").open("a") as trace:
    for case in cases:
        trace.write(case + "\\n")
        count = {"AppearanceTest": 8, "ScreenshotsTest": int(os.environ.get("SCREEN_COUNT", "11"))}.get(case, 0)
        for n in range(count):
            (out / f"{case}-{n}.png").write_bytes(b"synthetic image")
        if case != os.environ.get("MISSING_REPORT"):
            (reports / f"TEST-com.dpsmpx.dpmeta.shell.{case}.xml").write_text("<testsuite/>")
        exit_code = exit_code or int(os.environ.get(case + "_EXIT", "0"))
sys.exit(exit_code)
''', encoding="utf-8")
        gradlew.chmod(0o700)
        output = root / "outputs"
        output.touch()
        env = dict(os.environ, GITHUB_WORKSPACE=str(root), GITHUB_OUTPUT=str(output),
                   **{k: str(v) for k, v in options.items()})
        result = subprocess.run(["bash", "-c", interface_script()], cwd=root, env=env,
                                capture_output=True, text=True, timeout=15)
        return result, output.read_text(), (root / "calls").read_text() if (root / "calls").exists() else ""

    def test_all_results_allow_success_and_verified_cache(self):
        result, outputs, calls = self.run_step()
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        self.assertIn("image_ready=true\n", outputs)
        self.assertIn("dependencies_ready=true\n", outputs)
        self.assertEqual(calls.splitlines(), ["AppearanceTest", "NotificationPolicyTest", "ScreenshotsTest"])

    def test_dependency_cache_requires_strict_and_verified_preparation(self):
        workflow = (ROOT / ".github/workflows/apk.yml").read_text(encoding="utf-8")
        start = workflow.index("      - name: Save verified Gradle dependencies")
        end = workflow.index("\n      - name:", start + 1)
        save = workflow[start:end]
        self.assertGreater(start, workflow.index("      - name: Verify interface themes and render screens"))
        self.assertIn("steps.strict.outcome == 'success'", save)
        self.assertIn("steps.interface.outputs.dependencies_ready == 'true'", save)
        self.assertNotIn("configuration-cache", save)
        self.assertIn("cache-primary-key", save)
        self.assertLess(interface_script().index("prepare-screenshots.py"),
                        interface_script().index("dependencies_ready=true"))
        self.assertLess(interface_script().index("dependencies_ready=true"),
                        interface_script().index(":shell:testDebugUnitTest"))
        guard = workflow[workflow.index("      - name: Require green interface result"):]
        self.assertIn("steps.interface.outcome != 'success'", guard)

    def test_preparation_builds_test_inputs_without_running_tests(self):
        script = (ROOT / "shell/build.gradle.kts").read_text(encoding="utf-8")
        preparation = script.split('tasks.register("prepareScreenshotDependencies")', 1)[1]
        preparation = preparation.split("tasks.withType<Test>()", 1)[0]
        for task in ("compileDebugUnitTestKotlin", "compileDebugUnitTestJavaWithJavac",
                     "processDebugUnitTestJavaRes", "generateDebugUnitTestConfig"):
            self.assertIn('"' + task + '"', preparation)
        dependencies = preparation.split("dependsOn(", 1)[1].split(")", 1)[0]
        self.assertNotIn("testDebugUnitTest", dependencies)
        self.assertIn("uiTest.classpath", preparation)
        self.assertIn("uiTest.testClassesDirs", preparation)

    def test_ui_repository_is_fixed_and_regular_build_keeps_central(self):
        settings = (ROOT / "settings.gradle.kts").read_text(encoding="utf-8")
        start = settings.index('if (providers.gradleProperty("dpmeta.screenshots").isPresent)')
        end = settings.index("    versionCatalogs", start)
        repositories = settings[start:end]
        ui, regular = repositories.split("} else {", 1)
        self.assertIn("https://maven-central.storage-download.googleapis.com/maven2/", ui)
        self.assertNotIn("mavenCentral()", ui)
        self.assertIn("mavenCentral()", regular)
        self.assertIn('includeModule("org.robolectric", "android-all-instrumented")', regular)

    def test_preparation_failure_prevents_cache_signal_and_tests(self):
        result, outputs, calls = self.run_step(PREPARE_EXIT=2)
        self.assertNotEqual(result.returncode, 0)
        self.assertEqual(outputs, "")
        self.assertEqual(calls, "")

    def test_test_failure_does_not_revoke_verified_image_or_allow_ui_pass(self):
        for case in ("AppearanceTest", "NotificationPolicyTest", "ScreenshotsTest"):
            with self.subTest(case=case):
                result, outputs, calls = self.run_step(**{case + "_EXIT": 1})
                self.assertNotEqual(result.returncode, 0)
                self.assertIn("image_ready=true\n", outputs)
                self.assertIn("dependencies_ready=true\n", outputs)
                self.assertEqual(len(calls.splitlines()), 3)

    def test_missing_frame_fails_with_successful_test_processes(self):
        result, outputs, _ = self.run_step(SCREEN_COUNT=10)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("image_ready=true\n", outputs)

    def test_missing_report_fails_with_nineteen_frames(self):
        for case in ("AppearanceTest", "NotificationPolicyTest", "ScreenshotsTest"):
            with self.subTest(case=case):
                result, outputs, _ = self.run_step(MISSING_REPORT=case)
                self.assertNotEqual(result.returncode, 0)
                self.assertIn("image_ready=true\n", outputs)


if __name__ == "__main__":
    unittest.main()
