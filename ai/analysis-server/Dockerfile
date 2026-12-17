FROM python:3.15-slim

# 기반 이미지에 아직 들어가지 않은 OS 보안 패치를 적용한다. 이 층은 캐시되므로,
# 보안 점검(Trivy)이 OS 패키지 취약점을 찾으면 날짜를 바꿔 다시 받는다.
ARG OS_PATCH_DATE=2026-12-17
RUN echo "OS patches: $OS_PATCH_DATE" && apt-get update && apt-get upgrade -y \
    && rm -rf /var/lib/apt/lists/*

WORKDIR /app

COPY requirements.txt .
RUN pip install --no-cache-dir -r requirements.txt

COPY app ./app

RUN useradd --system --no-create-home --shell /usr/sbin/nologin chainwatch
USER chainwatch

EXPOSE 8000

HEALTHCHECK --interval=30s --timeout=5s --retries=3 \
  CMD python -c "import urllib.request; urllib.request.urlopen('http://localhost:8000/health')"

CMD ["uvicorn", "app.main:app", "--host", "0.0.0.0", "--port", "8000"]
