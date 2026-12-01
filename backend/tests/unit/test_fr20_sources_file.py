"""FR-20: backend/sources.json lists the news sources and is validated before every sync."""

from pathlib import Path

import pytest

from learn_backend.pipeline.sources_file import SourceSpec, load_sources

BACKEND = Path(__file__).resolve().parents[2]
FIXTURES = Path(__file__).resolve().parent / "fixtures" / "sources"


def test_fr20_the_repositorys_sources_file_is_valid() -> None:
    specs, errors = load_sources(BACKEND / "sources.json")

    assert errors == []
    assert {"feed", "hn", "arxiv"} <= {spec.kind for spec in specs}
    assert all(spec.url.startswith("https://") for spec in specs)


def test_fr20_a_valid_file_is_read_with_defaults() -> None:
    specs, errors = load_sources(FIXTURES / "valid.json")

    assert errors == []
    assert specs == [
        SourceSpec(
            slug="a",
            kind="feed",
            url="https://a.example.com/feed.xml",
            keywords=(),
            topic_hint=None,
            poll_interval_hours=6,
        ),
        SourceSpec(
            slug="hn",
            kind="hn",
            url="https://hn.algolia.com/api/v1/search?tags=front_page",
            keywords=("llm", "MCP"),
            topic_hint="phase-1",
            poll_interval_hours=12,
        ),
    ]


@pytest.mark.parametrize(
    ("name", "field"),
    [
        ("duplicate_slug.json", "sources[1].slug"),
        ("http_url.json", "sources[0].url"),
        ("hn_without_keywords.json", "sources[0].keywords"),
        ("interval_zero.json", "sources[0].poll_interval_hours"),
    ],
)
def test_fr20_invalid_files_name_the_field(name: str, field: str) -> None:
    specs, errors = load_sources(FIXTURES / name)

    assert specs == []
    assert errors, name
    assert any(error.startswith(f"{field}: ") for error in errors), errors


@pytest.mark.parametrize(
    ("text", "field"),
    [
        ("not json", "sources.json"),
        ('{"sources": {}}', "sources"),
        ('{"sources": [], "extra": 1}', "extra"),
        ('{"sources": [{"slug": "Bad Slug", "kind": "feed", "url": "https://x.example"}]}',
         "sources[0].slug"),
        ('{"sources": [{"slug": "x", "kind": "rss", "url": "https://x.example"}]}',
         "sources[0].kind"),
        ('{"sources": [{"slug": "x", "kind": "feed", "url": "https://u@x.example/"}]}',
         "sources[0].url"),
        ('{"sources": [{"slug": "x", "kind": "feed", "url": "https://x.example", "on": 1}]}',
         "sources[0].on"),
        ('{"sources": [{"slug": "x", "kind": "feed", "url": "https://x.example",'
         ' "poll_interval_hours": true}]}', "sources[0].poll_interval_hours"),
        ('{"sources": [{"slug": "x", "kind": "feed", "url": "https://x.example",'
         ' "poll_interval_hours": 169}]}', "sources[0].poll_interval_hours"),
        ('{"sources": [{"slug": "x", "kind": "feed", "url": "https://x.example",'
         ' "keywords": ["", 3]}]}', "sources[0].keywords"),
        ('{"sources": [{"slug": "x", "kind": "feed", "url": "https://x.example",'
         ' "topic_hint": "Not a slug"}]}', "sources[0].topic_hint"),
    ],
)  # fmt: skip
def test_fr20_more_invalid_files(tmp_path: Path, text: str, field: str) -> None:
    path = tmp_path / "sources.json"
    path.write_text(text, encoding="utf-8")

    specs, errors = load_sources(path)

    assert specs == []
    assert any(error.startswith(f"{field}: ") for error in errors), errors


def test_fr20_a_missing_file_is_an_error(tmp_path: Path) -> None:
    specs, errors = load_sources(tmp_path / "missing.json")

    assert specs == []
    assert errors and errors[0].startswith("sources.json: ")
