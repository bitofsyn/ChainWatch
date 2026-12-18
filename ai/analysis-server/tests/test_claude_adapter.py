"""ClaudeAdapter 테스트 — anthropic SDK 클라이언트를 가짜로 바꿔 실제 네트워크 없이 검증한다."""

import json

import anthropic
import httpx
import pytest
from anthropic.types import Message

from app.adapters import claude_adapter
from app.adapters.base import AdapterResult, ModelAdapterError
from app.adapters.claude_adapter import ClaudeAdapter
from app.config import Settings

API_KEY = "sk-ant-test-SECRET-0123456789"


def _settings(**overrides) -> Settings:
    values = {
        "anthropic_api_key": API_KEY,
        "claude_model": "claude-test-model",
        "claude_max_tokens": 1234,
        "http_timeout_seconds": 7.0,
    }
    return Settings(_env_file=None, **(values | overrides))


def _message(*blocks: dict, stop_reason: str = "end_turn", model: str = "claude-test-model-20260101") -> Message:
    """SDK의 실제 응답 타입으로 만든다(블록 종류별 속성·to_json 이 실제와 같게)."""
    return Message.model_validate(
        {
            "id": "msg_test",
            "type": "message",
            "role": "assistant",
            "model": model,
            "content": list(blocks),
            "stop_reason": stop_reason,
            "stop_sequence": None,
            "usage": {"input_tokens": 10, "output_tokens": 20},
        }
    )


def _text(text: str) -> dict:
    return {"type": "text", "text": text}


class FakeMessages:
    def __init__(self, outcome):
        self._outcome = outcome
        self.calls: list[dict] = []

    async def create(self, **kwargs):
        self.calls.append(kwargs)
        if isinstance(self._outcome, Exception):
            raise self._outcome
        return self._outcome


class FakeAnthropic:
    """AsyncAnthropic 대신 들어가 생성 인자와 요청 인자를 기록한다."""

    def __init__(self, outcome, **client_kwargs):
        self.client_kwargs = client_kwargs
        self.messages = FakeMessages(outcome)


def _adapter(monkeypatch, outcome, **settings_overrides) -> tuple[ClaudeAdapter, FakeAnthropic]:
    created: list[FakeAnthropic] = []

    def factory(**client_kwargs):
        created.append(FakeAnthropic(outcome, **client_kwargs))
        return created[-1]

    monkeypatch.setattr(claude_adapter, "AsyncAnthropic", factory)
    adapter = ClaudeAdapter(_settings(**settings_overrides))
    return adapter, created[0]


def _request() -> httpx.Request:
    # 실제 요청처럼 키가 헤더에 실려 있어도 오류 메시지로 새지 않는지 보려고 넣는다
    return httpx.Request("POST", "https://api.anthropic.com/v1/messages", headers={"x-api-key": API_KEY})


def _status_error(error_class, status: int, message: str) -> anthropic.APIStatusError:
    body = {"type": "error", "error": {"type": "api_error", "message": message}}
    response = httpx.Response(status, request=_request(), json=body)
    return error_class(f"Error code: {status} - {body}", response=response, body=body)


async def test_generate_sends_expected_request_and_maps_result(monkeypatch):
    message = _message(_text('  {"riskSummary": "테스트"}\n'))
    adapter, fake = _adapter(monkeypatch, message)

    result = await adapter.generate("user prompt", system="system prompt")

    assert fake.client_kwargs == {"timeout": 7.0, "api_key": API_KEY}
    assert fake.messages.calls == [
        {
            "model": "claude-test-model",
            "max_tokens": 1234,
            "thinking": {"type": "adaptive"},
            "messages": [{"role": "user", "content": "user prompt"}],
            "system": "system prompt",
        }
    ]
    assert result == AdapterResult(
        report='{"riskSummary": "테스트"}',
        raw_response=message.to_json(),
        # 요청한 별칭이 아니라 응답이 알려 준 실제 모델 ID를 남긴다
        model="claude-test-model-20260101",
    )
    assert json.loads(result.raw_response)["id"] == "msg_test"


@pytest.mark.parametrize("system", [None, ""])
async def test_generate_without_system_omits_system_field(monkeypatch, system):
    adapter, fake = _adapter(monkeypatch, _message(_text("ok")))

    await adapter.generate("prompt only", system=system)

    assert "system" not in fake.messages.calls[0]


