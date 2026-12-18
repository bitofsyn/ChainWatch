"""Gemini adapter using the Google Generative Language REST API."""

import logging
from typing import Any

from app.adapters.base import AdapterResult, ModelAdapter, ModelAdapterError
from app.adapters.http_report import RetryableModelError, post_for_report
from app.config import Settings
from app.constants import PROVIDER_GEMINI

logger = logging.getLogger(__name__)

# 같은 요청을 다른 모델로 보내면 해결될 수 있는 응답: 과부하·일시 장애·한도 초과·모델 미지원.
RETRY_NEXT_MODEL_STATUSES = {404, 429, 500, 502, 503, 504}


class GeminiAdapter(ModelAdapter):
    name = PROVIDER_GEMINI

    def __init__(self, settings: Settings):
        self._base_url = settings.gemini_base_url.rstrip("/")
        self._api_key = settings.gemini_api_key
        self._models = settings.gemini_models()
        self._timeout = settings.gemini_timeout_seconds

    async def generate(self, prompt: str, system: str | None = None) -> AdapterResult:
        payload: dict = {
            "contents": [{"parts": [{"text": prompt}]}],
            # 프롬프트 지시에만 의존하지 않고 API 레벨에서 JSON 출력을 강제한다.
            # (report_parser의 lenient 파싱은 안전망으로 유지)
            "generationConfig": {"responseMimeType": "application/json", "temperature": 0.2},
        }
        if system:
            payload["systemInstruction"] = {"parts": [{"text": system}]}

        last_error: ModelAdapterError | None = None
        for model in self._models:
            try:
                return await self._request(model, payload)
            except RetryableModelError as error:
                logger.warning("Gemini model %s unavailable (%s); trying next model", model, error.status)
                last_error = ModelAdapterError(f"Gemini request failed: {error.status} on {model}")
        raise last_error or ModelAdapterError("No Gemini model configured")

    async def _request(self, model: str, payload: dict) -> AdapterResult:
        report, raw_response = await post_for_report(
            "Gemini",
            f"{self._base_url}/v1beta/models/{model}:generateContent",
            payload,
            _extract_text,
            timeout=self._timeout,
            headers={"x-goog-api-key": self._api_key},
            retryable_statuses=RETRY_NEXT_MODEL_STATUSES,
        )
        return AdapterResult(report=report, raw_response=raw_response, model=model)


def _extract_text(body: Any) -> str:
    try:
        parts = body["candidates"][0]["content"]["parts"]
        return "".join(part.get("text", "") for part in parts)
    except (KeyError, IndexError, TypeError, AttributeError) as error:
        raise ModelAdapterError(f"Unexpected Gemini response shape: {error}") from error
