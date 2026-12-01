"""NFR-01 / SEC-01: the provider interface's stdlib core — schema checks and the fake."""

from typing import Any

import pytest

from learn_backend.llm import DataBlock, InvalidOutput, ProviderError, Usage
from learn_backend.llm.fake import FakeProvider, FakeReply
from learn_backend.llm.schema import check_schema, validate

SCORE_SCHEMA: dict[str, Any] = {
    "type": "object",
    "additionalProperties": False,
    "required": ["relevance", "reason", "topic"],
    "properties": {
        "relevance": {"type": "integer", "minimum": 0, "maximum": 10},
        "reason": {"type": "string", "minLength": 1, "maxLength": 300},
        "topic": {"type": "string", "enum": ["phase-1", "news"]},
    },
}


@pytest.mark.parametrize(
    ("instance", "field"),
    [
        ({"relevance": 11, "reason": "x", "topic": "news"}, "relevance"),
        ({"relevance": "8", "reason": "x", "topic": "news"}, "relevance"),
        ({"reason": "x", "topic": "news"}, "relevance"),
        ({"relevance": 8, "reason": "x", "topic": "made-up"}, "topic"),
    ],
)
def test_sec01_schema_validation_names_the_field(instance: dict[str, Any], field: str) -> None:
    errors = validate(instance, SCORE_SCHEMA)

    assert errors
    assert any(field in error for error in errors)


def test_sec01_a_valid_instance_has_no_errors() -> None:
    assert validate({"relevance": 8, "reason": "x", "topic": "news"}, SCORE_SCHEMA) == []


def test_sec01_extra_fields_are_rejected() -> None:
    reply = {"relevance": 9, "reason": "x", "topic": "news", "fetch_url": "http://x/"}

    assert any("fetch_url" in error for error in validate(reply, SCORE_SCHEMA))


def test_sec01_booleans_are_not_integers() -> None:
    errors = validate({"relevance": True, "reason": "x", "topic": "news"}, SCORE_SCHEMA)

    assert any("relevance" in error for error in errors)


def test_sec01_arrays_and_nested_objects_are_checked() -> None:
    schema = {
        "type": "object",
        "additionalProperties": False,
        "required": ["cards"],
        "properties": {
            "cards": {
                "type": "array",
                "minItems": 1,
                "maxItems": 2,
                "items": {
                    "type": "object",
                    "additionalProperties": False,
                    "required": ["ok"],
                    "properties": {"ok": {"type": "boolean"}},
                },
            }
        },
    }

    assert validate({"cards": [{"ok": True}]}, schema) == []
    assert validate({"cards": []}, schema)
    assert validate({"cards": [{"ok": True}] * 3}, schema)
    assert any("cards[0].ok" in e for e in validate({"cards": [{"ok": "yes"}]}, schema))
    assert any("cards[0]" in e for e in validate({"cards": [{"ok": True, "x": 1}]}, schema))


@pytest.mark.parametrize("keyword", ["pattern", "oneOf", "format", "$ref"])
def test_sec01_unsupported_schema_keywords_raise(keyword: str) -> None:
    schema = {"type": "object", "properties": {"a": {"type": "string", keyword: "x"}}}

    with pytest.raises(ValueError, match="a"):
        validate({"a": "b"}, schema)
    with pytest.raises(ValueError):
        check_schema(schema)


def test_nfr01_fake_provider_records_each_call() -> None:
    provider = FakeProvider([FakeReply({"relevance": 8, "reason": "x", "topic": "news"})])
    blocks = [DataBlock("article_text", "hello")]

    result = provider.complete_json(
        system="S", data_blocks=blocks, schema=SCORE_SCHEMA, model_role="score", max_tokens=300
    )

    assert result.data == {"relevance": 8, "reason": "x", "topic": "news"}
    assert result.model == provider.model_for("score")
    [call] = provider.calls
    assert (call.system, call.model_role, call.max_tokens) == ("S", "score", 300)
    assert call.data_blocks == blocks
    assert call.schema == SCORE_SCHEMA
    assert '<<<DATA name="article_text"' in call.rendered
    assert "hello" in call.rendered


def test_nfr01_fake_provider_validates_its_scripted_replies() -> None:
    provider = FakeProvider(
        [FakeReply({"relevance": 11, "reason": "x", "topic": "news"}, Usage(5, 7))]
    )

    with pytest.raises(InvalidOutput) as raised:
        provider.complete_json(
            system="S", data_blocks=[], schema=SCORE_SCHEMA, model_role="score", max_tokens=300
        )

    assert raised.value.errors
    assert raised.value.usage == Usage(5, 7)
    assert len(provider.calls) == 1


def test_nfr01_fake_provider_raises_scripted_errors_and_accepts_plain_dicts() -> None:
    provider = FakeProvider(
        [
            ProviderError("boom", retryable=False, status=400),
            {"relevance": 1, "reason": "r", "topic": "news"},
        ]
    )
    kwargs: dict[str, Any] = {
        "system": "S",
        "data_blocks": [],
        "schema": SCORE_SCHEMA,
        "model_role": "score",
        "max_tokens": 300,
    }

    with pytest.raises(ProviderError) as raised:
        provider.complete_json(**kwargs)
    assert (raised.value.retryable, raised.value.status) == (False, 400)
    assert provider.complete_json(**kwargs).usage == Usage(0, 0)
    with pytest.raises(AssertionError):
        provider.complete_json(**kwargs)
