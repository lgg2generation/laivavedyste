"""FR-14: items are identified by their canonical URL."""

import pytest

from learn_backend.pipeline.urls import canonical_url


@pytest.mark.parametrize(
    ("url", "canonical"),
    [
        ("HTTP://Example.COM:80/a//b/", "http://example.com/a/b"),
        ("https://example.com/?ref=hn&q=1", "https://example.com/?q=1"),
        ("https://example.com/", "https://example.com/"),
        ("https://example.com", "https://example.com/"),
        ("https://example.com/post?source=rss", "https://example.com/post"),
        ("https://example.com/post?source=hn", "https://example.com/post?source=hn"),
        ("http://example.com/a", "http://example.com/a"),
        (
            "https://WWW.Anthropic.com:443/news/mcp-update/?utm_source=x&b=2&a=1#top",
            "https://www.anthropic.com/news/mcp-update?a=1&b=2",
        ),
        (
            "https://www.anthropic.com/news/mcp-update?b=2&a=1&fbclid=abc",
            "https://www.anthropic.com/news/mcp-update?a=1&b=2",
        ),
        (
            "https://example.com/p?gclid=1&mc_cid=2&mc_eid=3&ref_src=twsrc&utm_medium=x&k=v",
            "https://example.com/p?k=v",
        ),
        ("https://example.com:8443/p", "https://example.com:8443/p"),
        ("http://example.com:443/p", "http://example.com:443/p"),
        ("https://bücher.example/a", "https://xn--bcher-kva.example/a"),
        ("https://[2606:4700::1111]:443/x", "https://[2606:4700::1111]/x"),
    ],
)
def test_fr14_canonical_url_rules(url: str, canonical: str) -> None:
    assert canonical_url(url) == canonical


def test_fr14_canonical_url_drops_user_info() -> None:
    assert canonical_url("https://user:pw@example.com/a") == "https://example.com/a"


@pytest.mark.parametrize("url", ["ftp://example.com/a", "not a url", "https:///nohost"])
def test_fr14_canonical_url_rejects_non_http_urls(url: str) -> None:
    with pytest.raises(ValueError):
        canonical_url(url)
