FROM python:3.12-slim

# 기반 이미지에 아직 들어가지 않은 OS 보안 패치를 적용한다. 이 층은 캐시되므로,
# 보안 점검(Trivy)이 OS 패키지 취약점을 찾으면 날짜를 바꿔 다시 받는다.
ARG OS_PATCH_DATE=2026-12-17
RUN echo "OS patches: $OS_PATCH_DATE" && apt-get update && apt-get upgrade -y \
    && rm -rf /var/lib/apt/lists/*

WORKDIR /app

COPY requirements.txt .
# requirements.txt 는 pip-compile 이 만든 잠금 파일이다. 해시가 맞지 않는 패키지는 설치하지 않는다.
RUN pip install --no-cache-dir --require-hashes -r requirements.txt

COPY app ./app

# 이름 있는 볼륨은 처음 만들 때 이 디렉터리의 소유자를 물려받는다.
RUN useradd --system --no-create-home --shell /usr/sbin/nologin chainwatch \
    && mkdir -p /data && chown chainwatch /data
USER chainwatch
VOLUME /data

HEALTHCHECK --interval=30s --timeout=5s --retries=3 --start-period=60s \
  CMD python -c "import os,sys,time; sys.exit(time.time() - os.path.getmtime('/tmp/archiver-heartbeat') > 180)"

CMD ["python", "-m", "app.main"]
