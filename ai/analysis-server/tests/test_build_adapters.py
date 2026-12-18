"""build_adapters 테스트 — 설정에 따라 어떤 어댑터가 등록되는지 확인한다."""

import pytest

from app.adapters import build_adapters
from app.adapters.claude_adapter import ClaudeAdapter
from app.adapters.gemini_adapter import GeminiAdapter
from app.adapters.mock_adapter import MockAdapter
from app.adapters.openai_compatible_adapter import OpenAiCompatibleAdapter
from app.config import Settings


@pytest.fixture(autouse=True)
def _no_ambient_anthropic_key(monkeypatch):
    # 개발자 셸에 키가 있어도 결과가 달라지지 않게 한다
    monkeypatch.delenv("ANTHROPIC_API_KEY", raising=False)


def _settings(**overrides) -> Settings:
    # 환경변수·.env 에 무엇이 있든 자격 증명은 여기서 준 값만 쓴다
    values = {"anthropic_api_key": "", "gemini_api_key": "", "lmstudio_base_url": "", "hermes_base_url": ""}
    return Settings(_env_file=None, **(values | overrides))


def test_only_mock_is_registered_without_credentials():
    adapters = build_adapters(_settings())

    assert list(adapters) == ["mock"]
    assert isinstance(adapters["mock"], MockAdapter)


def test_anthropic_key_in_settings_registers_claude():
    adapters = build_adapters(_settings(anthropic_api_key="sk-ant-test"))

    assert list(adapters) == ["claude", "mock"]
    assert isinstance(adapters["claude"], ClaudeAdapter)


def test_anthropic_key_in_plain_env_registers_claude(monkeypatch):
    """CHAINWATCH_AI_ 접두사 없이 SDK 표준 변수만 있어도 Claude 를 쓴다."""
    monkeypatch.setenv("ANTHROPIC_API_KEY", "sk-ant-from-env")

    adapters = build_adapters(_settings())

    assert list(adapters) == ["claude", "mock"]


def test_gemini_key_registers_gemini():
    adapters = build_adapters(_settings(gemini_api_key="test-gemini-key"))

    assert list(adapters) == ["gemini", "mock"]
    assert isinstance(adapters["gemini"], GeminiAdapter)


def test_lmstudio_url_registers_openai_compatible_adapter():
    adapters = build_adapters(
        _settings(lmstudio_base_url="http://lmstudio:1234/", lmstudio_model="qwen", http_timeout_seconds=12.5)
    )

    assert list(adapters) == ["lmstudio", "mock"]
    lmstudio = adapters["lmstudio"]
    assert isinstance(lmstudio, OpenAiCompatibleAdapter)
    assert (lmstudio.name, lmstudio._base_url, lmstudio._model, lmstudio._timeout) == (
        "lmstudio",
        "http://lmstudio:1234",
        "qwen",
        12.5,
    )


def test_hermes_url_registers_openai_compatible_adapter():
    adapters = build_adapters(
        _settings(hermes_base_url="http://hermes:8080", hermes_model="hermes-3", http_timeout_seconds=3.0)
    )

    assert list(adapters) == ["hermes", "mock"]
    hermes = adapters["hermes"]
    assert isinstance(hermes, OpenAiCompatibleAdapter)
    assert (hermes.name, hermes._base_url, hermes._model, hermes._timeout) == (
        "hermes",
        "http://hermes:8080",
        "hermes-3",
        3.0,
    )


def test_everything_configured_registers_all_under_their_provider_names():
    adapters = build_adapters(
        _settings(
            anthropic_api_key="sk-ant-test",
            gemini_api_key="test-gemini-key",
            lmstudio_base_url="http://lmstudio:1234",
            hermes_base_url="http://hermes:8080",
        )
    )

    assert list(adapters) == ["claude", "gemini", "lmstudio", "hermes", "mock"]
    # 서비스는 이름으로 어댑터를 찾으므로 등록 키와 어댑터 이름이 같아야 한다
    assert all(adapter.name == name for name, adapter in adapters.items())
    # 로컬 서버 둘은 같은 클래스지만 서로 다른 인스턴스·주소다
    assert adapters["lmstudio"]._base_url != adapters["hermes"]._base_url
