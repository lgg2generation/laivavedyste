"""A small JSON-schema subset validator (stdlib only, SEC-01).

Supports `type` (object, array, string, integer, boolean), `properties`,
`required`, `additionalProperties: false`, `enum`, `minimum`, `maximum`,
`minLength`, `maxLength`, `minItems`, `maxItems` and `items`. A schema using
any other keyword raises `ValueError`, so a rule can never go silently
unchecked. Error messages name the path (`cards[0].answer`) and never echo
the value.
"""

from collections.abc import Mapping
from typing import Any

SUPPORTED_KEYWORDS = frozenset(
    {
        "type",
        "properties",
        "required",
        "additionalProperties",
        "enum",
        "minimum",
        "maximum",
        "minLength",
        "maxLength",
        "minItems",
        "maxItems",
        "items",
        # Annotations only: shown to the model, not checked.
        "description",
    }
)
_TYPES: dict[str, tuple[type, ...]] = {
    "object": (dict,),
    "array": (list,),
    "string": (str,),
    "integer": (int,),
    "boolean": (bool,),
}


def check_schema(schema: Mapping[str, Any], path: str = "$") -> None:
    """Raise ValueError if `schema` (or a nested schema) uses an unsupported keyword."""
    if not isinstance(schema, Mapping):
        raise ValueError(f"{path}: schema must be an object")
    unknown = sorted(set(schema) - SUPPORTED_KEYWORDS)
    if unknown:
        raise ValueError(f"{path}: unsupported schema keyword(s) {', '.join(unknown)}")
    if "type" in schema and schema["type"] not in _TYPES:
        raise ValueError(f"{path}: unsupported type {schema['type']!r}")
    if schema.get("additionalProperties", False) is not False:
        raise ValueError(f"{path}: additionalProperties may only be false")
    for name, sub in (schema.get("properties") or {}).items():
        check_schema(sub, f"{path}.{name}")
    if "items" in schema:
        check_schema(schema["items"], f"{path}[]")


def _is_type(value: object, type_name: str) -> bool:
    if type_name == "integer":
        return isinstance(value, int) and not isinstance(value, bool)
    return isinstance(value, _TYPES[type_name])


def _validate(value: object, schema: Mapping[str, Any], path: str, errors: list[str]) -> None:
    type_name = schema.get("type")
    if type_name is not None and not _is_type(value, type_name):
        errors.append(f"{path}: must be of type {type_name}")
        return
    if "enum" in schema and value not in schema["enum"]:
        errors.append(f"{path}: must be one of the allowed values")
    if isinstance(value, int) and not isinstance(value, bool):
        if "minimum" in schema and value < schema["minimum"]:
            errors.append(f"{path}: must be >= {schema['minimum']}")
        if "maximum" in schema and value > schema["maximum"]:
            errors.append(f"{path}: must be <= {schema['maximum']}")
    if isinstance(value, str):
        if "minLength" in schema and len(value) < schema["minLength"]:
            errors.append(f"{path}: must be at least {schema['minLength']} characters")
        if "maxLength" in schema and len(value) > schema["maxLength"]:
            errors.append(f"{path}: must be at most {schema['maxLength']} characters")
    if isinstance(value, list):
        if "minItems" in schema and len(value) < schema["minItems"]:
            errors.append(f"{path}: must hold at least {schema['minItems']} items")
        if "maxItems" in schema and len(value) > schema["maxItems"]:
            errors.append(f"{path}: must hold at most {schema['maxItems']} items")
        if "items" in schema:
            for index, item in enumerate(value):
                _validate(item, schema["items"], f"{path}[{index}]", errors)
    if isinstance(value, dict):
        properties: Mapping[str, Any] = schema.get("properties") or {}
        for name in schema.get("required") or []:
            if name not in value:
                errors.append(f"{_join(path, name)}: is required")
        if schema.get("additionalProperties", True) is False:
            for name in value:
                if name not in properties:
                    errors.append(f"{_join(path, str(name))}: is not an allowed field")
        for name, sub in properties.items():
            if name in value:
                _validate(value[name], sub, _join(path, name), errors)


def _join(path: str, name: str) -> str:
    return name if path == "" else f"{path}.{name}"


def validate(instance: object, schema: Mapping[str, Any]) -> list[str]:
    """Errors for `instance` against `schema`; `[]` means valid. Raises ValueError for a
    schema outside the supported subset."""
    check_schema(schema)
    errors: list[str] = []
    _validate(instance, schema, "", errors)
    return [error.removeprefix(": ") if error.startswith(": ") else error for error in errors]
