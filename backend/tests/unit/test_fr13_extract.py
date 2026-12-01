"""FR-13: fetched pages are reduced to the article text before the model sees them."""

from pathlib import Path

import pytest

from learn_backend.pipeline.extract import MIN_TEXT_CHARS, html_to_text

FIXTURES = Path(__file__).resolve().parent / "fixtures" / "html"


def fixture(name: str) -> bytes:
    return (FIXTURES / name).read_bytes()


def test_fr13_html_is_reduced_to_the_article_text() -> None:
    extracted = html_to_text(fixture("article.html"), "text/html")

    assert extracted.title == "Real title"
    assert extracted.text == (
        "First paragraph of the article & its bold words.\n\nSecond paragraph of the article."
    )
    for dropped in ("alert(1)", "navigation", "Footer", "Sidebar", "color: red"):
        assert dropped not in extracted.text
    assert extracted.chars == len(extracted.text)


def test_fr13_main_is_used_without_an_article() -> None:
    extracted = html_to_text(fixture("main.html"), "text/html; charset=utf-8")

    assert extracted.title == "Main page title"
    assert extracted.text == "Heading\n\nMain text one.\n\nItem A\n\nItem B"


def test_fr13_body_text_without_article_or_main() -> None:
    extracted = html_to_text(fixture("body.html"), "text/html")

    assert extracted.title is None
    assert extracted.text == "Plain body text.\n\nNext line.\n\nLast."


def test_fr13_charset_from_meta() -> None:
    extracted = html_to_text(fixture("latin1.html"), "text/html")

    assert extracted.title == "Café"
    assert extracted.text == "Crème brûlée."


def test_fr13_charset_from_the_header_wins() -> None:
    body = "<p>Žąsis</p>".encode("windows-1257")

    assert html_to_text(body, "text/html; charset=windows-1257").text == "Žąsis"


def test_fr13_unknown_charset_falls_back_to_utf8() -> None:
    extracted = html_to_text("<p>naïve \xff</p>".encode() + b"\xff", "text/html; charset=nope")

    assert extracted.text.startswith("naïve")


def test_fr13_plain_text_passes_through() -> None:
    extracted = html_to_text(b"Line one.\n\nLine <two>.", "text/plain")

    assert extracted.title is None
    assert extracted.text == "Line one.\n\nLine <two>."


def test_fr13_long_titles_are_cut_to_300() -> None:
    html = f"<title>{'t' * 400}</title><p>x</p>".encode()

    assert html_to_text(html, "text/html").title == "t" * 300


@pytest.mark.parametrize(("length", "enough"), [(150, False), (199, False), (200, True)])
def test_fr13_extracted_length_is_reported(length: int, enough: bool) -> None:
    extracted = html_to_text(f"<article><p>{'a' * length}</p></article>".encode(), "text/html")

    assert extracted.chars == length
    assert (extracted.chars >= MIN_TEXT_CHARS) is enough


def test_fr13_nul_characters_are_dropped() -> None:
    extracted = html_to_text(b"<title>A\x00B</title><p>x\x00y</p>", "text/html")

    assert extracted.title == "A B"
    assert extracted.text == "x y"
    assert "\x00" not in html_to_text(b"a\x00b", "text/plain").text


@pytest.mark.parametrize("charset", ["idna", "undefined", "base64", "rot13", "utf-8-sig"])
def test_fr13_hostile_charsets_fall_back_to_utf8(charset: str) -> None:
    body = "<p>Caf\u00e9 \u00e0 la carte.</p>".encode() + b"\xff\x80"

    from_header = html_to_text(body, f"text/html; charset={charset}")
    from_meta = html_to_text(f'<meta charset="{charset}">'.encode() + body, "text/html")

    for extracted in (from_header, from_meta):
        assert extracted.text.startswith("Caf\u00e9 \u00e0 la carte.")


def test_fr13_idna_fixture_page_is_read() -> None:
    extracted = html_to_text(fixture("idna_charset.html"), "text/html; charset=idna")

    assert extracted.title == "Idna page"
    assert "x\u00e9" in extracted.text
