#!/usr/bin/env bash
# 최신 ChainWatch DB 백업을 임시 PostgreSQL 에 실제로 복원해 쓸 수 있는 백업인지 확인한다.
# 홈서버에서 systemd timer 가 백업(03:30) 뒤에 root 로 실행한다. 설치: install.sh
#
# 확인하는 것
#   1. 백업이 있고, 오래되지 않았고, 체크섬이 맞는가
#   2. pg_restore 가 오류 없이 끝나는가(기본 키·외래 키 등 제약 조건 포함)
#   3. 운영 DB 에 있는 테이블이 모두 있고, 주요 테이블의 행 수가 크게 모자라지 않는가
#   4. 백업 시점 직전의 거래까지 들어 있는가
#
# 운영 DB 에는 조회만 한다. 복원용 컨테이너는 네트워크 없이 띄우고 끝나면 볼륨까지 지운다.
# 결과는 node-exporter textfile 지표로 남기고, 알림은 Grafana 가 보낸다.
set -euo pipefail

BACKUP_DIR="${BACKUP_DIR:-/opt/home-server/backups/chainwatch-postgresql}"
PROD_CONTAINER="${PROD_CONTAINER:-chainwatch-postgres}"
CHECK_CONTAINER="${CHECK_CONTAINER:-chainwatch-restore-check}"
METRICS_FILE="${METRICS_FILE:-/var/lib/node_exporter/textfile/chainwatch_backup_verify.prom}"
LOCK_FILE="${LOCK_FILE:-/run/lock/chainwatch-backup-verify.lock}"
MAX_AGE_HOURS="${MAX_AGE_HOURS:-26}"
MIN_ROW_PERCENT="${MIN_ROW_PERCENT:-50}"   # 백업 뒤에도 운영 DB 는 바뀌므로 정확히 같을 수는 없다
MAX_LAG_SECONDS="${MAX_LAG_SECONDS:-600}"
MIN_FREE_GB="${MIN_FREE_GB:-10}"
KEY_TABLES=(transactions detection_events event_activities user_accounts)

success=0 restore_seconds=0 backup_bytes=0 backup_time=0 row_metrics=""

log() { echo "$*"; }
fail() { echo "실패: $*" >&2; exit 1; }

prod_sql() {
  docker exec "$PROD_CONTAINER" sh -c 'exec psql -X -v ON_ERROR_STOP=1 -At -U "$POSTGRES_USER" -d "$POSTGRES_DB" -c "$1"' _ "$1"
}
check_sql() {
  docker exec "$CHECK_CONTAINER" psql -X -v ON_ERROR_STOP=1 -At -U postgres -d restored -c "$1"
}

write_metrics() {
  local last_success now temporary
  now=$(date +%s)
  if [ "$success" = 1 ]; then
    last_success=$now
  else
    last_success=$(awk '$1 == "chainwatch_backup_verify_last_success_timestamp_seconds" {print $2}' "$METRICS_FILE" 2>/dev/null || true)
  fi
  temporary=$(mktemp "$METRICS_FILE.XXXXXX")
  {
    echo "# HELP chainwatch_backup_verify_success 마지막 복원 검증 결과(1 성공, 0 실패)"
    echo "# TYPE chainwatch_backup_verify_success gauge"
    echo "chainwatch_backup_verify_success $success"
    echo "# TYPE chainwatch_backup_verify_last_run_timestamp_seconds gauge"
    echo "chainwatch_backup_verify_last_run_timestamp_seconds $now"
    echo "# TYPE chainwatch_backup_verify_last_success_timestamp_seconds gauge"
    echo "chainwatch_backup_verify_last_success_timestamp_seconds ${last_success:-0}"
    echo "# TYPE chainwatch_backup_verify_restore_seconds gauge"
    echo "chainwatch_backup_verify_restore_seconds $restore_seconds"
    echo "# TYPE chainwatch_backup_size_bytes gauge"
    echo "chainwatch_backup_size_bytes $backup_bytes"
    echo "# TYPE chainwatch_backup_timestamp_seconds gauge"
    echo "chainwatch_backup_timestamp_seconds $backup_time"
    echo "# TYPE chainwatch_backup_verify_rows gauge"
    printf '%s' "$row_metrics"
  } > "$temporary"
  # node-exporter 는 root 가 아니므로 읽을 수 있게 둔다. 지표에는 건수와 시각만 있다.
  chmod 644 "$temporary"
  mv -f "$temporary" "$METRICS_FILE"
}

finish() {
  local status=$?
  docker rm -f -v "$CHECK_CONTAINER" >/dev/null 2>&1 || true
  [ "$status" = 0 ] && success=1
  write_metrics || status=1
  exit "$status"
}

exec 9> "$LOCK_FILE"
flock -n 9 || { echo "이미 실행 중입니다" >&2; exit 1; }
trap finish EXIT

