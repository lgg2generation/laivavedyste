"""NFR-04: no hard-coded UI text in learnApp, and Strings.all lists every string."""

import importlib.util
import pathlib

import pytest

_SCRIPT = pathlib.Path(__file__).resolve().parents[1] / "check_ui_literals.py"
_spec = importlib.util.spec_from_file_location("check_ui_literals", _SCRIPT)
assert _spec is not None and _spec.loader is not None
check_ui_literals = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(check_ui_literals)
find_literals = check_ui_literals.find_literals
strings_drift = check_ui_literals.strings_drift
main = check_ui_literals.main


def lines_of(source: str) -> list[int]:
    return [line for line, _ in find_literals(source)]


def test_nfr04_positional_literal() -> None:
    assert lines_of('Text("Hello")\n') == [1]


def test_nfr04_named_literal_across_lines() -> None:
    src = "Column {\n    Text(\n        text = \"x\",\n    )\n}\n"
    assert lines_of(src) == [2]


def test_nfr04_literal_in_any_argument_position() -> None:
    src = 'Text(modifier = Modifier.padding(4.dp), text = "x")\n'
    assert lines_of(src) == [1]


def test_nfr04_raw_string_literal() -> None:
    assert lines_of('Text("""raw""")\n') == [1]


def test_nfr04_content_description_literal() -> None:
    src = 'Icon(Icons.Default.Lock, contentDescription = "Lock")\n'
    assert lines_of(src) == [1]


def test_nfr04_strings_references_pass() -> None:
    src = (
        "Text(text = Strings.appTitle, style = MaterialTheme.typography.titleLarge)\n"
        "Text(greeting)\n"
        "Icon(Icons.Default.Lock, contentDescription = Strings.lock)\n"
        "Text(text = Strings.format(\"%d\"))\n"
        "BasicText(\"not the Text composable\")\n"
    )
    assert lines_of(src) == []


def test_nfr04_comments_are_ignored() -> None:
    src = (
        '// Text("in a line comment")\n'
        'Text(Strings.a) // Text("trailing comment")\n'
        '/* Text("in a block comment")\n   contentDescription = "x" */\n'
        'val url = "https://example.com" // not a comment start inside the string\n'
    )
    assert lines_of(src) == []


def test_nfr04_comment_markers_inside_strings_do_not_hide_code() -> None:
    src = 'val u = "http://x"; Text("after")\n'
    assert lines_of(src) == [1]


STRINGS_OK = """
object Strings {
    const val appTitle = "Learn to Unlock"
    const val greeting = "Hi"

    val all: List<String> = listOf(
        appTitle,
        greeting,
    )
}
"""


def test_nfr04_strings_all_in_sync() -> None:
    assert strings_drift(STRINGS_OK) == []


def test_nfr04_strings_missing_from_all() -> None:
    src = STRINGS_OK.replace('const val greeting = "Hi"', 'const val greeting = "Hi"\n    val extra = "More"')
    problems = strings_drift(src)
    assert len(problems) == 1
    assert "extra" in problems[0]


def test_nfr04_strings_unknown_name_in_all() -> None:
    src = STRINGS_OK.replace("greeting,\n    )", "greeting,\n        ghost,\n    )")
    problems = strings_drift(src)
    assert len(problems) == 1
    assert "ghost" in problems[0]


def test_nfr04_strings_without_all_fails() -> None:
    assert strings_drift('object Strings {\n    const val a = "A"\n}\n') != []


def test_nfr04_missing_folder_fails(tmp_path: pathlib.Path, capsys: pytest.CaptureFixture[str]) -> None:
    strings = tmp_path / "Strings.kt"
    strings.write_text(STRINGS_OK)
    assert main([str(tmp_path / "nope"), str(strings)]) == 1
    assert "::error" in capsys.readouterr().out


def test_nfr04_main_reports_file_and_line(tmp_path: pathlib.Path, capsys: pytest.CaptureFixture[str]) -> None:
    src = tmp_path / "src"
    (src / "ui").mkdir(parents=True)
    (src / "ui" / "Home.kt").write_text('fun a() {\n    Text("Hi")\n}\n')
    strings = src / "Strings.kt"
    strings.write_text(STRINGS_OK)
    assert main([str(src), str(strings)]) == 1
    out = capsys.readouterr().out
    assert f"file={src / 'ui' / 'Home.kt'},line=2" in out


def test_nfr04_main_passes_clean_tree(tmp_path: pathlib.Path) -> None:
    src = tmp_path / "src"
    src.mkdir()
    (src / "Home.kt").write_text("fun a() {\n    Text(Strings.appTitle)\n}\n")
    strings = src / "Strings.kt"
    strings.write_text(STRINGS_OK)
    assert main([str(src), str(strings)]) == 0
