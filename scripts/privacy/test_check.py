import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import unittest

from check import findings
from data_rules import content_findings, private_file


SCRIPT = Path(__file__).with_name("check.py")
EMAIL = "synthetic-probe@" + "mail-sample.org"
WINDOWS_PATH = "Q:" + r"\Users\synthetic-probe\note.txt"


class PrivacyRulesTest(unittest.TestCase):
    def test_detects_private_values(self):
        cases = {
            EMAIL: "email address",
            WINDOWS_PATH: "absolute local path",
            WINDOWS_PATH.replace(":", r"\:"): "absolute local path",
            "/home" + "/synthetic-probe/note.txt": "absolute local path",
            "file://" + "/Users" + "/synthetic-probe/Views": "absolute local path",
            "Synthetic Name": "configured private value",
        }
        for value, label in cases.items():
            with self.subTest(label=label):
                self.assertIn(label, list(findings(value, ("synthetic name",))))

    def test_permits_sample_emails_and_repository_paths(self):
        value = "probe@example.com admin@demo.test docs/spec/ci.md https://example.com/home/test"
        self.assertEqual(list(findings(value, ())), [])
        self.assertEqual(
            list(findings(r"Q:\example.invalid\sample.txt /Users/fixture/Views", ())), [],
        )

    def test_phone_and_identity_numbers_are_outside_this_policy(self):
        data = "phone_number: +44 07700 900000\npassport_number: SYNTHETIC-123456"
        self.assertEqual(list(content_findings("facts.yml", data)), [])
        self.assertEqual(list(findings("13900001234 990000200001010012", ())), [])

    def test_environment_files_references_and_literal_values(self):
        self.assertEqual(private_file("config/.env.production"), "environment file")
        self.assertIsNone(private_file("config/.env.example"))
        self.assertEqual(private_file("android/local.properties"), "local configuration or credential file")
        fixture = "synthetic-" + "environment-probe"
        env = "ENDPOINT=" + fixture
        self.assertIn((1, "literal environment value"), list(content_findings(".env.example", env)))
        self.assertEqual(list(content_findings(".env.example", "ENDPOINT=\nTOKEN=${TOKEN}")), [])
        self.assertIn((1, "literal environment value"), list(content_findings("setup.sh", "export " + env)))
        workflow = ".github/workflows/ci.yml"
        self.assertIn((2, "literal workflow environment value"), list(
            content_findings(workflow, "env:\n  ENDPOINT: " + fixture),
        ))
        self.assertEqual(list(content_findings(workflow, "env:\n  ENDPOINT: ${{ secrets.ENDPOINT }}")), [])
        self.assertIn((1, "literal environment value"), list(
            content_findings(workflow, "run: export " + env),
        ))
        self.assertIn((1, "literal workflow environment value"), list(
            content_findings(workflow, f'run: echo "{env}" >> "$GITHUB_ENV"'),
        ))
        self.assertIn((1, "credential value"), list(
            content_findings("config.json", '{"api_key": "${API_KEY}", "password": "' + fixture + '"}'),
        ))


class CommitPrivacyTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.repo = Path(temp.name)
        self.env = {key: value for key, value in os.environ.items() if not key.startswith("GIT_")}
        self.env.pop("VPLAY_PRIVATE_VALUES", None)
        self.env.update(GIT_CONFIG_GLOBAL=os.devnull, GIT_CONFIG_NOSYSTEM="1")
        self.git("init", "-q")
        self.git("config", "user.name", "Privacy Test")
        self.git("config", "user.email", "privacy@example.com")
        self.script = self.repo / "scripts" / "privacy" / "check.py"
        self.script.parent.mkdir(parents=True)
        shutil.copyfile(SCRIPT, self.script)
        shutil.copyfile(SCRIPT.with_name("data_rules.py"), self.script.with_name("data_rules.py"))

    def git(self, *args, check=True):
        return self.run_command("git", *args, check=check)

    def run_command(self, *args, check=True):
        return subprocess.run(
            args, cwd=self.repo, env=self.env, capture_output=True, text=True, check=check,
        )

    def scan(self, *args, check=True):
        return self.run_command(sys.executable, str(self.script), *args, check=check)

    def test_hook_blocks_staged_content_and_directory_on_initial_commit(self):
        self.scan("--install-hook")
        note = self.repo / "note.txt"
        note.write_text(WINDOWS_PATH, encoding="utf-16")
        self.git("add", "note.txt")
        note.write_text("Safe working tree copy", encoding="utf-8")
        directory = self.repo / EMAIL
        directory.mkdir()
        (directory / "note.txt").write_text("Safe contents", encoding="utf-8")
        self.git("add", "--", EMAIL)

        result = self.git("commit", "-qm", "Test privacy hook", check=False)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("absolute local path", result.stderr)
        self.assertIn("email address in its path", result.stderr)
        self.assertNotIn(WINDOWS_PATH, result.stderr)
        self.assertNotIn(EMAIL, result.stderr)
        self.assertNotEqual(self.git("rev-parse", "--verify", "HEAD", check=False).returncode, 0)
        self.git("rm", "-r", "--cached", "--", EMAIL)
        self.git("add", "note.txt")
        self.git("commit", "-qm", "Safe submission")

    def test_ci_finds_private_content_removed_in_a_later_commit(self):
        self.git("commit", "--allow-empty", "-qm", "Base")
        base = self.git("rev-parse", "HEAD").stdout.strip()
        note = self.repo / "note.txt"
        note.write_text(EMAIL, encoding="utf-8")
        environment = self.repo / ".env.local"
        environment.write_text("ENDPOINT=" + "synthetic-" + "range-probe", encoding="utf-8")
        self.git("add", "note.txt", ".env.local")
        self.git("commit", "-qm", "Intermediate change")
        self.git("rm", "note.txt", ".env.local")
        self.git("commit", "-qm", "Remove intermediate change")
        result = self.scan("--commits", base, "HEAD", check=False)
        self.assertEqual(result.returncode, 1)
        self.assertIn("email address", result.stderr)
        self.assertIn("environment file", result.stderr)
        self.assertNotIn(EMAIL, result.stderr)

    def test_hook_blocks_environment_file_and_value_copied_out_of_it(self):
        self.scan("--install-hook")
        value = "synthetic-" + "environment-probe"
        (self.repo / ".env.local").write_text("ENDPOINT=" + value, encoding="utf-8")
        note = self.repo / "notes.md"
        note.write_text("Setup value " + value, encoding="utf-8")
        self.git("add", ".env.local", "notes.md")

        result = self.git("commit", "-qm", "Test environmental privacy", check=False)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("environment file", result.stderr)
        self.assertIn("local environment or configuration value", result.stderr)
        self.assertNotIn(value, result.stderr)
        self.git("rm", "--cached", "--", ".env.local")
        note.write_text("Configured during setup", encoding="utf-8")
        self.git("add", "notes.md")
        self.git("commit", "-qm", "Safe environment reference")


if __name__ == "__main__":
    unittest.main()