async def test_without_configured_key_lets_sdk_read_its_own_env(monkeypatch):
    """키 설정이 비어 있으면 api_key 를 넘기지 않아 SDK가 ANTHROPIC_API_KEY 를 직접 읽게 둔다."""
    _, fake = _adapter(monkeypatch, _message(_text("ok")), anthropic_api_key="")

    assert fake.client_kwargs == {"timeout": 7.0}


async def test_generate_joins_text_blocks_and_skips_thinking(monkeypatch):
    message = _message(
        {"type": "thinking", "thinking": "내부 추론", "signature": "sig"},
        _text("앞부분 "),
        _text("뒷부분"),
    )
    adapter, _ = _adapter(monkeypatch, message)

    result = await adapter.generate("prompt")

    assert result.report == "앞부분 뒷부분"


@pytest.mark.parametrize(
    ("error_class", "status"),
    [
        (anthropic.BadRequestError, 400),
        (anthropic.AuthenticationError, 401),
        (anthropic.RateLimitError, 429),
        (anthropic.InternalServerError, 500),
    ],
)
async def test_http_error_raises_adapter_error(monkeypatch, error_class, status):
    error = _status_error(error_class, status, "boom")
    adapter, _ = _adapter(monkeypatch, error)

    with pytest.raises(ModelAdapterError, match=f"Claude request failed: Error code: {status}") as raised:
        await adapter.generate("prompt")
    assert raised.value.__cause__ is error


async def test_timeout_raises_adapter_error(monkeypatch):
    error = anthropic.APITimeoutError(request=_request())
    adapter, _ = _adapter(monkeypatch, error)

    with pytest.raises(ModelAdapterError, match="Claude request failed: Request timed out") as raised:
        await adapter.generate("prompt")
    assert raised.value.__cause__ is error


async def test_connection_error_raises_adapter_error(monkeypatch):
    adapter, _ = _adapter(monkeypatch, anthropic.APIConnectionError(request=_request()))

    with pytest.raises(ModelAdapterError, match="Claude request failed: Connection error"):
        await adapter.generate("prompt")


async def test_unexpected_exception_is_also_mapped(monkeypatch):
    """SDK 밖에서 난 예외도 ModelAdapterError 로 바뀌어야 서비스의 재시도·폴백이 동작한다."""
    adapter, _ = _adapter(monkeypatch, RuntimeError("event loop closed"))

    with pytest.raises(ModelAdapterError, match="Claude request failed: event loop closed"):
        await adapter.generate("prompt")


async def test_refusal_raises_adapter_error(monkeypatch):
    # 거절 응답은 글자가 들어 있어도 리포트로 쓰지 않는다
    adapter, _ = _adapter(monkeypatch, _message(_text("도와드릴 수 없습니다"), stop_reason="refusal"))

    with pytest.raises(ModelAdapterError, match="stop_reason=refusal"):
        await adapter.generate("prompt")


@pytest.mark.parametrize(
    "blocks",
    [
        [],
        [_text("")],
        [_text("   "), _text("\n\t")],
        [{"type": "thinking", "thinking": "생각만 하고 답이 없음", "signature": "sig"}],
    ],
)
async def test_empty_or_blank_output_raises_adapter_error(monkeypatch, blocks):
    adapter, _ = _adapter(monkeypatch, _message(*blocks))

    with pytest.raises(ModelAdapterError, match="Claude returned an empty report"):
        await adapter.generate("prompt")


@pytest.mark.parametrize(
    "error",
    [
        _status_error(anthropic.AuthenticationError, 401, "invalid x-api-key"),
        _status_error(anthropic.PermissionDeniedError, 403, "forbidden"),
        anthropic.APITimeoutError(request=_request()),
        anthropic.APIConnectionError(request=_request()),
    ],
    ids=["401", "403", "timeout", "connection"],
)
async def test_api_key_never_appears_in_error_message(monkeypatch, error):
    adapter, fake = _adapter(monkeypatch, error)

    with pytest.raises(ModelAdapterError) as raised:
        await adapter.generate("prompt")

    assert fake.client_kwargs["api_key"] == API_KEY
    assert API_KEY not in str(raised.value)
    assert API_KEY not in repr(raised.value)
