"""Tests for scripts/junit_annotations.py (stdlib unittest)."""

import io
import sys
import tempfile
import unittest
from contextlib import redirect_stdout
from pathlib import Path

SCRIPTS = Path(__file__).resolve().parents[1]
FIXTURES = Path(__file__).resolve().parent / "fixtures"
sys.path.insert(0, str(SCRIPTS))

import junit_annotations as ja


class EscapingTest(unittest.TestCase):
    def test_data_escapes_percent_cr_lf(self):
        self.assertEqual(ja.escape_data("100%\r\nnext"), "100%25%0D%0Anext")

    def test_property_also_escapes_colon_and_comma(self):
        self.assertEqual(
            ja.escape_property("test_protected[GET:/topics, 1%]\n"),
            "test_protected[GET%3A/topics%2C 1%25]%0A",
        )


class AnnotationsTest(unittest.TestCase):
    def setUp(self):
        self.lines = ja.annotations(
            (FIXTURES / "junit_failures.xml").read_text(), prefix="backend/"
        )

    def test_one_line_per_failed_or_errored_case(self):
        self.assertEqual(len(self.lines), 3)
        for line in self.lines:
            self.assertTrue(line.startswith("::error file=backend/tests/"), line)
            self.assertNotIn("\n", line)

    def test_location_is_the_last_test_file_location_in_the_traceback(self):
        self.assertIn("file=backend/tests/api/test_nfr03_auth.py,line=14,", self.lines[0])
        # helpers.py:7 comes first; the last tests/ location wins.
        self.assertIn("file=backend/tests/api/test_nfr03_auth.py,line=25,", self.lines[1])

    def test_falls_back_to_case_attributes_with_one_based_line(self):
        self.assertIn("file=backend/tests/db/test_fr04_schema.py,line=41,", self.lines[2])

    def test_parametrised_name_survives_in_title(self):
        self.assertIn("title=test_protected[GET%3A/topics%2C 100%25]::", self.lines[1])

    def test_message_carries_the_assertion(self):
        self.assertIn("AssertionError: assert 200 == 401", self.lines[0])
        self.assertIn("OperationalError", self.lines[2])

    def test_clean_report_has_no_annotations(self):
        self.assertEqual(ja.annotations((FIXTURES / "junit_clean.xml").read_text(), prefix=""), [])


class MainTest(unittest.TestCase):
    def run_main(self, *argv):
        out = io.StringIO()
        with redirect_stdout(out):
            code = ja.main(list(argv))
        return code, out.getvalue()

    def test_exit_1_and_prints_annotations_on_failures(self):
        code, out = self.run_main(str(FIXTURES / "junit_failures.xml"), "--prefix", "backend/")
        self.assertEqual(code, 1)
        self.assertEqual(out.count("::error "), 3)

    def test_exit_0_on_clean_report(self):
        code, out = self.run_main(str(FIXTURES / "junit_clean.xml"))
        self.assertEqual(code, 0)
        self.assertEqual(out, "")

    def test_missing_report_is_an_error_annotation(self):
        code, out = self.run_main("/nonexistent/junit.xml")
        self.assertEqual(code, 2)
        self.assertTrue(out.startswith("::error"))

    def test_log_mode_turns_the_tail_of_a_log_into_one_annotation(self):
        with tempfile.TemporaryDirectory() as tmp:
            log = Path(tmp) / "step.log"
            log.write_text("".join(f"line {i}\n" for i in range(100)) + "boom: 50% done\n")
            code, out = self.run_main("--log", str(log), "--title", "Alembic: up/down")
        self.assertEqual(code, 1)
        self.assertEqual(out.count("\n"), 1)
        self.assertTrue(out.startswith("::error title=Alembic%3A up/down::"))
        self.assertIn("boom: 50%25 done", out)
        self.assertNotIn("line 10%0A", out)


if __name__ == "__main__":
    unittest.main()
