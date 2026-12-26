# 배포 가이드

문서만 변경한 커밋은 CD가 성공으로 표시되어도 이미지 게시와 배포 작업이 생략될 수 있습니다. 실제 배포 여부는 CD 실행의 개별 배포 작업 결과에서 확인합니다.

## 홈서버

홈서버는 `/opt/home-server/chainwatch-deploy/compose.yml`의 `chainwatch-home` 프로젝트로 운영합니다. 아래 VPS 예제의 `docker-compose.prod.yml`과 별도로 관리합니다. GitHub CD는 GHCR에 이미지를 게시한 뒤 홈서버에도 자동으로 배포합니다. 홈서버에 설치한 GitHub Actions self-hosted runner(라벨 `home-server`, `chainwatch-deploy`)가 `Deploy home server` job에서 [`deploy/deploy-home-server.sh`](../deploy/deploy-home-server.sh)를 실행합니다.

- 해당 커밋의 `backend`·`frontend`·`ai-analysis` GHCR 이미지를 받아 `compose.yml`의 이미지만 바꾸고 세 컨테이너를 교체합니다. `compose.yml`에 거래 보관 서비스([`archiver`](../archiver/README.md))가 있으면 함께 교체합니다. 홈서버에서 이미지를 빌드하지 않습니다.
- PostgreSQL·Kafka·Redis는 설정이 그대로라 재생성되지 않습니다.
- 백엔드와 Web UI 프록시의 `/api/health`가 `UP`이 되지 않으면 이전 `compose.yml`로 되돌립니다.
- 배포 로그에 교체 전 백엔드 컨테이너의 시작 시각·재시작 횟수·OOM 여부와, 배포 뒤 적용된 스키마 마이그레이션 목록을 남깁니다. 배포와 무관한 재시작이나 빠진 마이그레이션을 Actions 로그에서 확인할 수 있습니다.
- 비밀값은 홈서버의 `/opt/home-server/secrets/chainwatch/*.env`(root 소유, docker 그룹 읽기 전용)에만 있고 GitHub에는 저장하지 않습니다.
- 공개 저장소이므로 runner 작업은 `main` Push로 성공한 CI 또는 `main`에서의 수동 실행에서만 동작합니다. 외부 기여자의 PR 워크플로는 모두 승인을 거치도록 설정했습니다.

수동으로 배포할 때는 홈서버에서 `deploy/deploy-home-server.sh <커밋 SHA 40자>`를 실행합니다. 해당 SHA의 이미지가 GHCR에 게시되어 있어야 합니다.

공개 환경에서는 JWT 인증을 켭니다. `CHAINWATCH_DEMO_LOGIN_ENABLED=true`면 조회자와 분석가 둘러보기가 함께 활성화됩니다. 둘러보기 세션은 운영 데이터와 분리된 체험 스키마만 쓰므로 분석가 체험의 상태 변경·코멘트·AI 분석 요청은 운영 데이터에 반영되지 않습니다. 체험 스키마는 DB 연결마다 기본 스키마를 바꿔 나누므로, DB는 연결 풀러(Neon의 `-pooler` 주소, PgBouncer 트랜잭션 모드)를 거치지 않는 직접 연결이어야 합니다. 풀러 주소가 감지되면 둘러보기가 자동으로 꺼집니다.

홈서버에서 `docker ps --filter name=chainwatch --format '{{.Names}} {{.Image}} {{.Status}}'`로 실행 중인 이미지 태그를 확인하고 `curl --fail http://127.0.0.1:18080/api/health`로 백엔드 상태를 확인합니다. Web UI 프록시 경유 상태는 `http://127.0.0.1:8088/api/health`에서 확인합니다. 응답의 `commit`은 CD가 이미지를 만들 때 넣은 커밋입니다. 직접 빌드한 이미지처럼 값이 없으면 `unknown`으로 나오므로, 그때는 이미지 태그와 배포 기록에서 실행 버전을 확인합니다.

## Cloudflare Workers + Render

`main`의 CI가 성공하면 CD 워크플로가 GHCR에 이미지를 게시합니다. 저장소 변수를 설정하면 프런트엔드를 Cloudflare Workers에, 백엔드를 Render에도 배포합니다. 지금 웹 사이트의 API 요청은 홈서버로 가고(`SITE_BACKEND_URL`), Render 백엔드는 예비입니다.

