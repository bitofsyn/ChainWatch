# ChainWatch

[![CI](https://github.com/bitofsyn/ChainWatch/actions/workflows/ci.yml/badge.svg)](https://github.com/bitofsyn/ChainWatch/actions/workflows/ci.yml)
[![CD](https://github.com/bitofsyn/ChainWatch/actions/workflows/cd.yml/badge.svg)](https://github.com/bitofsyn/ChainWatch/actions/workflows/cd.yml)

이더리움에서 **이상거래를 탐지하고 조사하는 관제 도구**입니다. 블록을 실시간 수집하고, 규칙에 걸린 거래의 근거를 분석가에게 보여줍니다. 조사 결과와 관리자 작업은 감사 이력에 남습니다.

[**라이브 데모 열기**](https://chainwatch.devfolio-2026.workers.dev) · [로컬 실행](#로컬-실행) · [시스템 구조](docs/architecture.md)

로그인 화면에서 **둘러보기**를 누르면 계정 없이 조회자·분석가 화면을 체험할 수 있습니다. 체험 세션의 변경은 별도 DB 스키마에 저장됩니다.

개인 프로젝트 · 2026년 6월부터 개발 및 운영

## 분석가 화면

| 작업 큐 | 이벤트 상세 |
|---|---|
| ![분석가 작업 큐](docs/images/work-queue.png) | ![이벤트 상세](docs/images/event-detail.png) |
| 위험 점수와 대기 시간으로 조사 대상을 고릅니다. | 탐지 근거, 거래 증거, AI 요약과 처리 이력을 확인합니다. |

[운영 대시보드](docs/images/dashboard.png) · [관리자 설정 화면](docs/images/admin.png)

## 주요 구현

### 실시간 탐지

이더리움 거래를 Kafka로 전달하고, 제재 주소 연루·대량 이체·자금 쪼개기 등 6종의 규칙을 적용해 판정 근거를 저장합니다.

### 조사 작업 큐

분석가는 위험도와 대기 시간을 기준으로 이벤트를 골라 조사하고 종결합니다. 이벤트 상세에서 거래 증거와 AI 요약을 함께 확인할 수 있습니다.

### 권한과 감사 이력

조회자·분석가·관리자별로 접근 권한을 나누고, 이벤트 처리와 관리자 작업을 감사 이력에 남깁니다.

## 동작 방식

```mermaid
flowchart LR
    A[이더리움 블록 수집] --> B[Kafka]
    B --> C[규칙 기반 탐지]
    C --> D[(PostgreSQL)]
    D --> E[Spring Boot API]
    E --> F[React 관제 화면]
```

Kafka 발행 성공을 확인한 뒤 수집 위치를 갱신합니다. 수집과 탐지 사이의 메시지 처리, Redis 최신 피드, 알림과 AI 분석 흐름은 [시스템 구조 문서](docs/architecture.md)에 정리했습니다.

**기술 스택** · Java 21 / Spring Boot 4.2 · React 18 / TypeScript · FastAPI · PostgreSQL / Redis / Kafka · Docker Compose / GitHub Actions

## 운영 개선 사례

- **조회 성능** — 전체 건수 집계를 제거하고 통계를 캐시해 p95를 2.31초에서 9.32ms로 줄였습니다. 개선 후 측정에서 500 TPS까지 오류·요청 누락이 없었습니다. [측정 방법과 보고서](load-tests/README.md)
- **중복 탐지** — 종결 전 재탐지를 기존 이벤트에 합쳐 대기 큐를 1,602건에서 518건으로 줄였습니다.
- **배포 검증** — 헬스 체크에서 실행 중인 커밋과 인스턴스 시작 시각을 확인해 새 버전의 기동을 검증합니다.

전체 운영 사례는 [장애 대응 기록](docs/troubleshooting.md)에 있습니다. PR에서는 자동 테스트와 보안 검사를 실행하며, PostgreSQL·Redis 환경의 백엔드 테스트도 포함합니다. [보안 점검 범위](docs/security/README.md)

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
