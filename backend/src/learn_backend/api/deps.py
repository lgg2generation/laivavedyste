"""Bearer-token dependency shared by every content router (NFR-03)."""

from fastapi import APIRouter, Depends, HTTPException, Request, status

from learn_backend.auth import verify_token

_UNAUTHORIZED = HTTPException(
    status_code=status.HTTP_401_UNAUTHORIZED,
    detail="unauthorized",
    headers={"WWW-Authenticate": "Bearer"},
)


def require_device(request: Request) -> str:
    """Return the device name for a valid `Authorization: Bearer <token>`, else 401.

    `guard.RequestGuard` already rejects bad tokens before the body is read;
    this router-level check stays as a second line of defence in case a router
    is ever mounted without the middleware. The token never appears in
    responses or logs.
    """
    scheme, _, token = request.headers.get("authorization", "").partition(" ")
    if scheme.lower() != "bearer":
        raise _UNAUTHORIZED
    device = verify_token(token.strip(), request.app.state.settings.api_tokens)
    if device is None:
        raise _UNAUTHORIZED
    return device


def protected_router(prefix: str, tag: str) -> APIRouter:
    return APIRouter(prefix=prefix, tags=[tag], dependencies=[Depends(require_device)])
