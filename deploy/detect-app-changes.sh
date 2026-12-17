#!/usr/bin/env bash
# 마지막으로 배포된 커밋과 비교해 배포가 필요한지 판정한다. CD 의 첫 job 이 실행한다.
#   사용: deploy/detect-app-changes.sh <배포할 커밋> [기준 커밋]
# 표준 출력에 deploy=true 또는 deploy=false 한 줄만 쓰고, 이유는 표준 오류로 남긴다.
# 기준 커밋을 생략하면 GitHub API 로 CD 실행 기록에서 찾는다(gh, GH_TOKEN, GITHUB_REPOSITORY, GITHUB_RUN_ID 필요).
# 판정할 수 없으면 배포한다. 아래 목록에 없는 파일이 하나라도 바뀌어도 배포한다.
set -euo pipefail

# 바뀌어도 배포하지 않는 파일. cd.yml 은 일부러 넣지 않았다.
IGNORED='^(docs/|infra/|load-tests/|README\.md$|\.gitignore$|docker-compose(\.prod)?\.yml$|\.trivyignore\.yaml$|\.github/(security/|dependabot\.yml$)|\.github/workflows/(ci|uptime|security|security-zap)\.yml$)'

decide() { echo "$2" >&2; echo "deploy=$1"; exit 0; }

HEAD_SHA="${1:?배포할 커밋이 필요합니다}"
BASE_SHA="${2:-}"

if [ -z "$BASE_SHA" ]; then
  # 건너뛴 실행(skipped)을 뺀 가장 최근 CD 실행을 본다. 예전 실행을 다시 돌린 경우도 있어 시작 시각으로 고른다.
  # 배포를 생략하고 성공한 실행도 기준이 된다. 그 커밋은 배포된 커밋과 앱 파일이 같기 때문이다.
  # workflow_run 실행의 head_sha 는 배포한 커밋이 아니라 실행 당시 main 의 끝이므로, cd.yml 의 run-name 에 적힌 SHA 를 쓴다.
  last=$(gh api "repos/${GITHUB_REPOSITORY}/actions/workflows/cd.yml/runs?status=completed&per_page=100" --jq "
    [.workflow_runs[] | select(.conclusion != \"skipped\" and .id != ${GITHUB_RUN_ID:-0})]
    | max_by(.run_started_at) // empty
    | [.conclusion, .head_branch, .display_title] | join(\" \")") \
    || decide true "CD 실행 기록을 읽지 못해 배포합니다"
  # 실패·취소된 실행은 일부만 배포했을 수 있고, main 이 아닌 수동 실행은 홈서버를 빼고 배포한다.
  [[ "$last" =~ ^success\ main\ CD\ ([0-9a-f]{40})$ ]] \
    || decide true "직전 CD 실행에서 배포된 커밋을 확인할 수 없어 배포합니다 (${last:-기록 없음})"
  BASE_SHA="${BASH_REMATCH[1]}"
fi

# 이름이 바뀐 파일은 원래 경로도 보도록 --no-renames 를 쓴다.
changed=$(git -c core.quotePath=false diff --name-only --no-renames "$BASE_SHA" "$HEAD_SHA" --) \
  || decide true "기준 커밋 $BASE_SHA 과 비교하지 못해 배포합니다"

app_files=$(grep -vE "$IGNORED" <<< "$changed" || true)
if [ -n "$app_files" ]; then
  decide true "${BASE_SHA:0:7} 이후 배포가 필요한 변경이 있습니다:
$app_files"
fi
decide false "${BASE_SHA:0:7} 이후 앱에 영향을 주는 변경이 없어 배포하지 않습니다"
