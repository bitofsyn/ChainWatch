"""OpenAiCompatibleAdapter HTTP 경로 테스트 — httpx.MockTransport로 실제 네트워크 없이 검증한다."""

import json

import httpx
import pytest

from app.adapters.base import AdapterResult, ModelAdapterError
from app.adapters.openai_compatible_adapter import OpenAiCompatibleAdapter


def _adapter(base_url: str = "http://localhost:1234") -> OpenAiCompatibleAdapter:
    return OpenAiCompatibleAdapter(name="lmstudio", base_url=base_url, model="local-model", timeout_seconds=5.0)


def _patch_transport(monkeypatch, handler):
    """어댑터 내부의 httpx.AsyncClient가 MockTransport를 쓰도록 바꾼다."""
    transport = httpx.MockTransport(handler)
    original_client = httpx.AsyncClient
    created: list[dict] = []

    class TransportInjectingClient(original_client):
        def __init__(self, **kwargs):
            created.append(dict(kwargs))
            kwargs["transport"] = transport
            super().__init__(**kwargs)

    monkeypatch.setattr(httpx, "AsyncClient", TransportInjectingClient)
    return created


def _ok_body(content) -> dict:
    return {"id": "chatcmpl-1", "choices": [{"message": {"role": "assistant", "content": content}}]}


async def test_generate_sends_expected_request_and_maps_result(monkeypatch):
    captured: dict = {}

    def handler(request: httpx.Request) -> httpx.Response:
        captured["url"] = str(request.url)
        captured["payload"] = json.loads(request.content)
        return httpx.Response(200, json=_ok_body('  {"riskSummary": "테스트"}\n'))

    created = _patch_transport(monkeypatch, handler)

    # base_url 끝의 슬래시는 경로가 겹치지 않게 떼어 낸다
    result = await _adapter("http://localhost:1234/").generate("user prompt", system="system prompt")

    assert captured["url"] == "http://localhost:1234/v1/chat/completions"
    assert captured["payload"] == {
        "model": "local-model",
        "messages": [
            {"role": "system", "content": "system prompt"},
            {"role": "user", "content": "user prompt"},
        ],
    }
    assert created == [{"timeout": 5.0}]
    assert result == AdapterResult(
        report='{"riskSummary": "테스트"}',
        # 한글이 \uXXXX 로 바뀌지 않은 원문 그대로 남는다
        raw_response=json.dumps(_ok_body('  {"riskSummary": "테스트"}\n'), ensure_ascii=False),
        model="local-model",
    )
    assert "테스트" in result.raw_response


async def test_generate_without_system_sends_only_user_message(monkeypatch):
    captured: dict = {}

    def handler(request: httpx.Request) -> httpx.Response:
        captured["payload"] = json.loads(request.content)
        return httpx.Response(200, json=_ok_body("ok"))

    _patch_transport(monkeypatch, handler)

    await _adapter().generate("prompt only")

    assert captured["payload"]["messages"] == [{"role": "user", "content": "prompt only"}]


@pytest.mark.parametrize("status", [400, 401, 429, 500, 503])
async def test_http_error_raises_adapter_error(monkeypatch, status):
    _patch_transport(monkeypatch, lambda request: httpx.Response(status, json={"error": "boom"}))

    with pytest.raises(ModelAdapterError, match=f"lmstudio request failed: .*{status}") as raised:
        await _adapter().generate("prompt")
    assert isinstance(raised.value.__cause__, httpx.HTTPStatusError)


async def test_timeout_raises_adapter_error(monkeypatch):
    def handler(request: httpx.Request) -> httpx.Response:
        raise httpx.ReadTimeout("timed out", request=request)

    _patch_transport(monkeypatch, handler)

    with pytest.raises(ModelAdapterError, match="lmstudio request failed: timed out") as raised:
        await _adapter().generate("prompt")
    assert isinstance(raised.value.__cause__, httpx.TimeoutException)


async def test_connection_error_raises_adapter_error(monkeypatch):
    def handler(request: httpx.Request) -> httpx.Response:
        raise httpx.ConnectError("connection refused", request=request)

    _patch_transport(monkeypatch, handler)

    with pytest.raises(ModelAdapterError, match="lmstudio request failed: connection refused"):
        await _adapter().generate("prompt")


async def test_non_json_body_raises_adapter_error(monkeypatch):
    _patch_transport(monkeypatch, lambda request: httpx.Response(200, text="<html>not json</html>"))

    with pytest.raises(ModelAdapterError, match="lmstudio returned invalid JSON"):
        await _adapter().generate("prompt")


@pytest.mark.parametrize(
    "body",
    [
        {},
        {"choices": []},
        {"choices": [{}]},
        {"choices": [{"message": None}]},
        {"choices": None},
        [],
    ],
)
async def test_unexpected_shape_raises_adapter_error(monkeypatch, body):
    _patch_transport(monkeypatch, lambda request: httpx.Response(200, json=body))

    with pytest.raises(ModelAdapterError, match="Unexpected lmstudio response shape"):
        await _adapter().generate("prompt")


@pytest.mark.parametrize(
    ("content", "type_name"),
    [(None, "NoneType"), ([{"type": "text", "text": "x"}], "list"), (42, "int")],
)
async def test_non_string_content_raises_adapter_error(monkeypatch, content, type_name):
    _patch_transport(monkeypatch, lambda request: httpx.Response(200, json=_ok_body(content)))

    with pytest.raises(ModelAdapterError, match=f"Unexpected lmstudio content type: {type_name}"):
        await _adapter().generate("prompt")


@pytest.mark.parametrize("content", ["", "   ", "\n\t "])
async def test_empty_or_blank_content_raises_adapter_error(monkeypatch, content):
    _patch_transport(monkeypatch, lambda request: httpx.Response(200, json=_ok_body(content)))

    with pytest.raises(ModelAdapterError, match="lmstudio returned an empty report"):
        await _adapter().generate("prompt")


async def test_error_message_uses_adapter_name(monkeypatch):
    _patch_transport(monkeypatch, lambda request: httpx.Response(500))
    adapter = OpenAiCompatibleAdapter(name="hermes", base_url="http://hermes:8080", model="hermes", timeout_seconds=1)

    with pytest.raises(ModelAdapterError, match="^hermes request failed"):
        await adapter.generate("prompt")


async def test_error_message_does_not_echo_secrets_from_request_or_response(monkeypatch):
    """이 어댑터는 API 키를 받지 않는다. 대신 오류 메시지가 로그·API 응답으로 나가므로
    요청 본문(프롬프트)과 서버가 돌려준 본문·헤더가 메시지에 섞이지 않는지 확인한다."""
    secret = "sk-local-SECRET-0123456789"

    def handler(request: httpx.Request) -> httpx.Response:
        return httpx.Response(
            401,
            headers={"x-echoed-authorization": f"Bearer {secret}"},
            json={"error": {"message": f"invalid api key: {secret}"}},
        )

    _patch_transport(monkeypatch, handler)

    with pytest.raises(ModelAdapterError) as raised:
        await _adapter().generate(f"prompt with {secret}", system=f"system with {secret}")

    assert "401" in str(raised.value)
    assert secret not in str(raised.value)