Render Blueprint에는 `CHAINWATCH_DEMO_LOGIN_ENABLED=true`가 지정되어 있습니다. 이미 만든 서비스는 Environment에서 값을 확인하고, 변경했다면 백엔드를 재배포합니다.

CD는 첫 job(`Detect app changes`)에서 마지막으로 배포된 커밋과 비교해, 앱에 영향을 주는 변경이 없으면 이미지 빌드와 모든 배포(홈서버 포함)를 건너뜁니다. 판정은 [`deploy/detect-app-changes.sh`](../deploy/detect-app-changes.sh)가 합니다.

- **건너뛰는 변경**: `docs/`, `infra/`, `load-tests/`, `README.md`, `.gitignore`, `docker-compose*.yml`, `.trivyignore.yaml`, `.github/security/`, `.github/dependabot.yml`, `ci.yml`·`uptime.yml`·`security*.yml` 워크플로. 이 목록에 없는 파일이 하나라도 바뀌면 전체를 배포합니다.
- **항상 배포**: Actions → CD → Run workflow로 수동 실행한 경우, 직전 CD가 실패했거나 취소된 경우, 배포된 커밋을 확인할 수 없는 경우. 저장소 변수나 비밀값만 바꿨다면 수동 실행으로 반영합니다.
- 건너뛴 커밋은 SHA 태그 이미지가 GHCR에 없습니다. 홈서버에 수동으로 배포하거나 `IMAGE_TAG`로 버전을 고정할 때는 실제로 배포된 커밋을 고릅니다.

```mermaid
flowchart LR
    A[main 푸시] --> B[CI] --> C[CD]
    C -->|wrangler deploy| D[Cloudflare Workers<br/>정적 자산 + /api 프록시]
    C -->|Deploy Hook| E[Render<br/>Spring Boot]
    C -->|self-hosted runner| G[홈서버<br/>Docker Compose]
    D -->|/api/*| G
    D -.->|예비| E
    E --> F[(Neon PostgreSQL)]
```

- **프런트엔드**: [`frontend/wrangler.jsonc`](../frontend/wrangler.jsonc)와 [`frontend/worker/index.js`](../frontend/worker/index.js). Worker가 `/api/*` 요청을 백엔드로 전달하므로 브라우저는 같은 출처만 호출합니다.
- **백엔드**: [`render.yaml`](../render.yaml). 무료 인스턴스(512MB)에 맞춰 Kafka·Redis 없이 단독 실행합니다. 탐지는 sync 모드로 동작합니다. 수집기는 꺼진 상태로 만들어지며 관리자 화면에서 켜고, AI 분석은 환경변수를 넣어야 켜집니다.
- **AI 분석 서버(선택)**: 같은 `render.yaml`의 `chainwatch-ai-analysis`. 아래 "AI 분석 서버 켜기" 참고.
- **제약**: Render 무료 인스턴스는 15분간 요청이 없으면 중지되어 첫 응답에 1분가량 걸릴 수 있습니다. Kafka 기반 비동기 파이프라인과 모니터링 스택은 이 구성에 포함되지 않습니다.

### 최초 1회 설정

