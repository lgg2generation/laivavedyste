"""FR-16: the player lock-down guard."""

import importlib.util
import pathlib
import shutil

import pytest

_SCRIPT = pathlib.Path(__file__).resolve().parents[1] / "check_player_lockdown.py"
_spec = importlib.util.spec_from_file_location("check_player_lockdown", _SCRIPT)
assert _spec is not None and _spec.loader is not None
check_player_lockdown = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(check_player_lockdown)
main = check_player_lockdown.main
PLAYER = check_player_lockdown.PLAYER

_REPO = pathlib.Path(__file__).resolve().parents[2]


def _copy(tmp_path: pathlib.Path) -> pathlib.Path:
    """The repository's learnApp/src in a temp root."""
    root = tmp_path / "repo"
    shutil.copytree(_REPO / "learnApp" / "src", root / "learnApp" / "src")
    return root


def test_fr16_repository_passes() -> None:
    assert main([str(_REPO)]) == 0


def test_fr16_bridge_anywhere_fails(tmp_path: pathlib.Path, capsys: pytest.CaptureFixture[str]) -> None:
    root = _copy(tmp_path)
    other = root / "learnApp/src/commonMain/kotlin/lt/ekdev/learnunlock/App.kt"
    other.write_text(other.read_text(encoding="utf-8") + "\n// view.addJavascriptInterface(x, \"y\")\n", encoding="utf-8")

    assert main([str(root)]) == 1
    out = capsys.readouterr().out
    assert "App.kt" in out and "addJavascriptInterface" in out


def test_fr16_webkit_outside_player_fails(tmp_path: pathlib.Path, capsys: pytest.CaptureFixture[str]) -> None:
    root = _copy(tmp_path)
    other = root / "learnApp/src/androidMain/kotlin/lt/ekdev/learnunlock/MainActivity.kt"
    other.write_text("import android.webkit.WebView\n" + other.read_text(encoding="utf-8"), encoding="utf-8")

    assert main([str(root)]) == 1
    out = capsys.readouterr().out
    assert "MainActivity.kt,line=1" in out and "android.webkit" in out


@pytest.mark.parametrize("setting", ["allowFileAccess = false", "onRenderProcessGone"])
def test_fr16_dropped_setting_fails(tmp_path: pathlib.Path, capsys: pytest.CaptureFixture[str], setting: str) -> None:
    root = _copy(tmp_path)
    player = root / PLAYER
    player.write_text(player.read_text(encoding="utf-8").replace(setting, "removed"), encoding="utf-8")

    assert main([str(root)]) == 1
    out = capsys.readouterr().out
    assert "YouTubeClipPlayer.android.kt" in out and setting in out


def test_fr16_missing_player_fails(tmp_path: pathlib.Path, capsys: pytest.CaptureFixture[str]) -> None:
    root = _copy(tmp_path)
    (root / PLAYER).unlink()

    assert main([str(root)]) == 1
    assert "player file missing" in capsys.readouterr().out


def test_fr16_debugging_switch_fails(tmp_path: pathlib.Path, capsys: pytest.CaptureFixture[str]) -> None:
    root = _copy(tmp_path)
    player = root / PLAYER
    player.write_text(player.read_text(encoding="utf-8") + "\n// WebView.setWebContentsDebuggingEnabled(true)\n", encoding="utf-8")

    assert main([str(root)]) == 1
    assert "setWebContentsDebuggingEnabled" in capsys.readouterr().out