# 1. 백업 파일
backup=$(find "$BACKUP_DIR" -maxdepth 1 -type f -name 'chainwatch-*.dump' -printf '%T@ %p\n' | sort -n | tail -n 1 | cut -d' ' -f2-)
[ -n "$backup" ] || fail "백업 파일이 없습니다"
backup_time=$(stat -c %Y "$backup")
backup_bytes=$(stat -c %s "$backup")
age_hours=$(( ($(date +%s) - backup_time) / 3600 ))
log "백업: $(basename "$backup") ($((backup_bytes / 1048576))MB, ${age_hours}시간 전)"
[ "$age_hours" -lt "$MAX_AGE_HOURS" ] || fail "백업이 ${age_hours}시간 전 것입니다(기준 ${MAX_AGE_HOURS}시간)"
[ -f "$backup.sha256" ] || fail "체크섬 파일이 없습니다"
[ "$(sha256sum < "$backup" | cut -d' ' -f1)" = "$(awk 'NR == 1 {print $1}' "$backup.sha256")" ] || fail "체크섬이 다릅니다"

free_gb=$(( $(df -Pk "$BACKUP_DIR" | awk 'NR == 2 {print $4}') / 1048576 ))
[ "$free_gb" -ge "$MIN_FREE_GB" ] || fail "디스크 여유가 ${free_gb}GB 라 복원하지 않습니다(기준 ${MIN_FREE_GB}GB)"

# 2. 복원. 운영과 같은 이미지를 써서 버전 차이로 인한 오류를 막는다.
image=$(docker inspect "$PROD_CONTAINER" --format '{{.Image}}') || fail "운영 DB 컨테이너가 없습니다"
docker rm -f -v "$CHECK_CONTAINER" >/dev/null 2>&1 || true
docker run -d --name "$CHECK_CONTAINER" --network none --memory 512m --cpus 1 \
  -e POSTGRES_HOST_AUTH_METHOD=trust -e POSTGRES_DB=restored "$image" \
  -c fsync=off -c full_page_writes=off >/dev/null
ready=0
for _ in $(seq 1 60); do
  # 초기화 중인 임시 서버는 TCP 를 열지 않으므로 127.0.0.1 로 확인한다.
  if docker exec "$CHECK_CONTAINER" pg_isready -q -h 127.0.0.1 -U postgres; then ready=1; break; fi
  sleep 1
done
[ "$ready" = 1 ] || fail "복원용 PostgreSQL 이 시작되지 않았습니다"

started=$(date +%s)
docker exec -i "$CHECK_CONTAINER" pg_restore -U postgres -d restored --no-owner --no-privileges --exit-on-error < "$backup" \
  || fail "pg_restore 가 오류로 끝났습니다"
restore_seconds=$(( $(date +%s) - started ))
log "복원: ${restore_seconds}초"

# 3. 테이블과 행 수
tables_sql="select tablename from pg_tables where schemaname = 'public' order by 1"
prod_tables=$(prod_sql "$tables_sql") || fail "운영 DB 를 조회하지 못했습니다"
missing=$(comm -23 <(LC_ALL=C sort <<< "$prod_tables") <(check_sql "$tables_sql" | LC_ALL=C sort))
[ -z "$missing" ] || fail "복원본에 없는 테이블: $(tr '\n' ' ' <<< "$missing")"

for table in "${KEY_TABLES[@]}"; do
  expected=$(prod_sql "select count(*) from public.$table") || fail "운영 DB 의 $table 을 조회하지 못했습니다"
  restored=$(check_sql "select count(*) from public.$table") || fail "복원본의 $table 을 조회하지 못했습니다"
  row_metrics+="chainwatch_backup_verify_rows{table=\"$table\"} $restored"$'\n'
  log "$table: 복원 $restored / 운영 $expected"
  [ $((restored * 100)) -ge $((expected * MIN_ROW_PERCENT)) ] || fail "$table 행 수가 운영의 ${MIN_ROW_PERCENT}% 보다 적습니다"
done

# 4. 최신 거래. 수집이 꺼져 있던 경우를 실패로 보지 않도록 운영 DB 의 같은 시점과 비교한다.
expected=$(prod_sql "select coalesce(floor(extract(epoch from max(collected_at))), 0)::bigint from public.transactions where collected_at <= to_timestamp($backup_time)") \
  || fail "운영 DB 의 최신 거래를 조회하지 못했습니다"
restored=$(check_sql "select coalesce(floor(extract(epoch from max(collected_at))), 0)::bigint from public.transactions") \
  || fail "복원본의 최신 거래를 조회하지 못했습니다"
[ $((expected - restored)) -le "$MAX_LAG_SECONDS" ] || fail "복원본의 최신 거래가 백업 시점보다 $((expected - restored))초 뒤처져 있습니다"

log "성공: 복원할 수 있는 백업입니다"
