"""FR-09: no logging in learnApp's blocker code ("No logging in blocker code")."""

import importlib.util
import pathlib

import pytest

_SCRIPT = pathlib.Path(__file__).resolve().parents[1] / "check_blocker_logging.py"
_spec = importlib.util.spec_from_file_location("check_blocker_logging", _SCRIPT)
assert _spec is not None and _spec.loader is not None
check_blocker_logging = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(check_blocker_logging)
main = check_blocker_logging.main
find_logging = check_blocker_logging.find_logging

_REPO = pathlib.Path(__file__).resolve().parents[2]


def _tree(tmp_path: pathlib.Path, source: str, folder: str = "androidMain/kotlin/x/blocker") -> pathlib.Path:
    src = tmp_path / "src"
    (src / folder).mkdir(parents=True)
    (src / folder / "BlockerService.kt").write_text("package x\n\n" + source + "\n", encoding="utf-8")
    return src


@pytest.mark.parametrize(
    ("source", "word"),
    [
        ('Log.d("blocker", url)', "Log."),
        ("android.util.Log.i(TAG, text)", "Log."),
        ('println("url: $url")', "println"),
        ("print(text)", "print"),
        ('System.out.println("x")', "println"),
        ("e.printStackTrace()", "printStackTrace"),
        ("val q = '\"'; Log.w(TAG, url)", "Log."),
        ("val q = '\\\"'; Log.w(TAG, url)", "Log."),
    ],
)
def test_fr09_logging_in_blocker_code_fails(
    tmp_path: pathlib.Path, capsys: pytest.CaptureFixture[str], source: str, word: str
) -> None:
    src = _tree(tmp_path, source)

    assert main([str(src)]) == 1

    out = capsys.readouterr().out
    assert "::error file=" in out
    assert "BlockerService.kt,line=3" in out
    assert word in out


def test_fr09_clean_blocker_code_passes(tmp_path: pathlib.Path, capsys: pytest.CaptureFixture[str]) -> None:
    source = (
        "// Log.d is never used here; println neither\n"
        "/* Log.e(\"x\") */\n"
        'val text = "Log.d(not a call)"\n'
        "fun blog() = catalog.size\n"
        "myLog.d(x)\n"
    )
    src = _tree(tmp_path, source)

    assert main([str(src)]) == 0
    assert "OK" in capsys.readouterr().out


def test_fr09_logging_outside_blocker_folders_is_not_this_checks_concern(tmp_path: pathlib.Path) -> None:
    src = _tree(tmp_path, "val ok = 1")
    (src / "commonMain").mkdir()
    (src / "commonMain" / "Other.kt").write_text('println("x")\n', encoding="utf-8")

    assert main([str(src)]) == 0


def test_fr09_a_tree_without_blocker_folder_fails(tmp_path: pathlib.Path, capsys: pytest.CaptureFixture[str]) -> None:
    src = _tree(tmp_path, "val ok = 1", folder="androidMain/kotlin/x/focus")

    assert main([str(src)]) == 1
    assert "no blocker/ folder" in capsys.readouterr().out


def test_fr09_missing_folder_fails(tmp_path: pathlib.Path) -> None:
    assert main([str(tmp_path / "nope")]) == 1


def test_fr09_repository_blocker_code_does_not_log() -> None:
    assert main([str(_REPO / "learnApp" / "src")]) == 0
