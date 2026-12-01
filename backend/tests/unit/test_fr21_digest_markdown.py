"""FR-21: the weekly digest body is our own Markdown; feed text cannot inject links."""

import re
from datetime import UTC, datetime

from learn_backend.pipeline.digest import (
    MAX_ENTRIES,
    DigestItem,
    digest_markdown,
    digest_title,
    previous_week,
)

LINK_TARGET_RE = re.compile(r"\]\(([^)]*)\)")


def _item(title: str | None, url: str, relevance: int = 4, reason: str = "meh") -> DigestItem:
    return DigestItem(title=title, url=url, relevance=relevance, reason=reason)


def test_fr21_feed_titles_cannot_inject_markdown() -> None:
    body = digest_markdown(
        [
            _item("[click](http://evil.example)", "https://example.com/a"),
            _item("Wiki", "https://example.com/wiki/A_(b) c"),
        ],
        "2026-W49",
    )
    lines = [line for line in body.splitlines() if line.startswith("- ")]

    assert LINK_TARGET_RE.findall(lines[0]) == ["https://example.com/a"]
    assert r"\[click\]\(http\://evil.example\)" in lines[0]
    assert LINK_TARGET_RE.findall(lines[1]) == ["https://example.com/wiki/A_%28b%29%20c"]


def test_fr21_a_digest_line_has_title_link_score_and_reason() -> None:
    body = digest_markdown(
        [_item("Post *one*", "https://example.com/1", 5, "marketing <b>post</b>")], "2026-W49"
    )

    assert r"- [Post \*one\*](https://example.com/1) — 5/10: marketing \<b\>post\</b\>" in body
    assert "2026-W49" in body


def test_fr21_bare_urls_in_titles_and_reasons_are_not_autolinked() -> None:
    body = digest_markdown(
        [
            _item(
                "See https://evil.example and WWW.evil.example",
                "https://example.com/1",
                reason="mirror at http://x.example/y or www.x.example ~~struck~~",
            )
        ],
        "2026-W49",
    )
    [line] = [line for line in body.splitlines() if line.startswith("- ")]
    outside = LINK_TARGET_RE.sub("]()", line)

    assert LINK_TARGET_RE.findall(line) == ["https://example.com/1"]
    assert re.search(r"(?<!\\)://", outside) is None  # only escaped `\://` is left
    assert "www." not in outside.lower()
    assert "~~" not in outside
    assert r"https\://evil.example" in line
    assert r"\~\~struck\~\~" in line


def test_fr21_reasons_and_titles_stay_on_one_line() -> None:
    body = digest_markdown(
        [_item("Two\nlines", "https://example.com/1", reason="a\n\n# Heading\\")], "2026-W49"
    )
    entry_lines = [line for line in body.splitlines() if line.startswith("- ")]

    assert len(entry_lines) == 1
    assert "\n# Heading" not in body
    assert entry_lines[0].endswith("\\\\")  # a trailing backslash is escaped too


def test_fr21_an_item_without_a_title_shows_its_url() -> None:
    body = digest_markdown([_item(None, "https://example.com/x_y")], "2026-W49")

    assert r"- [https\://example.com/x\_y](https://example.com/x_y)" in body


def test_fr21_at_most_100_entries() -> None:
    items = [_item(f"T{n}", f"https://example.com/{n}") for n in range(MAX_ENTRIES + 5)]

    body = digest_markdown(items, "2026-W49")

    assert MAX_ENTRIES == 100
    assert sum(line.startswith("- ") for line in body.splitlines()) == 100


def test_fr21_previous_week_in_vilnius() -> None:
    # Monday 2026-12-07 06:00Z is 08:00 in Vilnius: week 50, so the digest is for 49.
    week, start, end = previous_week(datetime(2026, 12, 7, 6, 0, tzinfo=UTC))
    assert week == "2026-W49"
    assert start == datetime(2026, 11, 29, 22, 0, tzinfo=UTC)  # Mon 30 Nov 00:00 EET
    assert end == datetime(2026, 12, 6, 22, 0, tzinfo=UTC)

    # Sunday 22:30Z is already Monday 00:30 in Vilnius.
    assert previous_week(datetime(2026, 12, 6, 22, 30, tzinfo=UTC))[0] == "2026-W49"
    assert previous_week(datetime(2026, 12, 6, 21, 30, tzinfo=UTC))[0] == "2026-W48"
    # Across the year boundary: 2027-01-04 is in 2027-W01.
    assert previous_week(datetime(2027, 1, 4, 12, 0, tzinfo=UTC))[0] == "2026-W53"
    assert digest_title("2026-W49") == "Skipped in 2026-W49"
