"""HTTP JSON API로 리포트를 받아 오는 어댑터들이 함께 쓰는 요청 함수."""

import json
from collections.abc import Callable, Collection
from typing import Any

import httpx

from app.adapters.base import ModelAdapterError


class RetryableModelError(Exception):
    """같은 요청을 다른 모델로 보내면 풀릴 수 있는 실패. 호출한 어댑터가 받아서 다음 모델로 넘어간다."""

    def __init__(self, status: int | str):
        super().__init__(f"HTTP {status}")
        self.status = status


async def post_for_report(
    label: str,
    url: str,
    payload: dict,
    extract: Callable[[Any], str],
    *,
    timeout: float,
    headers: dict[str, str] | None = None,
    retryable_statuses: Collection[int] | None = None,
) -> tuple[str, str]:
    """JSON을 POST하고 (리포트, 원본 응답 JSON 문자열)을 돌려준다.

    응답 본문에서 리포트 글자를 꺼내는 방법만 제공자마다 달라 `extract` 로 받는다.
    실패는 모두 ModelAdapterError 로 바꾼다. 오류 메시지에는 `label` 과 httpx 가 주는
    상태·URL만 들어가고 요청 헤더·응답 본문은 넣지 않는다(키가 로그로 새지 않게).

    `retryable_statuses` 를 주면 그 상태 코드와 시간 초과는 RetryableModelError 로 알린다.
    """
    try:
        async with httpx.AsyncClient(timeout=timeout) as client:
            response = await client.post(url, json=payload, headers=headers)
            if retryable_statuses is not None and response.status_code in retryable_statuses:
                raise RetryableModelError(response.status_code)
            response.raise_for_status()
            body = response.json()
    except httpx.TimeoutException as error:
        if retryable_statuses is not None:
            raise RetryableModelError("timeout") from error
        raise ModelAdapterError(f"{label} request failed: {error}") from error
    except httpx.HTTPError as error:
        raise ModelAdapterError(f"{label} request failed: {error}") from error
    except ValueError as error:
        raise ModelAdapterError(f"{label} returned invalid JSON: {error}") from error

    report = extract(body).strip()
    if not report:
        raise ModelAdapterError(f"{label} returned an empty report")

    return report, json.dumps(body, ensure_ascii=False)
