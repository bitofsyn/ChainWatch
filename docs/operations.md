# 실행·설정·테스트

## CI 결과 확인

Actions에서 확인하려는 커밋 SHA의 CI 실행을 엽니다. 백엔드 기본 테스트와 PostgreSQL·Redis 테스트가 별도 작업이므로, 운영 DB나 캐시 관련 변경은 두 작업의 결과를 함께 확인합니다.

## 로컬 실행

Docker Desktop이 필요합니다. PostgreSQL, Redis, Kafka, AI 분석 서버, 백엔드, 프런트엔드가 함께 기동됩니다.

```bash
docker compose --profile app up --build -d
```

| 서비스 | 주소 |
|---|---|
| Web UI | http://127.0.0.1:8088 |
| Backend API | http://127.0.0.1:18080 |
| Swagger UI | http://127.0.0.1:18080/swagger-ui.html |

Grafana(3000)·Prometheus(9090)·Kafka UI(8081)는 `--profile monitoring`을 추가하면 함께 실행됩니다. 종료는 `docker compose --profile app down`이며 데이터 볼륨은 보존됩니다.

홈서버처럼 이미 떠 있는 Grafana에는 `infra/monitoring/grafana/import/chainwatch-home-server.json`을 Dashboards → New → Import로 올리고 Prometheus 데이터 소스를 고릅니다.

## 환경 설정

비밀값은 커밋하지 않고 환경변수로 주입합니다.

