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


def _append(root: pathlib.Path, rel: str, text: str) -> None:
    path = root / rel
    path.write_text(path.read_text(encoding="utf-8") + "\n" + text + "\n", encoding="utf-8")


_APP = "learnApp/src/commonMain/kotlin/lt/ekdev/learnunlock/App.kt"
_ACTIVITY = "learnApp/src/androidMain/kotlin/lt/ekdev/learnunlock/MainActivity.kt"


@pytest.mark.parametrize(
    ("rel", "line", "word"),
    [
        (_APP, "// implementation(androidx.webkit)", "androidx.webkit"),
        (_ACTIVITY, "// WebViewCompat.addWebMessageListener(v, n, s, l)", "addWebMessageListener"),
        (_ACTIVITY, "// val ch = v.createWebMessageChannel()", "createWebMessageChannel"),
        (_ACTIVITY, "// v.postWebMessage(m, u)", "postWebMessage"),
        (str(PLAYER), "// settings.allowFileAccessFromFileURLs = false", "allowFileAccessFromFileURLs"),
        (str(PLAYER), "// settings.allowUniversalAccessFromFileURLs = false", "allowUniversalAccessFromFileURLs"),
        (str(PLAYER), "// x = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW", "MIXED_CONTENT_ALWAYS_ALLOW"),
        (str(PLAYER), "// allowFileAccess = true", "allowFileAccess = true"),
        (str(PLAYER), "// allowContentAccess = true", "allowContentAccess = true"),
        (str(PLAYER), "// CookieManager.getInstance().setAcceptThirdPartyCookies(view, true)", "setAcceptThirdPartyCookies"),
        (_ACTIVITY, "val s = android.webkit.WebSettings.LOAD_DEFAULT", "android.webkit"),
        (_APP, "// android.webkit.CookieManager", "android.webkit"),
    ],
)
def test_fr16_loosening_or_bridging_anywhere_fails(
    tmp_path: pathlib.Path, capsys: pytest.CaptureFixture[str], rel: str, line: str, word: str
) -> None:
    root = _copy(tmp_path)
    _append(root, rel, line)

    assert main([str(root)]) == 1
    out = capsys.readouterr().out
    assert pathlib.PurePosixPath(rel).name in out and word in out


@pytest.mark.parametrize(
    "setting", ["javaScriptCanOpenWindowsAutomatically = false", "onPermissionRequest", "onPageStarted"]
)
def test_fr16_new_required_settings(tmp_path: pathlib.Path, capsys: pytest.CaptureFixture[str], setting: str) -> None:
    root = _copy(tmp_path)
    player = root / PLAYER
    player.write_text(player.read_text(encoding="utf-8").replace(setting, "removed"), encoding="utf-8")

    assert main([str(root)]) == 1
    assert setting in capsys.readouterr().out


@pytest.mark.parametrize("wrap", ["// {}", "/* {} */", 'val s = "{}"'])
def test_fr16_required_setting_in_a_comment_or_string_does_not_count(
    tmp_path: pathlib.Path, capsys: pytest.CaptureFixture[str], wrap: str
) -> None:
    root = _copy(tmp_path)
    player = root / PLAYER
    text = player.read_text(encoding="utf-8").replace("allowContentAccess = false", "removed")
    player.write_text(text + "\n" + wrap.format("allowContentAccess = false") + "\n", encoding="utf-8")

    assert main([str(root)]) == 1
    assert "lock-down setting missing: allowContentAccess = false" in capsys.readouterr().out
