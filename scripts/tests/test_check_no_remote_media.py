"""FR-18: no remote image loader or web view in learnApp's shared UI code."""

import importlib.util
import pathlib

import pytest

_SCRIPT = pathlib.Path(__file__).resolve().parents[1] / "check_no_remote_media.py"
_spec = importlib.util.spec_from_file_location("check_no_remote_media", _SCRIPT)
assert _spec is not None and _spec.loader is not None
check_no_remote_media = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(check_no_remote_media)
main = check_no_remote_media.main
find_media = check_no_remote_media.find_media

_REPO = pathlib.Path(__file__).resolve().parents[2]


def _folder(tmp_path: pathlib.Path, source: str) -> pathlib.Path:
    src = tmp_path / "commonMain"
    (src / "ui").mkdir(parents=True)
    (src / "ui" / "Lesson.kt").write_text("package x\n\n" + source + "\n", encoding="utf-8")
    return src


@pytest.mark.parametrize(
    ("source", "word"),
    [
        ('AsyncImage(model = url, contentDescription = null)', "AsyncImage"),
        ("import coil3.compose.AsyncImage", "coil"),
        ("val v = WebView(context)", "WebView"),
        ("// uses Coil for images", "coil"),
        ("SubcomposeAsyncImage(url)", "AsyncImage"),
        ("KamelImage(resource = r, contentDescription = null)", "KamelImage"),
        ("val r = asyncPainterResource(data = url)", "asyncPainterResource"),
        ("bytes.decodeToImageBitmap()", "decodeToImageBitmap"),
    ],
)
def test_fr18_remote_media_fails(
    tmp_path: pathlib.Path, capsys: pytest.CaptureFixture[str], source: str, word: str
) -> None:
    src = _folder(tmp_path, source)

    assert main([str(src)]) == 1

    out = capsys.readouterr().out
    assert "::error file=" in out
    assert "Lesson.kt,line=3" in out
    assert word in out


def test_fr18_missing_folder_fails(tmp_path: pathlib.Path, capsys: pytest.CaptureFixture[str]) -> None:
    assert main([str(tmp_path / "nope")]) == 1
    assert "does not exist" in capsys.readouterr().out


def test_fr18_plain_text_passes(tmp_path: pathlib.Path) -> None:
    src = _folder(tmp_path, 'Text(text = Strings.markdownImageNotLoaded)\nval recoiled = "coiled spring"')

    assert main([str(src)]) == 0


def test_fr18_find_media_reports_each_word_once_per_line() -> None:
    found = find_media("AsyncImage(x)\nok\nimport coil.compose.AsyncImage\n")
    assert found == [(1, "AsyncImage"), (3, "AsyncImage"), (3, "coil")]


def test_fr18_repository_passes() -> None:
    assert main([str(_REPO / "learnApp" / "src" / "commonMain")]) == 0


def _markdown_folder(tmp_path: pathlib.Path, sub: str, name: str, source: str) -> pathlib.Path:
    src = tmp_path / "commonMain"
    folder = src / "kotlin" / "lt" / "ekdev" / "learnunlock" / sub / "markdown"
    folder.mkdir(parents=True)
    (folder / name).write_text("package x\n\n" + source + "\n", encoding="utf-8")
    return src


@pytest.mark.parametrize(
    ("sub", "name", "source", "word"),
    [
        ("ui", "MarkdownView.kt", "val loader: LessonImageLoader? = null", "LessonImageLoader"),
        ("domain", "Markdown.kt", "val b = decodeImage(bytes, 2048)", "decodeImage"),
        ("ui", "MarkdownView.kt", "ImageFetcher(engine)", "ImageFetcher"),
        ("ui", "MarkdownView.kt", "LessonImageView(url)", "LessonImageView"),
        ("ui", "MarkdownView.kt", "fun MarkdownView(imageLoader: Any)", "imageLoader"),
        ("domain", "Markdown.kt", "var state: ImageLoad? = null", "ImageLoad"),
    ],
)
def test_fr23_markdown_cannot_reach_the_image_loader(
    tmp_path: pathlib.Path, capsys: pytest.CaptureFixture[str], sub: str, name: str, source: str, word: str
) -> None:
    src = _markdown_folder(tmp_path, sub, name, source)

    assert main([str(src)]) == 1

    out = capsys.readouterr().out
    assert f"{name},line=3" in out
    assert word in out


def test_fr23_loader_words_outside_markdown_pass(tmp_path: pathlib.Path) -> None:
    src = tmp_path / "commonMain"
    (src / "ui" / "media").mkdir(parents=True)
    (src / "ui" / "media" / "LessonImageView.kt").write_text("val l: LessonImageLoader? = null\n", encoding="utf-8")

    assert main([str(src)]) == 0