| 변수 | 설명 | 기본 상태 |
|---|---|---|
| `CHAINWATCH_COLLECTOR_ENABLED` | 자동 블록 수집 활성화 | `false` |
| `CHAINWATCH_COLLECTOR_MAX_LAG_BLOCKS` | 수집이 이 블록 수보다 더 밀리면 밀린 구간을 건너뛰고 최신 블록부터 수집 (`0`이면 건너뛰지 않음) | `100` |
| `CHAINWATCH_COLLECTOR_PROVIDER` | `rpc` 또는 `etherscan` 선택 | `rpc` |
| `CHAINWATCH_ETHERSCAN_API_KEY` | Etherscan API 키 | 미설정 |
| `CHAINWATCH_KAFKA_ENABLED` / `CHAINWATCH_REDIS_ENABLED` | Kafka·Redis 사용. 둘 다 끄면 단독 실행하고 최신 피드는 DB에서 읽음 | `true` |
| `CHAINWATCH_DETECTION_MODE` | `sync`(수집 요청 안에서 탐지) 또는 `kafka`(Kafka 소비자가 탐지) | 앱 `sync`, docker compose `kafka` |
| `CHAINWATCH_NOTIFICATION_DEDUP_STORE` | 알림 중복 억제 저장소. Redis가 없으면 `memory` | `redis` |
| `CHAINWATCH_AI_ENABLED` | AI 분석 연동 활성화 | `false` |
| `CHAINWATCH_AI_BASE_URL` | AI 분석 서버 주소 | 미설정 (docker compose는 `http://ai-analysis:8000`) |
| `CHAINWATCH_AI_API_TOKEN` | AI 서버와 공유하는 토큰. AI 서버를 공개 주소로 띄울 때 양쪽에 같은 값 설정 | 미설정 |
| `CHAINWATCH_AI_WORKER_ENABLED` | 아직 분석되지 않은 미종결 고위험 이벤트를 자동 분석하는 워커. 위험 점수가 높은 순, 같은 점수면 최신순으로 고르며 AI 연동이 켜졌을 때만 동작 | `true` |
| `CHAINWATCH_AI_WORKER_POLL_INTERVAL_MS` / `CHAINWATCH_AI_WORKER_BATCH_SIZE` | 자동 분석 주기와 한 번에 분석할 건수. 제공자의 무료 한도에 맞춰 조절 | `30000` / `3` |
| `ANTHROPIC_API_KEY` / `GEMINI_API_KEY` | AI 제공자 인증 키. docker compose가 AI 서버에 전달 | 미설정 |
| `CHAINWATCH_JWT_ENABLED` | JWT 인증 활성화 (외부 공개 시 필수) | `false` |
| `CHAINWATCH_JWT_SECRET` / `CHAINWATCH_PASSWORD_PEPPER` | 인증 비밀값 | 개발용 기본값 |
| `CHAINWATCH_ADMIN_USERNAME` / `CHAINWATCH_ADMIN_PASSWORD` | 최초 관리자 계정. JWT 인증이 켜진 상태에서 비밀번호가 개발 기본값이면 계정을 만들지 않음 | 개발용 기본값(`admin` / `chainwatch`) |
| `CHAINWATCH_ANALYST_PASSWORD` | 최초 분석가 계정(`analyst`) 비밀번호. 관리자 계정과 같은 규칙 | 개발용 기본값(`chainwatch`) |
| `CHAINWATCH_METRICS_SCRAPE_TOKEN` | JWT를 켠 환경에서 Prometheus가 `/actuator/prometheus`를 수집할 때 보내는 Bearer 토큰(`authorization.credentials_file`). 비우면 지표는 `ADMIN`만 볼 수 있다. `/actuator/health`를 뺀 나머지 actuator 경로와 Swagger·API 문서도 `ADMIN` 전용이며, JWT를 끈 로컬 개발에서는 모두 열려 있다 | (없음) |
| `CHAINWATCH_DEMO_LOGIN_ENABLED` | 로그인 화면의 둘러보기(비밀번호 없는 조회자·분석가 데모 세션) 허용 | `false` |
| `CHAINWATCH_LOGIN_MAX_FAILURES_PER_ACCOUNT_IP` / `CHAINWATCH_LOGIN_MAX_FAILURES_PER_IP` / `CHAINWATCH_LOGIN_RATE_LIMIT_WINDOW` | 로그인 실패 제한: 같은 IP에서 같은 계정으로, 같은 IP 전체에서, 첫 실패부터 이 기간 안에 허용하는 횟수 | `5` / `30` / `15m` |
| `CHAINWATCH_LOGIN_MAX_DEMO_SESSIONS_PER_IP` | 같은 IP에서 위 기간 안에 발급하는 둘러보기 세션 수. 넘으면 429 | `20` |
| `CHAINWATCH_CASEWORK_RESTRICT_ANALYSTS` | `true`면 분석가는 미배정이거나 자신에게 배정된 이벤트만 상태·담당자를 바꿀 수 있다. 관리자는 제한 없음 | `false` |
| `CHAINWATCH_FLYWAY_ENABLED` | 스키마 마이그레이션(Flyway) 사용. PostgreSQL 구성에서 켠다. `local` 프로파일(compose)은 기본 `true` | `false` |
| `CHAINWATCH_PROXY_SECRET` | 프런트엔드 Worker의 `PROXY_SECRET`과 같은 값. 설정하면 Worker가 전달한 방문자 IP를 로그인 제한과 감사 로그에 사용([배포 가이드](deployment.md#방문자-ip-전달)) | (없음) |
| `CHAINWATCH_EVENT_TRIAGE_ENABLED` / `CHAINWATCH_EVENT_EXPIRY_ENABLED` | 중간·낮은 위험도 이벤트 자동 정리(아래 분석가 업무 흐름 참고) | `true` |
| `CHAINWATCH_TRANSACTION_RETENTION_ENABLED` | 오래된 거래 자동 정리. 탐지 이벤트에 연결된 거래는 지우지 않음 | `false` |
| `CHAINWATCH_TRANSACTION_RETENTION_MAX_AGE_DAYS` / `CHAINWATCH_TRANSACTION_RETENTION_MAX_ROWS` | 정리 기준: 수집한 지 이 일수가 지난 거래, 또는 최근 이 건수 밖으로 밀려난 거래(`0`이면 그 기준은 쓰지 않음) | `7` / `0` |

최초 계정은 사용자 테이블이 비어 있을 때 한 번만 만들어집니다. 자동 수집, 웹훅 알림, 최소 알림 위험 점수는 **운영 설정 → 수집·알림**에서 재시작 없이 변경할 수 있고 변경 내역은 감사 로그에 남습니다. 화면에서 입력하는 웹훅은 Slack(`hooks.slack.com`)과 Discord(`discord.com`) 주소만 받습니다.

### 로그인 시도 제한

- 실패가 한도를 넘으면 `429`와 `Retry-After`를 돌려주고, 첫 실패부터 15분이 지나면 자동으로 풀립니다. 로그인에 성공하면 그 계정+IP의 횟수는 바로 지워집니다.
- 계정만으로는 잠그지 않습니다. 다른 IP에서 실패를 반복해도 계정 주인의 로그인은 막히지 않습니다. IPv6는 `/64` 단위로 묶습니다.
- 횟수는 Redis에 두고, Redis를 쓰지 않거나 응답이 없으면 백엔드 메모리에서 셉니다.
- 한도를 처음 넘으면 감사 로그에 `LOGIN_RATE_LIMITED`가 남습니다. 거절한 전체 횟수는 `chainwatch_auth_login_rate_limited_total` 지표로 봅니다.

### 비밀번호 초기화 요청 처리

1. 사용자는 로그인 화면에서 **비밀번호를 잊으셨나요?**를 눌러 아이디를 제출하고, 관리자에게 별도 채널로 본인 확인을 요청합니다. 접수 안내는 계정 존재 여부와 관계없이 동일합니다.
2. 관리자는 **운영 설정 → 사용자 관리 → 비밀번호 초기화 요청**에서 대기 요청과 만료 시각을 확인합니다. 사전에 등록된 연락 수단으로 본인을 확인한 후 **본인 확인 후 승인**을 선택합니다. 본인 확인이 실패하면 **거절**을 선택하고 필요한 경우 메모를 남깁니다.
3. 승인 직후 한 번 표시되는 임시 비밀번호를 확인된 안전한 채널로 전달합니다. 요청 메모나 로그에 비밀번호를 남기지 않습니다. 승인 응답을 잃었다면 목록에서 처리 상태를 확인한 뒤 사용자 관리 화면의 계정 초기화로 새 임시 비밀번호를 발급합니다.
4. 사용자는 임시 비밀번호로 로그인한 뒤 새 비밀번호를 설정합니다. 비밀번호 변경이 끝나기 전에는 업무 화면이 차단됩니다. 변경이 끝나면 새 비밀번호로 다시 로그인합니다.

승인·거절 기록은 감사 로그에서 확인할 수 있습니다. API 계약은 [비밀번호 초기화 요청](api.md#비밀번호-초기화-요청)을 참고하세요.

### 관리자 비밀번호 복구 CLI

로그인 가능한 관리자가 없을 때만 서버의 대화형 터미널에서 일회성 복구 CLI를 실행합니다. 이 기능은
`admin-recovery` 프로필과 명시적 활성화 플래그가 모두 없으면 실행되지 않으며 HTTP 엔드포인트를 열지 않습니다.
비밀번호는 명령어 인자나 환경변수로 전달하지 않고 TTY의 숨김 입력으로 두 번 입력합니다.

홈서버에서는 `/opt/home-server/chainwatch-deploy/`에서 아래 명령의 `docker-compose.prod.yml`을 `compose.yml`로 바꾸고 `-p chainwatch-home`을 지정합니다. 저장소의 운영 Compose를 쓰는 서버에서는 아래 명령을 사용합니다.

```bash
docker compose -f docker-compose.prod.yml run --rm --no-deps \
  -e SPRING_PROFILES_ACTIVE=local,admin-recovery \
  -e CHAINWATCH_ADMIN_RECOVERY_ENABLED=true \
  -e SPRING_MAIN_WEB_APPLICATION_TYPE=none \
  -e CHAINWATCH_KAFKA_ENABLED=false \
  -e SPRING_KAFKA_ADMIN_AUTO_CREATE=false \
  -e SPRING_KAFKA_LISTENER_AUTO_STARTUP=false \
  -e CHAINWATCH_REDIS_ENABLED=false \
  -e CHAINWATCH_COLLECTOR_ENABLED=false \
  -e CHAINWATCH_AI_ENABLED=false \
  -e CHAINWATCH_AI_WORKER_ENABLED=false \
  -e CHAINWATCH_EVENT_TRIAGE_ENABLED=false \
  -e CHAINWATCH_EVENT_EXPIRY_ENABLED=false \
  -e CHAINWATCH_TRANSACTION_RETENTION_ENABLED=false \
  -e CHAINWATCH_DETECTION_MODE=sync \
  -e CHAINWATCH_NOTIFICATION_DEDUP_STORE=memory \
  backend
```

`docker compose run`은 기본적으로 대화형 입력과 TTY를 유지합니다. CI나 파이프처럼 TTY가 없는 곳에서는 실행하지
마십시오. 위의 명시적 환경변수들은 compose 파일이나 `.env`의 운영 기본값보다 우선하여 복구 컨테이너만 격리합니다.

CLI는 기존 PostgreSQL과 `CHAINWATCH_PASSWORD_PEPPER`를 그대로 사용하여 지정한 `ADMIN` 계정만 변경합니다.
비밀번호 해시·이력·전역 지문 통계 갱신, Refresh Token 전체 폐기, 이전 Access Token 세대 무효화와
`ADMIN_PASSWORD_RECOVERY` 감사 로그 저장은 하나의 트랜잭션으로 처리됩니다. 성공 후 일반 backend 컨테이너를
재시작할 필요는 없습니다. 실패하면 전체 변경이 롤백됩니다.

## 역할

모든 화면은 로그인이 필요합니다. 로그인하면 역할에 따라 메뉴와 첫 화면이 달라집니다.

| 역할 | 첫 화면 | 할 수 있는 일 |
|---|---|---|
| 조회자 (`VIEWER`) | 대시보드 | 대시보드, 이상 거래와 탐지 근거, 탐지 정책 조회 |
| 분석가 (`ANALYST`) | 작업 큐 | 조회 + 이벤트 담당자 지정·상태 변경·메모, AI 분석 요청 |
| 관리자 (`ADMIN`) | 운영 설정 | 분석가 권한 + 블록 수집, 탐지 임계값·주소 목록, 알림 웹훅, 사용자 관리, 감사 로그 |

### 관리자 화면(운영 설정)

| 탭 | 내용 |
|---|---|
| 개요 | 수집, 탐지 기준, 알림, 예외 주소 제안, 사용자, 시스템 상태의 현재 값을 카드로 표시하고 각 설정으로 이동 |
| 수집·알림 | 수동 블록 수집, 자동 수집 켜기·끄기, 웹훅 알림과 최소 위험 점수 |
| 탐지 기준 | 적용 중인 규칙, 분석가의 예외 주소 제안 검토, 임계값·주소 목록 수정. 관심 주소·반복 이체·자금 분산은 같은 지갑을 재탐지 억제 시간(기본 30분) 동안 이벤트 1건으로 묶고, 그 뒤 다시 탐지돼도 같은 지갑·규칙의 이벤트가 열려 있으면 새 이벤트 대신 재탐지로 합친다(제재 주소 제외) |
| 사용자 관리 · 감사 로그 | 계정 생성·역할 변경·비밀번호 초기화, 변경 이력 조회 |
| 파이프라인 상태 · AI 재분석 | 구성 요소 상태 확인, 처리 중인 고위험 이벤트 재분석 (분석가도 사용). AI 재분석은 AI 분석 서버가 연결된 배포에서만 보입니다 |

### 분석가 업무 흐름

| 기능 | 화면 | 설명 |
|---|---|---|
| 작업 큐 | 작업 큐 | 내가 맡은 미완료 건과 미할당 고위험 건을 위험 점수·대기 시간 순으로 표시. "내가 맡기"로 가져오면 접수 상태가 된다 |
| 처리 이력 | 이벤트 상세 | 상태 변경, 담당자 변경, 코멘트를 시간순으로 기록. 코멘트는 덮어쓰지 않고 쌓인다 |
| 일괄 처리 | 이상 거래 | 여러 이벤트를 선택해 같은 상태로 변경(최대 200건). 해결·오탐 종결은 사유 필수 |
| 예외 주소 제안 | 이벤트 상세 → 운영 설정 | 분석가가 오탐 지갑을 탐지 예외로 제안하고 관리자가 승인·반려·해제. 승인된 주소는 탐지에서 제외된다(제재 주소 탐지는 예외 불가) |
| 재오픈 | 이벤트 상세 | 종결한 이벤트를 다시 열면 종결 사유가 지워지고 이력에 재오픈으로 남는다. 신규로 되돌리면 담당자도 해제되어 미할당 큐로 돌아간다 |
| 거래 상대 | 지갑 상세 | 수집된 거래 기준으로 보낸 곳·받은 곳 상위 10개의 건수와 금액 합계 |
| 자동 정리 | 이상 거래 | 중간·낮은 위험도의 신규 이벤트는 같은 지갑·유형의 더 최신 신규 건이 있으면 10분 주기로 중복 종결되고, 3일이 지나면 자동 종결된다. 높음·치명 이벤트는 자동으로 닫지 않는다 |

둘러보기를 활성화하면 `demo-viewer`, `demo-analyst` 계정의 세션을 비밀번호 없이 발급합니다. 둘러보기 세션은 운영 데이터 대신 체험 스키마(`demo`)만 읽고 씁니다.

| 항목 | 내용 |
|------|------|
| 체험 데이터 | 서버 시작 시와 매일 04:00(KST)에 새로 만든다. 최근 탐지 이벤트 300건과 그 거래·처리 이력·AI 리포트, 최근 거래 500건, 탐지·운영 설정, 제재 주소를 복사한다(`chainwatch.demo.event-limit`, `chainwatch.demo.recent-transaction-limit`). 감사 로그·세션·알림 이력·정책 제안·비밀번호 데이터는 복사하지 않는다 |
| 분석가 체험 | 상태·담당자 변경, 코멘트, 정책 제안은 체험 스키마에만 저장되고 다음 초기화 때 사라진다 |
| AI 분석 | 외부 AI를 부르지 않고 탐지 근거로 만든 예시 분석(`provider=demo`)을 돌려준다 |
| 관리자 화면 | 둘러보기 로그인·로그아웃은 감사 로그에 남지 않고, 체험 계정은 사용자 관리 목록에 보이지 않는다 |
| 실시간 피드 | 거래 피드는 운영 피드를 그대로 보여 주고, 이벤트 피드는 체험 데이터에서 읽는다 |
| 안전장치 | 체험 데이터가 준비되지 않았거나 DB가 연결 풀러를 거치면 둘러보기 로그인과 기존 체험 세션을 거절한다 |

## 개별 실행과 테스트

### Backend

```bash
cd backend
./gradlew bootRun
./gradlew test
```

### Frontend

```bash
cd frontend
npm ci
npm run dev
npm test
npm run build
```

### AI Analysis Server

```bash
cd ai/analysis-server
python3 -m venv .venv
source .venv/bin/activate
pip install -r requirements-dev.txt
uvicorn app.main:app --port 8000
pytest -q
```

## CI/CD

GitHub Actions가 `main` 브랜치와 Pull Request에서 백엔드, 프론트엔드, AI 분석 서버의 테스트와 빌드를 검증합니다. `main`의 CI가 성공하면 다음 Docker 이미지를 GitHub Container Registry에 게시합니다.

- `ghcr.io/bitofsyn/chainwatch-backend`
- `ghcr.io/bitofsyn/chainwatch-frontend`
- `ghcr.io/bitofsyn/chainwatch-ai-analysis`

각 이미지는 `latest`와 배포 원본을 식별할 수 있는 전체 Git 커밋 SHA 태그를 함께 제공합니다.

같은 워크플로가 홈서버에 새 이미지를 배포하고, 저장소에 배포 설정이 등록되어 있으면 프런트엔드를 Cloudflare Workers에, 예비 백엔드를 Render에 배포합니다. 설정 방법은 [배포 문서](deployment.md)를 참고하세요.

## 보안 주의사항

- `.env`, API 키, 개인 키, 인증서와 자격 증명 파일은 Git 추적 대상에서 제외됩니다.
- 인터넷에 공개하기 전 `CHAINWATCH_JWT_ENABLED=true`와 강한 관리자 비밀번호를 반드시 설정해야 합니다.
- Quick Tunnel에는 Web UI의 로컬 포트만 연결하고 PostgreSQL, Kafka, Redis, AI 서버 및 모니터링 포트는 공개하지 않습니다.
- 저장소의 기본 계정과 비밀번호는 로컬 개발 편의를 위한 값이며 운영 환경에서 사용하면 안 됩니다.
- 운영 환경에서는 JWT 비밀키, 비밀번호 pepper, 관리자 비밀번호와 Grafana 비밀번호를 반드시 교체해야 합니다.
- 관리자 API는 Webhook URL을 응답에 담지 않고 설정 여부만 알려주지만, 데이터베이스에는 암호화되지 않은 상태로 저장됩니다. 실제 운영 환경에서는 애플리케이션 계정과 DB 접근을 제한하고 Secret Manager 연동을 권장합니다.
- AI API 키는 환경변수 또는 별도의 Secret Manager로 관리해야 합니다.
- AI가 생성한 내용은 참고 자료이며 제재 판단, 자금 동결과 같은 최종 조치에는 사람의 검토가 필요합니다.
- 공개 RPC는 호출 제한과 데이터 신뢰성 문제가 있을 수 있으므로 운영 환경에서는 전용 제공자와 모니터링을 권장합니다.

## 사이트 장애 알림

`.github/workflows/uptime.yml`이 10분 간격으로 사이트와 백엔드에 접속합니다(GitHub 사정으로 늦어질 수 있음). 약 2분 동안 다섯 번 모두 실패하면 실행이 실패하고 GitHub가 이메일로 알립니다. 장애가 이어지면 6시간마다 다시 알리고, 복구는 메일로 알리지 않습니다. 알림을 시험하려면 Actions → Uptime → Run workflow에서 `simulate_outage`를 켭니다. 공개 저장소에 60일 동안 활동이 없으면 GitHub가 예약 실행을 끄므로 Actions 화면에서 다시 켜야 합니다.

## 백업 복원 검증 (홈서버)

백업 파일이 만들어졌다는 것만으로는 복원할 수 있는지 알 수 없습니다. 홈서버는 매일 03:30에 만든 백업을 04:30에 임시 PostgreSQL 컨테이너로 실제로 복원해 확인합니다([`deploy/backup-verify/`](../deploy/backup-verify/)).

- 확인 항목: 백업 시각과 체크섬, `pg_restore` 오류, 빠진 테이블, 주요 테이블의 행 수, 백업 직전 거래 포함 여부
- 운영 DB는 조회만 합니다. 복원용 컨테이너는 네트워크 없이 띄우고, 끝나면 볼륨까지 지웁니다.
- 백업은 DB와 같은 디스크에 있습니다. 디스크 고장에 대비하려면 외부 사본이 따로 필요합니다.

**설치** (스크립트를 고친 뒤에도 다시 실행합니다)

```bash
sudo deploy/backup-verify/install.sh
sudo systemctl start chainwatch-backup-verify
journalctl -u chainwatch-backup-verify -n 20 --no-pager
```

설치 스크립트는 node-exporter가 결과 지표를 읽도록 `/opt/home-server/monitoring/compose.yaml`에 옵션 한 줄을 넣고 node-exporter만 다시 시작합니다.

**Grafana 알림**: 아래 값이 25보다 크면 알리고, 데이터가 없을 때(No data)도 알리도록 설정합니다. 검증이 실패하거나 실행되지 않으면 약 한 시간 안에 알림이 옵니다.

```promql
(time() - chainwatch_backup_verify_last_success_timestamp_seconds) / 3600
```
