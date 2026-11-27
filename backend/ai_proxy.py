"""
Stateless multi-provider BYOK AI proxy router for ASL Beats.

Security guarantees:
- Ships with ZERO hardcoded or default AI API keys.
- Accepts provider configuration strictly per request via HTTPS headers:
    X-AI-Provider, X-AI-Api-Key, X-AI-Model, X-AI-Base-Url
- Never stores, caches, or logs the user's API key on the server.
- Enforces HTTPS-only and blocks private/loopback/link-local/metadata IPs on custom base URLs (SSRF protection).
"""

from __future__ import annotations

import ipaddress
import socket
from typing import Any, List, Optional
from urllib.parse import urlparse

import httpx
from fastapi import APIRouter, Header, HTTPException
from pydantic import BaseModel, Field

router = APIRouter(prefix="/api/ai", tags=["BYOK AI Proxy"])

AI_UPSTREAM_TIMEOUT_SECONDS = 55.0

PROVIDER_DEFAULTS: dict[str, dict[str, str]] = {
    "gemini": {
        "display": "Google Gemini",
        "base_url": "https://generativelanguage.googleapis.com/v1beta",
        "model": "gemini-2.5-flash",
    },
    "openai": {
        "display": "OpenAI",
        "base_url": "https://api.openai.com/v1",
        "model": "gpt-4o-mini",
    },
    "anthropic": {
        "display": "Anthropic Claude",
        "base_url": "https://api.anthropic.com/v1",
        "model": "claude-3-5-haiku-latest",
    },
    "groq": {
        "display": "Groq",
        "base_url": "https://api.groq.com/openai/v1",
        "model": "llama-3.3-70b-versatile",
    },
    "openrouter": {
        "display": "OpenRouter",
        "base_url": "https://openrouter.ai/api/v1",
        "model": "google/gemini-2.0-flash-001",
    },
    "deepseek": {
        "display": "DeepSeek",
        "base_url": "https://api.deepseek.com/v1",
        "model": "deepseek-chat",
    },
    "mistral": {
        "display": "Mistral",
        "base_url": "https://api.mistral.ai/v1",
        "model": "mistral-small-latest",
    },
    "perplexity": {
        "display": "Perplexity",
        "base_url": "https://api.perplexity.ai",
        "model": "sonar",
    },
    "custom_openai": {
        "display": "Custom OpenAI-Compatible",
        "base_url": "",
        "model": "gpt-4o-mini",
    },
}

BLOCKED_HOSTS = {
    "localhost",
    "metadata.google.internal",
    "169.254.169.254",
    "0.0.0.0",
}


class ChatMessage(BaseModel):
    role: str = Field(..., pattern="^(user|assistant|system)$")
    content: str = Field(..., min_length=1, max_length=32000)


class AiChatRequest(BaseModel):
    messages: List[ChatMessage] = Field(..., min_length=1, max_length=24)
    systemInstruction: Optional[str] = Field(default=None, max_length=8000)
    expectJson: bool = False
    temperature: float = Field(default=0.5, ge=0.0, le=2.0)
    imageBase64: Optional[str] = None
    audioBase64: Optional[str] = None


class AiChatResponse(BaseModel):
    provider: str
    model: str
    content: str


class AiTestResponse(BaseModel):
    ok: bool
    provider: str
    model: str
    message: str


def _validate_custom_base_url(raw_url: str) -> str:
    cleaned = raw_url.strip().rstrip("/")
    parsed = urlparse(cleaned)
    if parsed.scheme != "https":
        raise HTTPException(status_code=400, detail="Custom AI Base URL must use HTTPS.")
    host = (parsed.hostname or "").lower()
    if not host or host in BLOCKED_HOSTS or host.endswith(".local") or host.endswith(".internal"):
        raise HTTPException(status_code=400, detail="Custom AI Base URL host is not permitted.")

    # Reject literal private/loopback/link-local/reserved IPs
    try:
        ip = ipaddress.ip_address(host)
        if not ip.is_global:
            raise HTTPException(status_code=400, detail="Custom AI Base URL must point to a public endpoint.")
    except ValueError:
        # Hostname — verify resolved addresses are public if resolvable
        try:
            infos = socket.getaddrinfo(host, parsed.port or 443, type=socket.SOCK_STREAM)
            for info in infos:
                addr = info[4][0]
                ip = ipaddress.ip_address(addr)
                if not ip.is_global:
                    raise HTTPException(
                        status_code=400,
                        detail="Custom AI Base URL resolves to a non-public address.",
                    )
        except HTTPException:
            raise
        except OSError:
            # DNS may be handled later by upstream client; let httpx handle unreachable host
            pass

    return cleaned


