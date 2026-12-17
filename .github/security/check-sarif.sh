#!/usr/bin/env bash
# SARIF 결과가 한 건이라도 있으면 실패한다. 공개 로그에는 건수만 남긴다.
set -euo pipefail
count=$(jq '[.runs[].results[]?] | length' "$1")
echo "발견: ${count}건" | tee -a "$GITHUB_STEP_SUMMARY"
if [ "$count" -gt 0 ]; then
  echo "::error::보안 점검에서 ${count}건이 나왔습니다. 상세 내용은 Security → Code scanning 에서 확인하세요."
  exit 1
fi
