#!/usr/bin/env bash
# 홈서버(chainwatch-home) 배포. GitHub Actions self-hosted runner(home-server)에서 CD 가 실행하며, 서버에서 직접 실행해도 된다.
#   사용: deploy/deploy-home-server.sh <커밋 SHA 40자>
# CD 가 GHCR 에 게시한 backend·frontend·ai-analysis 이미지를 받아 compose.yml 의 이미지만 바꾸고 컨테이너를 교체한다(archiver 는 compose.yml 에 있을 때만).
# PostgreSQL·Kafka·Redis 는 설정이 그대로라 재생성되지 않는다. 헬스 체크에 실패하면 이전 compose.yml 로 되돌린다.
# 공개 저장소의 Actions 로그로 남으므로 env·컨테이너 로그는 출력하지 않는다.
set -euo pipefail

SHA="${1:?배포할 커밋 SHA 가 필요합니다}"
[[ "$SHA" =~ ^[0-9a-f]{40}$ ]] || { echo "40자 커밋 SHA 가 아닙니다: $SHA"; exit 2; }

DEPLOY_DIR="${CHAINWATCH_DEPLOY_DIR:-/opt/home-server/chainwatch-deploy}"
REGISTRY="${CHAINWATCH_REGISTRY:-ghcr.io/bitofsyn}"
BACKEND_HEALTH="${CHAINWATCH_BACKEND_HEALTH:-http://127.0.0.1:18080/api/health}"
FRONTEND_HEALTH="${CHAINWATCH_FRONTEND_HEALTH:-http://127.0.0.1:8088/api/health}"
COMPOSE_FILE="$DEPLOY_DIR/compose.yml"
SERVICES=(ai-analysis backend frontend)
compose() { docker compose -f "$COMPOSE_FILE" "$@"; }

image_of() { grep -oE "image: \S*chainwatch-(home-)?$1:\S+" "$COMPOSE_FILE" | sed 's/^image: //'; }

# 거래 보관(archiver)은 선택 서비스다. compose.yml 에 있을 때만 함께 교체한다.
if [ -n "$(image_of archiver)" ]; then SERVICES+=(archiver); fi

is_up() { curl -fs -m 5 "$1" | grep -q '"status":"UP"'; }

wait_healthy() {
  sleep 10
  for _ in $(seq 1 36); do
    is_up "$BACKEND_HEALTH" && is_up "$FRONTEND_HEALTH" && return 0
    sleep 5
  done
  return 1
}

for s in "${SERVICES[@]}"; do
  [ -n "$(image_of "$s")" ] || { echo "compose.yml 에서 $s 이미지를 찾지 못했습니다"; exit 1; }
  echo "$s: $(image_of "$s") → $REGISTRY/chainwatch-$s:${SHA:0:7}…"
done

if [ "$(image_of backend)" = "$REGISTRY/chainwatch-backend:$SHA" ] \
   && [ "$(image_of frontend)" = "$REGISTRY/chainwatch-frontend:$SHA" ] \
   && [ "$(image_of ai-analysis)" = "$REGISTRY/chainwatch-ai-analysis:$SHA" ] \
   && { [[ " ${SERVICES[*]} " != *" archiver "* ]] || [ "$(image_of archiver)" = "$REGISTRY/chainwatch-archiver:$SHA" ]; } \
   && is_up "$BACKEND_HEALTH" && is_up "$FRONTEND_HEALTH"; then
  echo "이미 ${SHA:0:7} 가 배포되어 정상 동작 중입니다"
  exit 0
fi

# 교체하면 사라지는 정보이므로 미리 남긴다: 배포와 무관하게 재시작된 적이 있는지, 메모리 부족으로 죽었는지.
docker inspect chainwatch-backend \
  --format '교체 전 backend: 시작 {{.State.StartedAt}}, 재시작 {{.RestartCount}}회, OOM {{.State.OOMKilled}}' 2>/dev/null || true

for s in "${SERVICES[@]}"; do docker pull -q "$REGISTRY/chainwatch-$s:$SHA" >/dev/null; done

BACKUP="$COMPOSE_FILE.before-${SHA:0:7}"
cp -p "$COMPOSE_FILE" "$BACKUP"
for s in "${SERVICES[@]}"; do
  sed -i -E "s#image: \S*chainwatch-(home-)?$s:\S+#image: $REGISTRY/chainwatch-$s:$SHA#" "$COMPOSE_FILE"
  [ "$(image_of "$s")" = "$REGISTRY/chainwatch-$s:$SHA" ] || { cp -p "$BACKUP" "$COMPOSE_FILE"; echo "$s 이미지 교체 실패"; exit 1; }
done
compose config --quiet

compose up -d --no-build "${SERVICES[@]}"

if wait_healthy; then
  echo "배포 완료: ${SHA:0:7}"
  # 스키마 마이그레이션이 어디까지 적용됐는지 남긴다(버전·설명·성공 여부뿐이라 공개 로그에 남겨도 된다). 실패해도 배포는 성공이다.
  echo "적용된 마이그레이션:"
  docker exec chainwatch-postgres sh -c 'psql -U "$POSTGRES_USER" -d "$POSTGRES_DB" -Atc \
    "select version, description, success from flyway_schema_history order by installed_rank"' 2>/dev/null \
    | sed 's/^/  /' || echo "  확인하지 못했습니다"
else
  echo "헬스 체크 실패, 이전 compose.yml 로 되돌립니다 (원인은 홈서버에서 docker logs chainwatch-backend 로 확인)"
  cp -p "$COMPOSE_FILE" "$COMPOSE_FILE.failed-${SHA:0:7}"
  cp -p "$BACKUP" "$COMPOSE_FILE"
  compose up -d --no-build "${SERVICES[@]}"
  wait_healthy && echo "되돌리기 완료" || echo "되돌린 버전도 응답하지 않습니다. 서버를 직접 확인해야 합니다"
  exit 1
fi

# 서비스별 이미지는 지금 것 포함 최근 3개, compose.yml 백업은 최근 5개만 남긴다.
for s in "${SERVICES[@]}"; do
  docker image ls "$REGISTRY/chainwatch-$s" --format '{{.Repository}}:{{.Tag}}' | grep -v ":$SHA\$" | tail -n +3 \
    | xargs -r docker image rm >/dev/null 2>&1 || true
done
ls -1t "$COMPOSE_FILE".before-* 2>/dev/null | tail -n +6 | xargs -r rm -f || true