def _resolve_provider_config(
    provider_header: Optional[str],
    api_key_header: Optional[str],
    model_header: Optional[str],
    base_url_header: Optional[str],
) -> tuple[str, str, str, str, str]:
    api_key = (api_key_header or "").strip()
    if not api_key:
        raise HTTPException(
            status_code=401,
            detail="Missing X-AI-Api-Key header. Enter your own API key in ASL Beats Settings.",
        )

    provider = (provider_header or "gemini").strip().lower()
    if provider not in PROVIDER_DEFAULTS:
        raise HTTPException(
            status_code=400,
            detail=f"Unsupported AI provider '{provider}'.",
        )

    defaults = PROVIDER_DEFAULTS[provider]
    model = (model_header or "").strip() or defaults["model"]

    if base_url_header and base_url_header.strip():
        base_url = _validate_custom_base_url(base_url_header)
    elif defaults["base_url"]:
        base_url = defaults["base_url"]
    else:
        raise HTTPException(
            status_code=400,
            detail="X-AI-Base-Url header is required for custom_openai provider.",
        )

    return provider, defaults["display"], api_key, model, base_url


def _map_upstream_error(status_code: int, display_name: str, model: str) -> HTTPException:
    if status_code in (401, 403):
        return HTTPException(
            status_code=401,
            detail=f"Invalid API key or unauthorized access for {display_name}. Check your key in Settings.",
        )
    if status_code == 429:
        return HTTPException(
            status_code=429,
            detail=f"Rate limit or quota reached for {display_name}. Please wait a moment and try again.",
        )
    if status_code == 404:
        return HTTPException(
            status_code=404,
            detail=f"Model '{model}' or endpoint was not found on {display_name}.",
        )
    return HTTPException(
        status_code=502,
        detail=f"{display_name} returned an upstream error (HTTP {status_code}).",
    )


async def _dispatch_to_provider(
    provider: str,
    display_name: str,
    api_key: str,
    model: str,
    base_url: str,
    req: AiChatRequest,
) -> str:
    try:
        async with httpx.AsyncClient(timeout=AI_UPSTREAM_TIMEOUT_SECONDS) as client:
            if provider == "gemini":
                return await _call_gemini(client, display_name, api_key, model, base_url, req)
            if provider == "anthropic":
                return await _call_anthropic(client, display_name, api_key, model, base_url, req)
            return await _call_openai_compatible(
                client, provider, display_name, api_key, model, base_url, req
            )
    except HTTPException:
        raise
    except httpx.TimeoutException as exc:
        raise HTTPException(
            status_code=504,
            detail=f"Request to {display_name} timed out. Please try again.",
        ) from exc
    except httpx.HTTPError as exc:
        raise HTTPException(
            status_code=502,
            detail=f"Network error reaching {display_name}.",
        ) from exc


async def _call_gemini(
    client: httpx.AsyncClient,
    display_name: str,
    api_key: str,
    model: str,
    base_url: str,
    req: AiChatRequest,
) -> str:
    contents: list[dict[str, Any]] = []
    for idx, msg in enumerate(req.messages):
        is_last = idx == len(req.messages) - 1
        parts: list[dict[str, Any]] = []
        if is_last and req.imageBase64:
            parts.append({"inline_data": {"mime_type": "image/jpeg", "data": req.imageBase64}})
        if is_last and req.audioBase64:
            parts.append({"inline_data": {"mime_type": "audio/wav", "data": req.audioBase64}})
        parts.append({"text": msg.content})
        contents.append(
            {
                "role": "model" if msg.role == "assistant" else "user",
                "parts": parts,
            }
        )

    payload: dict[str, Any] = {
        "contents": contents,
        "generationConfig": {"temperature": req.temperature},
    }
    if req.expectJson:
        payload["generationConfig"]["responseMimeType"] = "application/json"
    if req.systemInstruction:
        payload["system_instruction"] = {"parts": [{"text": req.systemInstruction}]}

    resp = await client.post(
        f"{base_url}/models/{model}:generateContent",
        headers={"x-goog-api-key": api_key, "Content-Type": "application/json"},
        json=payload,
    )
    if resp.status_code >= 400:
        raise _map_upstream_error(resp.status_code, display_name, model)

    data = resp.json()
    candidates = data.get("candidates") or []
    if not candidates:
        raise HTTPException(status_code=502, detail="Empty response from Google Gemini.")
    parts = (candidates[0].get("content") or {}).get("parts") or []
    return "".join(str(p.get("text", "")) for p in parts if isinstance(p, dict))


