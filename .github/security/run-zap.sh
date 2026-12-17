#!/usr/bin/env bash
# ZAP 을 실행해 zap/<이름>.json 보고서를 만든다.
#   사용: ZAP_IMAGE=... run-zap.sh <이름> <ZAP 명령과 인자...>
# ZAP 이 가끔 보고서를 만들기 전에 끝나므로(종료 코드 3) 보고서가 없을 때만 최대 3번까지 실행한다.
# 보고서가 있으면 발견 건수와 관계없이 성공이다. 판정은 check-sarif.sh 가 한다.
# 공개 로그에 점검 결과가 남지 않도록, 실패했을 때만 결과 줄과 URL 을 뺀 ZAP 로그의 끝부분을 출력한다.
set -euo pipefail
name="$1"
shift
report="zap/$name.json"
log="zap/$name.log"

for attempt in 1 2 3; do
  status=0
  docker run --rm --network host -v "$PWD/zap:/zap/wrk" -e ZAP_AUTH_HEADER_VALUE "$ZAP_IMAGE" \
    "$@" -J "$name.json" > "$log" 2>&1 || status=$?
  echo "ZAP 종료 코드: $status ($attempt/3)"
  if [ -s "$report" ]; then exit 0; fi
  echo "::group::ZAP 로그 ($attempt/3)"
  grep -vE '^(PASS|INFO|WARN|FAIL|IGNORE)(-[A-Z]+)?:|^[[:space:]]+https?://' "$log" \
    | sed -E 's#https?://[^[:space:]]+#<url>#g' | tail -n 40 || true
  echo "::endgroup::"
done
echo "::error::ZAP 이 3번 모두 보고서를 만들지 못했습니다. 위 로그에서 원인을 확인하세요."
exit 1
