"""Adapter for OpenAI-compatible local servers (LM Studio, Hermes)."""

from typing import Any

from app.adapters.base import AdapterResult, ModelAdapter, ModelAdapterError
from app.adapters.http_report import post_for_report


class OpenAiCompatibleAdapter(ModelAdapter):
    def __init__(self, name: str, base_url: str, model: str, timeout_seconds: float):
        self.name = name
        self._base_url = base_url.rstrip("/")
        self._model = model
        self._timeout = timeout_seconds

    async def generate(self, prompt: str, system: str | None = None) -> AdapterResult:
        url = f"{self._base_url}/v1/chat/completions"
        messages = []
        if system:
            messages.append({"role": "system", "content": system})
        messages.append({"role": "user", "content": prompt})
        payload = {"model": self._model, "messages": messages}

        report, raw_response = await post_for_report(
            self.name, url, payload, self._extract_content, timeout=self._timeout
        )
        return AdapterResult(report=report, raw_response=raw_response, model=self._model)

    def _extract_content(self, body: Any) -> str:
        try:
            content = body["choices"][0]["message"]["content"]
        except (KeyError, IndexError, TypeError) as error:
            raise ModelAdapterError(f"Unexpected {self.name} response shape: {error}") from error

        if not isinstance(content, str):
            raise ModelAdapterError(f"Unexpected {self.name} content type: {type(content).__name__}")

        return content