async def _call_anthropic(
    client: httpx.AsyncClient,
    display_name: str,
    api_key: str,
    model: str,
    base_url: str,
    req: AiChatRequest,
) -> str:
    url = base_url if base_url.endswith("/messages") else f"{base_url}/messages"
    messages: list[dict[str, Any]] = []
    for idx, msg in enumerate(req.messages):
        is_last = idx == len(req.messages) - 1
        role = "assistant" if msg.role == "assistant" else "user"
        if is_last and req.imageBase64:
            messages.append(
                {
                    "role": role,
                    "content": [
                        {
                            "type": "image",
                            "source": {
                                "type": "base64",
                                "media_type": "image/jpeg",
                                "data": req.imageBase64,
                            },
                        },
                        {"type": "text", "text": msg.content},
                    ],
                }
            )
        else:
            messages.append({"role": role, "content": msg.content})

    payload: dict[str, Any] = {
        "model": model,
        "max_tokens": 2048,
        "temperature": min(max(req.temperature, 0.0), 1.0),
        "messages": messages,
    }
    if req.systemInstruction:
        payload["system"] = req.systemInstruction

    resp = await client.post(
        url,
        headers={
            "x-api-key": api_key,
            "anthropic-version": "2023-06-01",
            "Content-Type": "application/json",
        },
        json=payload,
    )
    if resp.status_code >= 400:
        raise _map_upstream_error(resp.status_code, display_name, model)

    data = resp.json()
    blocks = data.get("content") or []
    return "".join(
        str(b.get("text", ""))
        for b in blocks
        if isinstance(b, dict) and b.get("type") == "text"
    )


async def _call_openai_compatible(
    client: httpx.AsyncClient,
    provider: str,
    display_name: str,
    api_key: str,
    model: str,
    base_url: str,
    req: AiChatRequest,
) -> str:
    url = base_url if base_url.endswith("/chat/completions") else f"{base_url}/chat/completions"
    messages: list[dict[str, Any]] = []
    if req.systemInstruction:
        messages.append({"role": "system", "content": req.systemInstruction})
    for idx, msg in enumerate(req.messages):
        is_last = idx == len(req.messages) - 1
        role = "assistant" if msg.role == "assistant" else "user"
        if is_last and req.imageBase64:
            messages.append(
                {
                    "role": role,
                    "content": [
                        {"type": "text", "text": msg.content},
                        {
                            "type": "image_url",
                            "image_url": {"url": f"data:image/jpeg;base64,{req.imageBase64}"},
                        },
                    ],
                }
            )
        else:
            messages.append({"role": role, "content": msg.content})

    payload: dict[str, Any] = {
        "model": model,
        "messages": messages,
        "temperature": req.temperature,
    }
    if req.expectJson and provider in {"openai", "groq", "deepseek", "mistral"}:
        payload["response_format"] = {"type": "json_object"}

    headers = {
        "Authorization": f"Bearer {api_key}",
        "Content-Type": "application/json",
    }
    if provider == "openrouter":
        headers["X-Title"] = "ASL Beats"

    resp = await client.post(url, headers=headers, json=payload)
    if resp.status_code >= 400:
        raise _map_upstream_error(resp.status_code, display_name, model)

    data = resp.json()
    choices = data.get("choices") or []
    if not choices:
        raise HTTPException(status_code=502, detail=f"Empty response from {display_name}.")
    return str((choices[0].get("message") or {}).get("content", ""))


@router.post("/chat", response_model=AiChatResponse)
async def ai_chat_proxy(
    body: AiChatRequest,
    x_ai_provider: Optional[str] = Header(default=None, alias="X-AI-Provider"),
    x_ai_api_key: Optional[str] = Header(default=None, alias="X-AI-Api-Key"),
    x_ai_model: Optional[str] = Header(default=None, alias="X-AI-Model"),
    x_ai_base_url: Optional[str] = Header(default=None, alias="X-AI-Base-Url"),
) -> AiChatResponse:
    provider, display_name, api_key, model, base_url = _resolve_provider_config(
        x_ai_provider, x_ai_api_key, x_ai_model, x_ai_base_url
    )
    content = await _dispatch_to_provider(provider, display_name, api_key, model, base_url, body)
    return AiChatResponse(provider=provider, model=model, content=content)


@router.post("/test", response_model=AiTestResponse)
async def ai_test_connection(
    x_ai_provider: Optional[str] = Header(default=None, alias="X-AI-Provider"),
    x_ai_api_key: Optional[str] = Header(default=None, alias="X-AI-Api-Key"),
    x_ai_model: Optional[str] = Header(default=None, alias="X-AI-Model"),
    x_ai_base_url: Optional[str] = Header(default=None, alias="X-AI-Base-Url"),
) -> AiTestResponse:
    provider, display_name, api_key, model, base_url = _resolve_provider_config(
        x_ai_provider, x_ai_api_key, x_ai_model, x_ai_base_url
    )
    probe = AiChatRequest(
        messages=[ChatMessage(role="user", content="Reply with OK.")],
        systemInstruction="Respond briefly.",
        temperature=0.0,
    )
    reply = await _dispatch_to_provider(provider, display_name, api_key, model, base_url, probe)
    return AiTestResponse(
        ok=bool(reply.strip()),
        provider=provider,
        model=model,
        message=f"Connected to {display_name} ({model}).",
    )
