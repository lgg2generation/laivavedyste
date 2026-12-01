"""FR-17: the API length limits live in content_rules, shared with the seed validator."""

from learn_backend import content_rules


def test_fr17_shared_length_limits() -> None:
    assert content_rules.MAX_TITLE == 200
    assert content_rules.MAX_BODY_MD == 200_000
    assert content_rules.MAX_CARD_TEXT == 20_000
    assert content_rules.MAX_OPTION == 500
    assert content_rules.MAX_URL_LENGTH == 2048
