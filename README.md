# ChainWatch

[![CI](https://github.com/bitofsyn/ChainWatch/actions/workflows/ci.yml/badge.svg)](https://github.com/bitofsyn/ChainWatch/actions/workflows/ci.yml)
[![CD](https://github.com/bitofsyn/ChainWatch/actions/workflows/cd.yml/badge.svg)](https://github.com/bitofsyn/ChainWatch/actions/workflows/cd.yml)

> 가상자산 거래소의 이상거래 모니터링 담당자를 위한 이더리움 관제 도구

이더리움 블록을 실시간으로 수집해 위험 거래를 규칙으로 탐지하고, 분석가가 근거를 확인해 처리 결과를 기록으로 남기는 서비스입니다. 기획부터 설계, 개발, 배포, 운영까지 직접 진행한 개인 프로젝트입니다.

- **개발 기간**: 2026년 6월 ~ 현재 (운영 중)
- **체험**: [https://chainwatch.devfolio-2026.workers.dev](https://chainwatch.devfolio-2026.workers.dev) → 로그인 화면의 **둘러보기**를 누르면 계정 없이 조회자·분석가 화면을 볼 수 있습니다.
- 둘러보기에서 바꾼 내용은 체험용 사본에만 남고 실제 데이터에는 반영되지 않습니다.

## 어떤 문제를 푸는가

거래소에는 하루 100만 건이 넘는 거래가 지나가고, 담당자는 그중 위험한 거래를 놓치지 않아야 하며 나중에 "왜 걸렸고 누가 어떻게 처리했는지"를 설명할 수 있어야 합니다. 그래서 다음 원칙으로 만들었습니다.

- **판정은 규칙이 합니다.** 제재 주소 연루, 100 ETH 이상 이체, 자금 쪼개기, 반복 이체, 자사 지갑·관심 주소 활동을 재현 가능한 규칙으로 탐지하고 근거를 함께 저장합니다.
- **AI는 요약만 합니다.** LLM은 분석가의 검토를 돕는 보고서만 쓰고 판정에는 관여하지 않습니다.
- **처리 과정이 기록으로 남습니다.** 접수 → 조사중 → 해결·오탐 종결의 모든 변경과 관리자 작업을 이력과 감사 로그로 남깁니다.

| 역할 | 실제 사용자 | 하는 일 |
|---|---|---|
| 조회자 | 준법감시인·감사 | 탐지 현황, 탐지 근거, 처리 이력 열람 |
| 분석가 | 이상거래 모니터링 담당자 | 작업 큐에서 이벤트를 맡아 조사·종결, 예외 주소 제안 |
| 관리자 | 리스크팀 리드 | 탐지 기준, 예외 승인, 알림, 계정, 감사 로그 관리 |

## 기술 스택

| 영역 | 기술 |
|---|---|
| Backend | Java 21, Spring Boot 4.2, Spring Security, Spring Data JPA, Flyway, Web3j |
| Frontend | React 18, TypeScript, Vite, Vitest |
| AI Server | Python, FastAPI, Pydantic |
| Data | PostgreSQL 16, Redis, Apache Kafka |
| Monitoring | Spring Actuator, Micrometer, Prometheus, Grafana |
| Infra · CI/CD | Docker Compose, Nginx, Cloudflare Workers·Tunnel, Render, GitHub Actions |

## 시스템 구조

```mermaid
flowchart LR
    A[Ethereum RPC / Etherscan] --> B[블록 수집기]
    B --> C[(PostgreSQL)]
    B --> D[Kafka<br/>raw transactions]
    D --> E[규칙 기반 탐지 엔진]
    E --> C
    E --> F[Kafka<br/>detected events]
    D --> G[(Redis 최신 피드)]
    F --> G
    F --> H[Slack / Discord Webhook]
    C --> I[AI 분석 서비스]
    I --> J[Claude / Gemini / Local LLM]
    C --> K[Spring Boot API]
    G --> K
    K --> L[React Web UI]
    K --> M[Prometheus / Grafana]
```

수집과 탐지를 Kafka로 분리해, 탐지가 밀려도 수집이 멈추지 않습니다. 처리 흐름과 탐지 규칙의 판단 근거는 [시스템 구조 문서](docs/architecture.md)에 정리했습니다.

## 주요 구현

- **수집·탐지 파이프라인**: 약 12초마다 생기는 블록을 수집해 Kafka로 넘기고, 탐지 엔진이 규칙 6종을 적용합니다. 메시지가 브로커에 기록된 것을 확인한 뒤에만 수집 위치를 올려, 발행 실패로 탐지가 빠지지 않게 했습니다.
- **분석가 작업 흐름**: 위험도와 대기 시간 순으로 정렬한 작업 큐, 이벤트 상세(탐지 근거·거래·거래 상대·AI 요약·처리 이력), 예외 주소 제안과 승인. 두 사람이 같은 이벤트를 동시에 고치면 늦은 쪽이 충돌 응답을 받습니다(낙관적 잠금).
- **인증·권한**: JWT와 회전식 리프레시 토큰, 역할 3종의 접근 제어, 로그인·비밀번호 재설정 요청 제한, 감사 로그.
- **체험 환경 분리**: 둘러보기 세션은 DB 스키마를 따로 써서, 방문자가 무엇을 눌러도 운영 데이터가 바뀌지 않습니다.
- **AI 분석 서버**: Claude·Gemini·로컬 LLM을 같은 인터페이스로 묶고, 한 모델이 실패하면 다음 모델로 넘어갑니다.
- **배포 자동화**: `main`에 병합되면 CI 통과 후 이미지 빌드, 홈서버·Cloudflare Workers·Render 배포까지 자동으로 진행합니다. 홈서버는 헬스 체크에 실패하면 이전 버전으로 되돌립니다.

## 문제 해결 사례

운영하면서 겪은 문제를 측정하고 고친 기록입니다. 전체 9건은 [장애 대응 기록](docs/troubleshooting.md)에 있습니다.

| 문제 | 원인 | 해결 | 결과 |
|---|---|---|---|
| 조회 API가 150 TPS에서 p95 2.31초, 요청 59건 누락 | 거래 351만 건에서 목록 조회마다 전체 `count(*)` 실행, 통계 매번 재집계 | 전체 개수를 세지 않는 Slice 조회, 통계 10초 캐시 | p95 9.32ms, 500 TPS까지 오류·누락 0건 ([보고서](load-tests/REPORT-2026-11-23.md)) |
| 분석가 대기 큐가 1,602건까지 증가 | 같은 지갑이 같은 규칙으로 30분마다 새 이벤트 생성 | 종결 전 재탐지는 기존 이벤트에 합치고, 쌓인 중복 병합 | 대기 518건, 같은 사안 중복 0건 |
| 무료 서버가 깨어나는 데 132.7초 | CPU 0.1개 환경에서 클래스 로딩·검증이 기동 시간의 절반 | 실행 JAR 풀기, 클래스 공유 아카이브(CDS)를 이미지에 포함 | 77.9~82.0초, 메모리 증가 없음 |
| 새 서버가 뜨지 않았는데 배포 성공으로 표시 | 헬스 체크에 이전 인스턴스가 응답 | 실행 중인 커밋과 인스턴스 시작 시각까지 비교 | 새 인스턴스가 떠야만 성공 |

## 테스트와 품질 관리

- **자동 테스트**: 백엔드 500여 개(H2와 PostgreSQL·Redis 두 환경에서 실행), 프런트엔드 180여 개, Python 서버 260여 개. PR마다 CI에서 모두 실행합니다.
- **보안 점검**: CodeQL, Trivy(의존성·이미지), OWASP ZAP(실행 중인 앱), Dependabot을 자동으로 돌립니다. 등록된 모든 API를 로그인 없이, 조회자 권한으로 호출해 거절되는지 확인하는 테스트도 둡니다. 범위와 처리 절차는 [보안 점검 문서](docs/security/README.md)에 있습니다.
- **스키마 변경**: Flyway 마이그레이션으로 관리하고, CI에서 실제 PostgreSQL에 적용해 엔티티와 일치하는지 검증합니다.
- **운영 확인**: 외부에서 사이트와 백엔드 응답을 주기적으로 확인하고, 홈서버는 매일 DB 백업을 실제로 복원해 검증합니다.

## 화면

| 작업 큐 | 이벤트 상세 |
|---|---|
| <img src="docs/images/work-queue.png" alt="분석가 작업 큐 화면"> | <img src="docs/images/event-detail.png" alt="이벤트 상세 화면"> |
| 담당·미할당 이벤트를 위험 점수와 대기 시간 순으로 정렬합니다. | 탐지 근거, 거래 증거, AI 요약, 처리 이력을 함께 보여줍니다. |

| 대시보드 | 운영 설정(관리자) |
|---|---|
| <img src="docs/images/dashboard.png" alt="운영 대시보드"> | <img src="docs/images/admin.png" alt="운영 설정 개요"> |

## 로컬 실행

Docker가 설치되어 있으면 한 번에 실행됩니다.

```bash
docker compose --profile app up --build -d
```

Web UI는 http://127.0.0.1:8088, API 문서(Swagger)는 http://127.0.0.1:18080/swagger-ui.html 에서 확인합니다. 환경 변수와 개별 실행 방법은 [실행·설정 문서](docs/operations.md)를 참고하세요.

## 문서

| 문서 | 내용 |
|---|---|
| [시스템 구조](docs/architecture.md) | 처리 흐름, 탐지 규칙과 판단 근거, AI 분석 방식 |
| [장애 대응 기록](docs/troubleshooting.md) | 운영 중 겪은 문제 9건의 원인·해결·결과 |
| [부하 테스트](load-tests/README.md) | k6·JMeter 시나리오와 측정 결과 |
| [보안 점검](docs/security/README.md) | OWASP Top 10 자동 점검 범위와 취약점 처리 절차 |
| [배포](docs/deployment.md) | 홈서버·Cloudflare Workers·Render 자동 배포 |
| [실행·설정·테스트](docs/operations.md) | 환경 변수, 운영 설정, 테스트 실행 |
| [주요 API](docs/api.md) | API 목록과 역할별 권한 |
