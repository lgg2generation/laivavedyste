"""Tests for scripts/check_no_provider_keys.py (stdlib unittest, NFR-02, SEC-02).

Key-shaped strings are built at runtime so this file never holds one literally.
"""

import io
import subprocess
import sys
import tempfile
import unittest
from contextlib import redirect_stdout
from pathlib import Path

SCRIPTS = Path(__file__).resolve().parents[1]
REPO_ROOT = SCRIPTS.parent
sys.path.insert(0, str(SCRIPTS))

import check_no_provider_keys as scan

ANT_KEY = "sk-" + "ant-" + "api03-" + "Ab1_" * 8
PROJ_KEY = "sk-" + "proj-" + "x" * 30
GENERIC_KEY = "sk-" + "Z9" * 24
HOST = "https://" + "api.anthropic" + ".com/v1/messages"
KEY_NAME = "ANTHROPIC" + "_API_KEY"


class Tree:
    """A temporary git repository with the given files tracked."""

    def __init__(self, files):
        self._tmp = tempfile.TemporaryDirectory()
        self.root = Path(self._tmp.name)
        for rel, text in files.items():
            path = self.root / rel
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text(text)
        git = ["git", "-C", str(self.root)]
        subprocess.run([*git, "init", "-q"], check=True)
        subprocess.run([*git, "add", "-A"], check=True)

    def run(self):
        out = io.StringIO()
        with redirect_stdout(out):
            code = scan.main([str(self.root)])
        return code, out.getvalue()

    def close(self):
        self._tmp.cleanup()


class ScanTest(unittest.TestCase):
    def check(self, files):
        tree = Tree(files)
        self.addCleanup(tree.close)
        return tree.run()

    def test_provider_host_in_the_app_fails_the_check(self):
        for text in (f'val url = "{HOST}"\n', f'val k = System.getenv("{KEY_NAME}")\n'):
            with self.subTest(text=text):
                code, out = self.check({"learnApp/src/Api.kt": "package x\n\n" + text})
                self.assertEqual(code, 1)
                self.assertIn("learnApp/src/Api.kt:3", out)

    def test_provider_key_name_variants_in_the_app_fail_the_check(self):
        names = (
            "CLAUDE" + "_API_KEY",
            "OPENAI" + "_KEY",
            "MY_ANTHROPIC" + "_API_KEY",
            "X-Api-" + "Key",
        )
        for name in names:
            with self.subTest(name=name):
                code, out = self.check({"learnApp/src/Cfg.kt": f'val h = "{name}"\n'})
                self.assertEqual(code, 1)
                self.assertIn("learnApp/src/Cfg.kt:1", out)

    def test_provider_host_outside_the_app_is_allowed(self):
        code, _ = self.check({"backend/src/llm.py": f'URL = "{HOST}"\nNAME = "{KEY_NAME}"\n'})
        self.assertEqual(code, 0)

    def test_key_shaped_string_anywhere_fails_the_check(self):
        for key in (ANT_KEY, PROJ_KEY, GENERIC_KEY):
            with self.subTest(key=key[:7]):
                code, out = self.check({"docs/notes.md": f"one\ntwo\ntoken={key}\n"})
                self.assertEqual(code, 1)
                self.assertIn("docs/notes.md:3", out)
                self.assertNotIn(key, out)
                self.assertNotIn(key[8:20], out)

    def test_fixtures_folder_is_exempt_from_key_shapes(self):
        code, _ = self.check({"scripts/tests/fixtures/key.txt": ANT_KEY + "\n"})
        self.assertEqual(code, 0)

    def test_untracked_files_are_not_scanned(self):
        tree = Tree({"README.md": "clean\n"})
        self.addCleanup(tree.close)
        (tree.root / "local.txt").write_text(ANT_KEY)
        self.assertEqual(tree.run()[0], 0)

    def test_short_or_embedded_sk_strings_pass(self):
        files = {
            "a.md": "task-" + "x" * 50 + "\nsk-ant-short\nmask-" + "y" * 45 + "\n",
            "learnApp/README.md": "talks to our backend only\n",
        }
        self.assertEqual(self.check(files)[0], 0)

    def test_clean_tree_without_learn_app_passes(self):
        self.assertEqual(self.check({"README.md": "hello\n"})[0], 0)

    def test_binary_files_are_skipped(self):
        tree = Tree({"README.md": "x\n"})
        self.addCleanup(tree.close)
        (tree.root / "img.png").write_bytes(b"\x89PNG\x00" + ANT_KEY.encode())
        subprocess.run(["git", "-C", str(tree.root), "add", "img.png"], check=True)
        self.assertEqual(tree.run()[0], 0)

    def test_clean_tree_passes_on_this_repository(self):
        out = io.StringIO()
        with redirect_stdout(out):
            code = scan.main([str(REPO_ROOT)])
        self.assertEqual(code, 0, out.getvalue())


if __name__ == "__main__":
    unittest.main()