1. **PostgreSQL 준비**: [Neon](https://neon.com) 등 기간 제한이 없는 무료 PostgreSQL을 만들고 접속 정보를 확인합니다(아래 "운영 DB 선택과 교체" 참고). JDBC URL 형식은 `jdbc:postgresql://<host>/<db>?sslmode=require`입니다.
2. **Render 서비스 생성**: Render 대시보드 → New → Blueprint에서 이 저장소를 선택하면 `render.yaml`대로 서비스가 만들어집니다. 생성 화면에서 `SPRING_DATASOURCE_URL`, `SPRING_DATASOURCE_USERNAME`, `SPRING_DATASOURCE_PASSWORD`, `CHAINWATCH_ADMIN_PASSWORD`, `CHAINWATCH_ANALYST_PASSWORD`(둘 다 `{noop}비밀번호` 형식)를 입력합니다.
3. **Deploy Hook 복사**: Render 서비스 → Settings → Deploy Hook의 URL을 복사합니다.
4. **Cloudflare API 토큰 발급**: Cloudflare 대시보드 → My Profile → API Tokens에서 "Edit Cloudflare Workers" 템플릿으로 토큰을 만듭니다.
5. **GitHub 저장소 설정**: Settings → Secrets and variables → Actions에 아래 값을 등록합니다.

| 종류 | 이름 | 값 |
|---|---|---|
| Secret | `CLOUDFLARE_API_TOKEN` | 4번에서 발급한 토큰 |
| Secret | `RENDER_DEPLOY_HOOK_URL` | 3번에서 복사한 URL |
| Variable | `CLOUDFLARE_ACCOUNT_ID` | Cloudflare 계정 ID |
| Variable | `BACKEND_URL` | Render 서비스 주소 (예: `https://chainwatch-backend.onrender.com`) |
| Variable | `SITE_BACKEND_URL` | (선택) 웹 사이트가 부를 백엔드 주소. 지금은 홈서버 터널 주소 `https://chainwatch-api.devpathlab.com`. 없으면 `BACKEND_URL`(Render)을 쓴다. 홈서버에 문제가 생기면 이 변수를 지우고 CD를 다시 실행해 Render로 되돌린다. 두 서버는 DB가 달라 계정 비밀번호와 데이터도 다르다. 주소 자체를 바꾸면 `frontend/public/_headers`와 `nginx.conf`의 `connect-src`에도 추가한다 |

`CLOUDFLARE_ACCOUNT_ID`가 없으면 프런트엔드 배포를, `BACKEND_URL`이 없으면 백엔드 배포를 건너뜁니다. 설정을 마친 뒤 Actions → CD → Run workflow로 첫 배포를 실행합니다.

백엔드 배포는 Deploy Hook으로 요청하기 전에 `BACKEND_URL/api/health`의 `startedAt`(지금 인스턴스가 시작된 시각)을 적어 둡니다. 그다음 `commit`이 배포한 커밋과 같고 `startedAt`이 적어 둔 값과 달라질 때까지 최대 20분 기다립니다. 새 인스턴스가 뜨기 전에는 이전 인스턴스가 응답하므로 헬스 체크만으로 배포 완료를 판단하지 않습니다. 같은 커밋을 다시 배포할 때(환경변수 변경을 반영할 때 등)도 새 인스턴스가 실제로 떠야 성공합니다. 새 인스턴스가 DB 접속 실패 등으로 뜨지 못하면 Render는 이전 인스턴스를 계속 돌리고, CD는 20분 뒤 실패로 끝납니다.

Render 환경변수 화면에서 값을 저장해도 배포가 시작되지 않을 때가 있습니다. 저장한 뒤 Events에 "Deploy started"가 없으면 Manual Deploy → Deploy latest commit을 누르거나 Actions → CD → Run workflow로 다시 배포합니다.

### 방문자 IP 전달

로그인 제한과 감사 로그는 방문자 IP를 씁니다. Worker와 백엔드의 도메인이 다르면 Cloudflare가 백엔드에 Workers 공용 주소만 알려 주므로, Worker가 방문자 IP를 공유 비밀값과 함께 전달합니다. 양쪽에 같은 값을 한 번 설정합니다.

1. `openssl rand -hex 32`로 값을 만듭니다.
2. 백엔드 환경변수 `CHAINWATCH_PROXY_SECRET`에 넣고 컨테이너를 다시 만듭니다(홈서버는 secrets의 env 파일, Render는 Environment).
3. `frontend/`에서 `npx wrangler@4 secret put PROXY_SECRET`으로 Worker에 같은 값을 넣습니다. 이후 CD가 배포해도 유지됩니다.
4. 사이트에서 로그인한 뒤 감사 로그의 IP가 자신의 공인 IP인지 확인합니다. `2a06:98c0:3600::`으로 시작하면 값이 없거나 서로 다른 것입니다.

값이 없거나 달라도 로그인은 되지만 방문자별로 구분되지 않으므로, 배포할 때 함께 설정합니다.

### 운영 DB 선택과 교체

Render의 무료 Postgres는 만든 지 30일이 지나면 만료되어 접속이 막히므로 상시 데모에는 쓰지 않습니다. 기간 제한이 없는 외부 PostgreSQL을 연결합니다. 아래는 2026년 11월 기준이며, 무료 플랜은 자주 바뀌니 각 서비스의 요금 페이지에서 다시 확인하세요.

| 서비스 | 기간 제한 | 무료 용량 | 주의할 점 |
|---|---|---|---|
| [Neon](https://neon.com) (권장) | 없음 | 프로젝트당 1GB | 5분간 요청이 없으면 컴퓨트가 멈췄다가 다음 요청에 다시 켜집니다. 월 100 CU-시간(0.25 CU로 약 400시간) |
| Supabase | 없음 | 500MB | 1주일간 활동이 없으면 프로젝트가 일시 정지되고 직접 복구해야 합니다 |
| Aiven | 없음 | 1 CPU·1GB RAM | 리전을 고를 수 없고, 쓰지 않으면 꺼질 수 있습니다 |
| Render Postgres (무료) | 30일 | 1GB | 만료 뒤에는 유료로 바꾸지 않으면 접속할 수 없습니다 |

방문이 있을 때만 깨어나는 데모에는 Neon이 맞습니다. 백엔드가 잠들면 DB도 같이 멈추고, 오래 방문이 없어도 일시 정지나 만료가 없습니다.

**Render Postgres에서 Neon으로 옮기는 절차**

1. Neon에서 프로젝트를 만듭니다. 리전은 Render 백엔드와 같은 미국 서부(Oregon)로 고릅니다. 거래마다 DB를 여러 번 조회하므로 리전이 멀면 수집이 느려집니다.
2. 접속 정보에서 풀링을 거치지 않는 직접 연결(Direct connection)을 고르고 JDBC 형식으로 바꿉니다: `jdbc:postgresql://<host>/<db>?sslmode=require`
3. 데이터를 옮길지 정합니다.
   - **옮기지 않는 경우**: 빈 DB로 시작합니다. 테이블은 기동할 때 자동으로 만들어지고, 관리자·분석가 계정은 환경변수의 비밀번호로 다시 만들어지며, 제재 주소는 기동 1분 뒤 동기화됩니다. 자동 수집은 DB에 저장되는 설정이라 관리자 화면(운영 설정 → 수집·알림)에서 다시 켜야 합니다.
   - **옮기는 경우**: 서버 버전 이상의 `pg_dump`로 내려받아 복원합니다.

     ```bash
     pg_dump "<Render External Database URL>" --no-owner --no-privileges -Fc -f chainwatch.dump
     pg_restore --no-owner --no-privileges -d "<Neon 연결 문자열>" chainwatch.dump
     ```
4. Render의 백엔드 서비스 → Environment에서 `SPRING_DATASOURCE_URL`, `SPRING_DATASOURCE_USERNAME`, `SPRING_DATASOURCE_PASSWORD`를 새 값으로 바꾸고, 저장하면서 배포합니다.
5. `/api/health`와 로그인, 대시보드를 확인한 뒤 Render의 예전 DB를 삭제합니다.

**용량**: 수집한 거래는 서버가 깨어 있는 1시간에 약 2만 건씩 쌓이고, 거래 1건은 인덱스를 포함해 약 625바이트를 씁니다(PostgreSQL 16에서 측정). 그대로 두면 1GB는 약 170만 건에서 가득 찹니다. 그래서 `render.yaml`은 오래된 거래 정리를 켜 둡니다.

- 수집한 지 7일이 지났거나 최근 30만 건(약 190MB) 밖으로 밀려난 거래를 15분마다 최대 1만 건씩 지웁니다.
- 탐지 이벤트에 연결된 거래는 조사 근거이므로 지우지 않습니다.
- 지운 공간은 새 거래가 다시 쓰므로, 사용량이 줄어들기보다 더 늘지 않게 됩니다.
- 기준은 `CHAINWATCH_TRANSACTION_RETENTION_MAX_AGE_DAYS`, `CHAINWATCH_TRANSACTION_RETENTION_MAX_ROWS`로 바꿉니다. 로컬 기본값은 꺼짐입니다.

### AI 분석 서버 켜기 (선택)

`render.yaml`의 `chainwatch-ai-analysis` 서비스(FastAPI, Render 무료)를 띄우고 백엔드에 연결합니다. AI 서버는 공개 주소이므로 백엔드가 공유 토큰(`X-ChainWatch-AI-Token`)을 실어 보낸 요청만 처리합니다.

1. **Gemini 키 발급**: [Google AI Studio](https://aistudio.google.com/apikey)에서 API 키를 만듭니다. 결제를 연결하지 않은 프로젝트의 키를 쓰면 무료 한도를 넘어도 요금이 나가지 않고 요청만 실패합니다.
2. **AI 서버 생성**
   - Blueprint로 관리 중이면 Render 대시보드 → Blueprints → 이 저장소 → Sync를 누르면 `chainwatch-ai-analysis`가 만들어집니다. `CHAINWATCH_AI_GEMINI_API_KEY`에 1번 키를 입력하고, 공유 토큰은 자동 생성되어 백엔드에도 같은 값이 들어갑니다.
   - 직접 만든다면 New → Web Service → 이 저장소, Root Directory `ai/analysis-server`, Runtime Docker, Instance Free, Health Check Path `/health`로 만들고 환경변수 `PORT=8000`, `CHAINWATCH_AI_DEFAULT_PROVIDER=gemini`, `CHAINWATCH_AI_FALLBACK_CHAIN=gemini`, `CHAINWATCH_AI_RETRY_MAX_ATTEMPTS=1`, `CHAINWATCH_AI_GEMINI_API_KEY`, `CHAINWATCH_AI_API_TOKEN`(`openssl rand -hex 32`로 생성)을 넣습니다.
3. **동작 확인**: `https://<AI 서버 주소>/health`가 `{"status":"UP"}`를 돌려주면 됩니다.
4. **백엔드 연결**: 백엔드 서비스 → Environment에 `CHAINWATCH_AI_BASE_URL=https://<AI 서버 주소>`, `CHAINWATCH_AI_ENABLED=true`를 넣습니다. 직접 만든 경우 `CHAINWATCH_AI_API_TOKEN`도 2번과 같은 값으로 넣습니다. 저장할 때 배포까지 함께 하는 옵션을 고르거나 저장 후 Manual Deploy를 실행해야 반영됩니다. 저장만 하면 다음 배포 때 적용됩니다. 반영되면 이벤트 상세에 AI 분석 버튼이 나타납니다.

- 자동 분석 워커는 낮은 빈도로 켭니다(`CHAINWATCH_AI_WORKER_POLL_INTERVAL_MS=180000`, `CHAINWATCH_AI_WORKER_BATCH_SIZE=1`). 아직 분석되지 않은 미종결 고위험 이벤트를 3분에 1건씩 분석하므로, 24시간 깨어 있어도 하루 최대 480건입니다. Gemini 무료 한도는 자주 바뀌며 2026년 10월 기준 Flash 약 20건, Flash-Lite 약 500건/일로 알려져 있습니다. 기본 모델의 한도를 넘으면 예비 모델로 넘어가고, 그래도 실패한 건은 분석 실패로 남아 이벤트 상세에서 다시 요청할 수 있습니다. 백엔드가 잠들면 워커도 멈춥니다.
- Render 무료 인스턴스 시간은 워크스페이스 전체 합산입니다. AI 서버는 요청이 없으면 15분 뒤 잠들어 시간을 거의 쓰지 않지만, 잠든 상태의 첫 분석은 기동 시간만큼 늦어집니다(백엔드는 최대 120초 기다림).
- AI 서버 코드가 바뀐 커밋만 Render가 자동 배포합니다(`buildFilter`). 백엔드처럼 CI 통과 후 배포하지는 않습니다.
- 잠든 Render 무료 서비스는 데이터센터에서 온 요청으로는 깨어나지 않습니다. 백엔드가 보낸 요청도, Cloudflare Worker가 전달한 요청도 Render 앞단이 429 챌린지 페이지로 막고 서비스를 기동하지 않습니다. 방문자 브라우저가 직접 보낸 요청은 깨웁니다(2026-11-29 운영에서 확인: Worker 요청 14회로 3.5분 동안 백엔드가 깨지 않았고, 브라우저의 직접 요청 한 번에 백엔드와 AI 서버가 깨어났습니다). 그래서 이렇게 둡니다.
  - 프런트엔드는 페이지가 열릴 때와, API가 429·502·503·504를 돌려주거나 연결에 실패할 때 `/api/wake-targets`에서 깨울 주소를 받아 각각 `no-cors` 요청을 보냅니다(30초에 한 번까지). 주소는 Worker가 `BACKEND_URL`과 [`frontend/wrangler.jsonc`](../frontend/wrangler.jsonc)의 `AI_HEALTH_URL`로 알려 줍니다. AI 서버 주소가 다르면 이 값을 바꾸고, AI 서버를 쓰지 않으면 지웁니다. 실제 방문이 있을 때만 깨우며, 주기적으로 깨워 두지는 않습니다.
  - Worker는 백엔드 대신 Render가 돌려준 챌린지·기동 중 페이지(JSON이 아닌 429·502·503·504)를 "서버를 깨우는 중" JSON 503으로 바꿔 전달합니다.
  - 백엔드의 자동 분석 워커는 AI 서버의 `/health`가 응답할 때만 분석을 보냅니다. 응답이 없으면 그 주기를 건너뛰고 이벤트를 분석 실패로 남기지 않습니다. AI 서버가 깨어 있으면 이 3분 주기 확인이 AI 서버를 계속 깨워 둡니다.

## 임시 공개: Cloudflare Quick Tunnel

로컬에서 실행 중인 Web UI를 Cloudflare 계정이나 도메인 없이 공개합니다. 공개 전 백엔드에 `CHAINWATCH_JWT_ENABLED=true`와 JWT 비밀키, 비밀번호 페퍼(`CHAINWATCH_PASSWORD_PEPPER`, 계정을 만들기 전에), 관리자 비밀번호를 설정하고 둘러보기는 기본값 `false`로 유지합니다.

```bash
cloudflared tunnel --url http://127.0.0.1:8088 --no-autoupdate
```

출력된 `https://...trycloudflare.com` 주소로 접속합니다. Web UI 포트만 공개되며, 주소는 터널을 실행할 때마다 바뀌고 PC와 터널이 켜져 있는 동안만 유효합니다.

## 상시 운영: Oracle Cloud Always Free

노트북이 꺼져 있어도 데모가 계속 동작하도록, 상시 구동되는 무료 서버에 배포하는 절차입니다.

- **서버**: Oracle Cloud Always Free — Ampere A1(ARM) 4 OCPU / 24GB RAM / 200GB 스토리지가 영구 무료라 Kafka·JVM을 포함한 전체 스택을 올릴 수 있는 사실상 유일한 무료 티어입니다.
- **이미지**: CD 워크플로는 홈서버에 맞춰 amd64 이미지만 GHCR에 게시합니다(2026-12-17부터). A1은 ARM이라 이 이미지를 그대로 쓸 수 없으므로, 이 구성을 쓰려면 먼저 `.github/workflows/cd.yml`의 `build-images`에서 `linux/arm64`도 빌드해 멀티아치로 게시하도록 바꿔야 합니다.
- **공개**: Cloudflare Tunnel. 아웃바운드 연결만 사용하므로 서버 방화벽에 인바운드 포트를 열지 않습니다.

### 1. Oracle Cloud 인스턴스 준비

1. [Oracle Cloud 무료 계정](https://www.oracle.com/kr/cloud/free/)을 생성합니다. 카드 인증이 필요하지만 Always Free 자원만 쓰면 과금되지 않습니다.
2. **홈 리전은 신중히 선택**합니다(가입 후 변경 불가). 서울·춘천 리전은 A1 용량 부족으로 인스턴스 생성이 실패(`Out of capacity`)할 수 있으며, 이 경우 시간을 바꿔 재시도하거나 다른 가용 도메인을 선택합니다.
3. Compute 인스턴스를 생성합니다.
   - Shape: `VM.Standard.A1.Flex`, **4 OCPU / 24GB RAM** (Always Free 한도 전부 사용 권장)
   - 이미지: Ubuntu 24.04 (aarch64)
   - 부트 볼륨: 기본 47GB면 충분 (무료 한도는 총 200GB)
   - SSH 공개키 등록
4. 네트워크(VCN) 보안 목록은 **SSH(22)만 인바운드 허용**으로 둡니다. 웹 공개는 터널이 담당하므로 80·443을 열 필요가 없습니다.

> **유휴 회수 주의**: Oracle은 장기간 유휴 상태인 Always Free 인스턴스를 회수할 수 있습니다. 수집기가 켜진 상태로 상시 구동되면 보통 문제없지만, 확실히 하려면 계정을 PAYG(Pay As You Go)로 전환해 두는 방법이 있습니다. Always Free 자원만 쓰는 한 전환 후에도 요금은 발생하지 않습니다.

### 2. Docker 설치

SSH 접속 후 공식 저장소에서 Docker를 설치합니다.

```bash
curl -fsSL https://get.docker.com | sudo sh
sudo usermod -aG docker "$USER"
# 그룹 반영을 위해 재접속
```

### 3. 애플리케이션 배포

```bash
git clone https://github.com/bitofsyn/ChainWatch.git
cd ChainWatch

vi .env   # 아래 변수를 넣는다. 비밀값은 모두 새로 생성 (openssl rand -base64 48)

docker compose -f docker-compose.prod.yml --profile tunnel-quick --profile autoupdate up -d
curl --fail http://127.0.0.1:18080/actuator/health
```

환경 파일은 예시 파일을 포함해 저장소에 올리지 않습니다(`.gitignore`와 CI가 막습니다). `.env`에는 아래 변수를 직접 넣습니다.

```bash
### 필수: 데이터베이스
POSTGRES_PASSWORD=

### 필수: 인증
CHAINWATCH_JWT_ENABLED=true
CHAINWATCH_DEMO_LOGIN_ENABLED=false
CHAINWATCH_JWT_SECRET=
CHAINWATCH_PASSWORD_PEPPER=
CHAINWATCH_ADMIN_USERNAME=admin
# `{noop}비밀번호` 형식으로 넣으면 저장할 때 BCrypt로 인코딩된다.
CHAINWATCH_ADMIN_PASSWORD=
# 분석가 계정. 비워 두면 계정이 만들어지지 않는다.
CHAINWATCH_ANALYST_PASSWORD=

### 데이터 수집 (Etherscan 무료 키: https://etherscan.io/apis)
CHAINWATCH_COLLECTOR_ENABLED=true
CHAINWATCH_ETHERSCAN_API_KEY=

### AI 분석 (키가 없으면 false로 두면 분석 없이 탐지 파이프라인만 동작)
CHAINWATCH_AI_ENABLED=true
ANTHROPIC_API_KEY=
GEMINI_API_KEY=
# 프로바이더 무료 쿼터(RPM/RPD)에 맞춰 워커 처리율 조절
CHAINWATCH_AI_WORKER_POLL_INTERVAL_MS=30000
CHAINWATCH_AI_WORKER_BATCH_SIZE=3

### Named Tunnel 사용 시에만 (도메인 보유 + Cloudflare Zero Trust에서 발급)
#CLOUDFLARE_TUNNEL_TOKEN=

### 특정 버전으로 고정하고 싶을 때 (기본 latest, CD가 커밋 SHA 태그도 게시함)
#IMAGE_TAG=latest
```

- GHCR 이미지(`chainwatch-backend`, `chainwatch-frontend`, `chainwatch-ai-analysis`)가 **public**으로 설정되어 있어야 로그인 없이 pull됩니다. private이면 GitHub Packages 설정에서 public으로 바꾸거나, VPS에서 `read:packages` 권한의 PAT로 `docker login ghcr.io` 합니다.
- `autoupdate` 프로필은 watchtower를 함께 띄워 5분 간격으로 GHCR을 확인하고, main 브랜치 CD가 새 이미지를 게시하면 자동으로 재배포합니다. 수동 배포를 원하면 이 프로필을 빼고 `docker compose -f docker-compose.prod.yml pull && docker compose -f docker-compose.prod.yml up -d`를 직접 실행합니다.

### 4. 공개 주소 확인

```bash
docker compose -f docker-compose.prod.yml logs cloudflared-quick | grep -o 'https://.*trycloudflare.com'
```

출력된 `https://....trycloudflare.com` 주소로 접속합니다.

### Quick Tunnel의 한계와 주소 고정

Quick Tunnel은 무료지만 **터널 컨테이너가 재시작되면 주소가 바뀝니다**(`restart: always`로 프로세스가 유지되는 동안은 동일 주소 유지). 주소를 고정하려면 도메인 하나(연 1~2만 원 수준)만 있으면 됩니다.

1. 도메인을 Cloudflare에 등록(네임서버 이전, 무료 플랜)
2. [Zero Trust 대시보드](https://one.dash.cloudflare.com/) → Networks → Tunnels에서 터널 생성, 토큰 복사
3. Public Hostname을 `http://frontend:80`으로 연결
4. VPS `.env`에 `CLOUDFLARE_TUNNEL_TOKEN=...` 추가 후 프로필 교체:

```bash
docker compose -f docker-compose.prod.yml --profile tunnel-quick down cloudflared-quick
docker compose -f docker-compose.prod.yml --profile tunnel-named --profile autoupdate up -d
```

### 5. 운영 점검

| 작업 | 명령 |
|---|---|
| 전체 상태 확인 | `docker compose -f docker-compose.prod.yml ps` |
| 백엔드 헬스 체크 | `curl http://127.0.0.1:18080/actuator/health` |
| 백엔드 로그 | `docker compose -f docker-compose.prod.yml logs -f backend` |
| 특정 버전으로 롤백 | `.env`의 `IMAGE_TAG`에 커밋 SHA 지정 후 `up -d` |
| 전체 종료 | `docker compose -f docker-compose.prod.yml --profile tunnel-quick --profile autoupdate down` |

재부팅 후에도 모든 서비스가 `restart: always`로 자동 복구되므로 별도의 systemd 설정은 필요 없습니다.

### 구성 요약

```mermaid
flowchart LR
    A[main 푸시] --> B[CI]
    B --> C[CD: arm64 포함 이미지 빌드]
    C --> D[(GHCR)]
    subgraph VPS [Oracle Cloud A1 - Always Free]
        E[watchtower] -->|5분 폴링| D
        E -->|자동 재배포| F[docker compose 스택]
        G[cloudflared] --> F
    end
    H[사용자] -->|HTTPS| I[Cloudflare Edge] -->|터널| G
```

## 운영 DB 스키마 변경

스키마 변경은 `backend/src/main/resources/db/migration`의 Flyway 마이그레이션(`V<번호>__<설명>.sql`)으로 관리합니다. `CHAINWATCH_FLYWAY_ENABLED=true`(홈서버의 `local` 프로필은 기본값)면 기동할 때 아직 적용하지 않은 파일을 순서대로 실행합니다.

- `V1__baseline.sql`은 Flyway 도입 시점의 전체 스키마입니다. 이미 테이블이 있는 DB는 이 파일을 적용된 것으로 기록하고(`baseline-on-migrate`) V2부터 실행합니다. 빈 DB는 V1부터 실행합니다.
- 적용된 파일은 고치지 않습니다. 엔티티를 바꿀 때는 같은 변경을 다음 번호의 SQL 파일로 추가합니다. CI의 `Backend tests (PostgreSQL, Redis)` 작업이 마이그레이션으로 만든 스키마와 엔티티가 맞는지(`ddl-auto: validate`) 확인합니다.
- 전환 기간 동안 운영 설정의 Hibernate `ddl-auto: update`는 그대로 둡니다. 마이그레이션에 빠진 변경이 있어도 기동은 되게 하려는 것이고, 운영에서 한동안 문제없이 돌면 `validate`로 바꿉니다.

데이터가 있는 DB에서는 DDL이 테이블을 잠그거나 기존 제약 조건과 충돌해 기동에 영향을 줄 수 있고, 이전 이미지로 되돌려도 적용된 DDL은 남습니다. 모델이 바뀐 버전을 배포하기 전에는 DB 백업을 만들고 복원한 사본에서 기동과 롤백을 확인합니다.
