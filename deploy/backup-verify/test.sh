#!/usr/bin/env bash
# verify-chainwatch-backup.sh 를 실제 PostgreSQL 컨테이너로 시험한다(Linux, Docker 필요).
set -euo pipefail

HERE="$(cd "$(dirname "$0")" && pwd)"
WORK=$(mktemp -d)
export PROD_CONTAINER=cw-verify-test-prod CHECK_CONTAINER=cw-verify-test-check
export BACKUP_DIR="$WORK/backups" METRICS_FILE="$WORK/verify.prom" LOCK_FILE="$WORK/lock" MIN_FREE_GB=1
trap 'docker rm -f -v "$PROD_CONTAINER" "$CHECK_CONTAINER" >/dev/null 2>&1 || true; rm -rf "$WORK"' EXIT
mkdir "$BACKUP_DIR"
DUMP="$BACKUP_DIR/chainwatch-test.dump"

sql() { docker exec -i "$PROD_CONTAINER" psql -X -q -v ON_ERROR_STOP=1 -U app -d app; }
checksum() { sha256sum "$DUMP" > "$DUMP.sha256"; }
backup() { docker exec "$PROD_CONTAINER" pg_dump -U app -d app -Fc > "$DUMP"; checksum; }
metric() { awk -v name="$1" '$1 == name {print $2}' "$METRICS_FILE"; }

expect() { # expect <ok|fail> <출력에 있어야 할 문구> <설명>
  local output status=ok
  output=$("$HERE/verify-chainwatch-backup.sh" 2>&1) || status=fail
  if [ "$status" != "$1" ] || ! grep -qF "$2" <<< "$output"; then
    echo "✗ $3 (결과 $status)"; echo "$output"; exit 1
  fi
  [ "$(metric chainwatch_backup_verify_success)" = "$([ "$1" = ok ] && echo 1 || echo 0)" ] || { echo "✗ $3: 성공 지표가 다릅니다"; exit 1; }
  ! docker inspect "$CHECK_CONTAINER" >/dev/null 2>&1 || { echo "✗ $3: 복원용 컨테이너가 남았습니다"; exit 1; }
  echo "✓ $3"
}

docker run -d --name "$PROD_CONTAINER" -e POSTGRES_USER=app -e POSTGRES_DB=app -e POSTGRES_HOST_AUTH_METHOD=trust postgres:16-alpine >/dev/null
for _ in $(seq 1 60); do docker exec "$PROD_CONTAINER" pg_isready -q -h 127.0.0.1 -U app && break; sleep 1; done
sql <<'SQL'
create table transactions (id bigint primary key, collected_at timestamptz);
create table detection_events (id bigint primary key, transaction_id bigint references transactions);
create table event_activities (id bigint primary key);
create table user_accounts (id bigint primary key);
insert into transactions select n, now() - n * interval '1 second' from generate_series(1, 1000) n;
insert into detection_events select n, n from generate_series(1, 100) n;
insert into event_activities select generate_series(1, 100);
insert into user_accounts values (1), (2);
create schema demo;
create table demo.transactions (id bigint primary key);
SQL

expect fail "백업 파일이 없습니다" "백업이 없으면 실패"
backup
expect ok "성공" "정상 백업은 성공"
[ "$(metric 'chainwatch_backup_verify_rows{table="transactions"}')" = 1000 ] || { echo "✗ 행 수 지표"; exit 1; }
last_success=$(metric chainwatch_backup_verify_last_success_timestamp_seconds)

printf 'x' >> "$DUMP"
expect fail "체크섬이 다릅니다" "파일이 바뀌면 실패"
[ "$(metric chainwatch_backup_verify_last_success_timestamp_seconds)" = "$last_success" ] || { echo "✗ 실패해도 마지막 성공 시각은 남아야 합니다"; exit 1; }

backup; truncate -s "$(( $(stat -c %s "$DUMP") * 9 / 10 ))" "$DUMP"; checksum
expect fail "pg_restore" "잘린 백업은 체크섬이 맞아도 실패"

backup; touch -d '30 hours ago' "$DUMP"
expect fail "시간 전 것입니다" "오래된 백업은 실패"

backup; sql <<< "create table added_later (id bigint)"
expect fail "added_later" "테이블이 빠지면 실패"
sql <<< "drop table added_later"

sql <<< "insert into event_activities select generate_series(101, 300)"
expect fail "event_activities 행 수" "행이 크게 모자라면 실패"

sql <<< "update transactions set collected_at = collected_at - interval '2 hours'"
backup
sql <<< "update transactions set collected_at = collected_at + interval '2 hours'"
expect fail "뒤처져 있습니다" "옛 데이터가 담긴 백업은 실패"

sql <<< "update transactions set collected_at = collected_at - interval '3 days'"
backup
expect ok "성공" "수집이 멈춰 있어도 백업이 맞으면 성공"
echo "모두 통과"
