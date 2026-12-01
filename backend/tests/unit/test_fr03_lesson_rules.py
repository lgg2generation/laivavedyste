"""FR-03: per-type lesson rules (stdlib, applied to the merged state on POST and PATCH)."""

import pytest

from learn_backend.content_rules import is_youtube_url, lesson_errors


def _fields(errors: list[tuple[str, str]]) -> set[str]:
    return {field for field, _ in errors}


def test_fr03_text_lesson_needs_a_body() -> None:
    assert lesson_errors({"type": "text", "body_md": "# Tokens"}) == []
    assert _fields(lesson_errors({"type": "text"})) == {"body_md"}
    assert _fields(lesson_errors({"type": "text", "body_md": ""})) == {"body_md"}
    assert _fields(lesson_errors({"type": "text", "body_md": "  \n"})) == {"body_md"}


@pytest.mark.parametrize("field", ["video_start_s", "video_end_s"])
@pytest.mark.parametrize("lesson_type", ["text", "image", "link"])
def test_fr03_clip_times_only_on_video_lessons(field: str, lesson_type: str) -> None:
    fields = {
        "type": lesson_type,
        "body_md": "b",
        "media_url": "https://example.com/a.png",
        "source_url": "https://example.com",
        field: 10,
    }

    assert _fields(lesson_errors(fields)) == {field}


def test_fr03_image_lesson_needs_an_http_media_url() -> None:
    assert lesson_errors({"type": "image", "media_url": "https://example.com/a.png"}) == []
    assert _fields(lesson_errors({"type": "image"})) == {"media_url"}
    assert _fields(lesson_errors({"type": "image", "media_url": "ftp://x/a.png"})) == {"media_url"}


def test_fr03_link_lesson_needs_an_http_source_url() -> None:
    assert lesson_errors({"type": "link", "source_url": "http://example.com/paper"}) == []
    assert _fields(lesson_errors({"type": "link"})) == {"source_url"}
    bad = {"type": "link", "source_url": "ftp://example.com/paper.pdf"}
    assert _fields(lesson_errors(bad)) == {"source_url"}


@pytest.mark.parametrize("url", ["javascript:alert(1)", "https://", "example.com", "data:x"])
def test_fr03_optional_urls_must_be_http_when_given(url: str) -> None:
    fields = {"type": "text", "body_md": "b", "source_url": url}

    assert _fields(lesson_errors(fields)) == {"source_url"}


YOUTUBE = "https://www.youtube.com/watch?v=zjkBMFhNj_g"


def test_fr03_youtube_clip_lesson() -> None:
    fields = {"type": "youtube", "media_url": YOUTUBE, "video_start_s": 60, "video_end_s": 300}

    assert lesson_errors(fields) == []
    assert lesson_errors({"type": "youtube", "media_url": YOUTUBE}) == []
    assert lesson_errors({"type": "youtube", "media_url": YOUTUBE, "video_end_s": 1}) == []
    assert lesson_errors({"type": "youtube", "media_url": YOUTUBE, "video_start_s": 0}) == []


@pytest.mark.parametrize(
    ("start", "end", "field"),
    [
        (300, 60, "video_end_s"),
        (60, 60, "video_end_s"),
        (-1, None, "video_start_s"),
        (None, 0, "video_end_s"),
    ],
)
def test_fr03_youtube_bad_clip(start: int | None, end: int | None, field: str) -> None:
    fields = {"type": "youtube", "media_url": YOUTUBE, "video_start_s": start, "video_end_s": end}

    assert field in _fields(lesson_errors(fields))


@pytest.mark.parametrize(
    "url",
    [
        "https://www.youtube.com/watch?v=zjkBMFhNj_g",
        "https://youtube.com/watch?v=zjkBMFhNj_g&t=42",
        "https://m.youtube.com/watch?v=zjkBMFhNj_g",
        "https://youtu.be/zjkBMFhNj_g",
        "https://youtu.be/zjkBMFhNj_g?t=10",
    ],
)
def test_fr03_youtube_url_forms_accepted(url: str) -> None:
    assert is_youtube_url(url)


@pytest.mark.parametrize(
    "url",
    [
        "https://vimeo.com/123",
        "http://www.youtube.com/watch?v=zjkBMFhNj_g",
        "https://www.youtube.com/watch",
        "https://www.youtube.com/watch?v=bad",
        "https://www.youtube.com/embed/zjkBMFhNj_g",
        "https://youtu.be/",
        "https://evil.example/youtube.com/watch?v=zjkBMFhNj_g",
        "https://www.youtube.com.evil.example/watch?v=zjkBMFhNj_g",
        "https://user@www.youtube.com/watch?v=zjkBMFhNj_g",
    ],
)
def test_fr03_youtube_url_forms_rejected(url: str) -> None:
    assert not is_youtube_url(url)
    assert _fields(lesson_errors({"type": "youtube", "media_url": url})) == {"media_url"}


def test_fr03_youtube_lesson_needs_a_media_url() -> None:
    assert _fields(lesson_errors({"type": "youtube"})) == {"media_url"}


def test_fr03_unknown_lesson_type() -> None:
    assert _fields(lesson_errors({"type": "podcast"})) == {"type"}
