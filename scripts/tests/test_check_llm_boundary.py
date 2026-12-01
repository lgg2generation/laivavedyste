"""Tests for scripts/check_llm_boundary.py (stdlib unittest, NFR-01, SEC-03).

Provider strings and model ids are built at runtime so this file never holds them.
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

import check_llm_boundary as boundary

HOST = "api.anthropic" + ".com"
SDK_IMPORT = "import " + "anthropic"
KEY_READ = 'os.environ["' + "ANTHROPIC" + '_API_KEY"]'
LOCAL = "oll" + "ama"
MODEL_ID = "claude-" + "haiku-4-5"
PIPELINE_X = "backend/src/learn_backend/pipeline/x.py"
LLM_CLAUDE = "backend/src/learn_backend/llm/claude.py"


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
            code = boundary.main([str(self.root)])
        return code, out.getvalue()

    def close(self):
        self._tmp.cleanup()


class BoundaryTest(unittest.TestCase):
    def check(self, files):
        tree = Tree(files)
        self.addCleanup(tree.close)
        return tree.run()

    def test_provider_details_outside_llm_fail(self):
        for text in (f'URL = "https://{HOST}/v1/messages"\n', SDK_IMPORT + "\n", KEY_READ + "\n",
                     f'PROVIDER = "{LOCAL}"\n'):
            with self.subTest(text=text):
                code, out = self.check({PIPELINE_X: "import os\n\n" + text})
                self.assertEqual(code, 1, out)
                self.assertIn(f"{PIPELINE_X}:3:", out)

    def test_model_id_fails_even_inside_llm(self):
        code, out = self.check({LLM_CLAUDE: f'MODEL = "{MODEL_ID}"\n'})
        self.assertEqual(code, 1, out)
        self.assertIn(f"{LLM_CLAUDE}:1:", out)

    def test_provider_details_inside_llm_pass(self):
        code, out = self.check(
            {
                LLM_CLAUDE: f'URL = "https://{HOST}/v1/messages"\nH = "x-api-key"\n',
                "backend/src/learn_backend/llm/settings.py": KEY_READ + "\n",
                PIPELINE_X: "from learn_backend.llm import Provider\n",
            }
        )
        self.assertEqual(code, 0, out)

    def test_files_outside_backend_src_are_ignored(self):
        code, out = self.check({"backend/tests/test_x.py": f'MODEL = "{MODEL_ID}"\n{KEY_READ}\n'})
        self.assertEqual(code, 0, out)

    def test_untracked_files_are_ignored(self):
        tree = Tree({PIPELINE_X: "x = 1\n"})
        self.addCleanup(tree.close)
        (tree.root / "backend/src/learn_backend/pipeline/y.py").write_text(SDK_IMPORT + "\n")
        self.assertEqual(tree.run()[0], 0)

    def test_the_api_never_fetches(self):
        cases = {
            "backend/src/learn_backend/api/ingest.py": "from learn_backend.pipeline.fetch import fetch\n",
            "backend/src/learn_backend/main.py": "import learn_backend.pipeline.fetch\n",
            "backend/src/learn_backend/api/inbox.py": "from learn_backend.pipeline import fetch\n",
            "backend/src/learn_backend/api/other.py": "from ..pipeline.fetch import fetch\n",
            "backend/src/learn_backend/api/star.py": "from learn_backend.pipeline import *\n",
        }
        for path, text in cases.items():
            with self.subTest(path=path):
                code, out = self.check({path: "x = 1\n" + text})
                self.assertEqual(code, 1, out)
                self.assertIn(f"{path}:2:", out)
                self.assertIn("pipeline.fetch", out)

    def test_the_api_never_runs_the_pipeline_or_loads_the_worker(self):
        cases = {
            "backend/src/learn_backend/api/a.py": (
                "from learn_backend.pipeline.process import run_once\n",
                "pipeline.process",
            ),
            "backend/src/learn_backend/api/b.py": (
                "from learn_backend.pipeline import process\n",
                "pipeline.process",
            ),
            "backend/src/learn_backend/main.py": ("import learn_backend.worker\n", "worker"),
            "backend/src/learn_backend/api/c.py": (
                "from learn_backend import worker\n",
                "worker",
            ),
            "backend/src/learn_backend/api/d.py": (
                "from learn_backend.worker.settings import load_worker_settings\n",
                "worker",
            ),
        }
        for path, (text, module) in cases.items():
            with self.subTest(path=path):
                code, out = self.check({path: "x = 1\n" + text})
                self.assertEqual(code, 1, out)
                self.assertIn(f"{path}:2:", out)
                self.assertIn(module, out)

    def test_the_api_never_loads_model_calling_code(self):
        grades = "backend/src/learn_backend/api/grades.py"
        cases = [
            (grades, "from learn_backend.grading.run import grade_once\n", "grading.run"),
            (grades, "import learn_backend.grading.run\n", "grading.run"),
            (grades, "from learn_backend.grading import run\n", "grading.run"),
            ("backend/src/learn_backend/main.py", "import learn_backend.worker\n", "worker"),
        ]
        for path, text, module in cases:
            with self.subTest(text=text):
                code, out = self.check({path: "x = 1\n" + text})
                self.assertEqual(code, 1, out)
                self.assertIn(f"{path}:2:", out)
                self.assertIn(module, out)

    def test_modules_the_api_loads_are_held_to_the_same_rule(self):
        for path in (
            "backend/src/learn_backend/schemas.py",
            "backend/src/learn_backend/grading/prompts.py",
            "backend/src/learn_backend/grading/queue.py",
        ):
            with self.subTest(path=path):
                code, out = self.check({path: "x = 1\nfrom learn_backend.grading import run\n"})
                self.assertEqual(code, 1, out)
                self.assertIn(f"{path}:2:", out)
        code, out = self.check(
            {"backend/src/learn_backend/grading/other.py": "from learn_backend.grading import run\n"}
        )
        self.assertEqual(code, 0, out)

    def test_the_api_may_import_the_grading_prompts(self):
        code, out = self.check(
            {
                "backend/src/learn_backend/api/grades.py": (
                    "from learn_backend.grading.prompts import suggested_rating\n"
                    "from learn_backend.grading import prompts\n"
                )
            }
        )
        self.assertEqual(code, 0, out)

    def test_only_the_pipeline_may_import_the_fetcher(self):
        code, out = self.check(
            {
                "backend/src/learn_backend/pipeline/process.py": (
                    "from learn_backend.pipeline.fetch import fetch\n"
                ),
                "backend/src/learn_backend/api/ingest.py": (
                    "from learn_backend.pipeline.urls import canonical_url\n"
                ),
            }
        )
        self.assertEqual(code, 0, out)

    def test_missing_root_exits_2(self):
        out = io.StringIO()
        with redirect_stdout(out):
            code = boundary.main(["/nonexistent/learn-root"])
        self.assertEqual(code, 2)

    def test_repository_head_passes(self):
        out = io.StringIO()
        with redirect_stdout(out):
            code = boundary.main([str(REPO_ROOT)])
        self.assertEqual(code, 0, out.getvalue())


if __name__ == "__main__":
    unittest.main()
