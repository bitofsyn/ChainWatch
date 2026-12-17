# 주요 API

권한은 JWT 인증을 켠 환경(`CHAINWATCH_JWT_ENABLED=true`) 기준입니다. JWT를 끈 로컬 개발 환경에서는 권한을 검사하지 않습니다. 요청·응답 전체 명세는 서비스를 실행한 뒤 Swagger UI(`/swagger-ui.html`)에서 확인할 수 있습니다.

| 영역 | 메서드·경로 | 설명 | 권한 |
|---|---|---|---|
| 상태 | `GET /api/health` | 백엔드 상태와 실행 중인 커밋 | 공개 |
| 인증 | `POST /api/auth/login` | 로그인, 토큰 발급. 실패가 많으면 `429`(`LOGIN_RATE_LIMITED`)와 `Retry-After` | 공개 |
| 인증 | `POST /api/auth/demo` | 둘러보기 세션 발급(조회자·분석가). 기본 비활성화, 비활성화 시 `401` | 공개 |
| 인증 | `POST /api/auth/refresh` | 토큰 재발급 | 공개 |
| 인증 | `GET /api/auth/me` · `POST /api/auth/logout` · `PATCH /api/auth/password` | 내 정보, 로그아웃, 비밀번호 변경 | 로그인 |
| 계정 복구 | `POST /api/auth/password-reset-requests` | 비밀번호 초기화 요청 접수 | 공개 |
| 계정 복구 | `GET /api/admin/password-reset-requests` | 계정과 연결된 초기화 요청 및 처리 상태 조회 | 관리자 |
| 계정 복구 | `PATCH /api/admin/password-reset-requests/{id}/approve` | 본인 확인 후 초기화 승인 및 임시 비밀번호 발급 | 관리자 |
| 계정 복구 | `PATCH /api/admin/password-reset-requests/{id}/reject` | 초기화 요청 거절 | 관리자 |
| 이벤트 | `GET /api/events` | 탐지 이벤트 검색·페이지 조회 | 조회자 이상 |
| 이벤트 | `GET /api/events/{id}` | 이벤트와 탐지 근거 상세 | 조회자 이상 |
| 이벤트 | `GET /api/events/stats` · `GET /api/events/stats/trend` | 위험도·유형·상태별 통계(10초 캐시), 시간대별 추이(최대 168시간) | 조회자 이상 |
| 이벤트 | `GET /api/events/{id}/activities` | 처리 이력 | 조회자 이상 |
| 이벤트 | `PATCH /api/events/{id}/status` | 상태·담당자·종결 사유 변경 | 분석가·관리자 |
| 이벤트 | `POST /api/events/{id}/comments` | 코멘트 추가 | 분석가·관리자 |
| 이벤트 | `POST /api/events/bulk-status` | 여러 이벤트 상태 일괄 변경(최대 200건) | 분석가·관리자 |
| AI 분석 | `POST /api/events/{id}/analysis` · `POST /api/events/{id}/analysis/async` | AI 분석 실행(동기·비동기) | 분석가·관리자 |
| 작업 큐 | `GET /api/workqueue` | 내 미완료 건과 미할당 고위험 건 | 분석가·관리자 |
| 거래 | `GET /api/transactions` | 수집된 거래 조회. 전체 건수 없이 다음 페이지 여부(`last`)만 반환 | 조회자 이상 |
| 거래 | `GET /api/transactions/{id}` | 거래 상세 | 조회자 이상 |
| 지갑 | `GET /api/wallets/{address}` | 지갑 활동 요약 | 조회자 이상 |
| 지갑 | `GET /api/wallets/{address}/counterparties` | 거래 상대 상위 집계(기본 10개) | 조회자 이상 |
| 피드 | `GET /api/feed/recent-events` · `GET /api/feed/recent-transactions` | 최신 이벤트·거래 피드 | 조회자 이상 |
| 운영 | `GET /api/ops/overview` | 대시보드 지표(수집 지연, 처리량, 탐지율, 대응 대기 건수)와 시계열 | 조회자 이상 |
| 운영 | `GET /api/ops/pipeline` | 구성 요소별 파이프라인 상태 | 조회자 이상 |
| 탐지 규칙 | `GET /api/detection/rules` | 규칙과 임계값 | 조회자 이상 |
| 탐지 규칙 | `PATCH /api/detection/rules/thresholds` | 임계값 변경 | 관리자 |
| 예외 주소 | `GET /api/policy-suggestions` · `POST /api/policy-suggestions` | 탐지 예외 주소 제안 조회·등록 | 분석가·관리자 |
| 예외 주소 | `PATCH /api/admin/policy-suggestions/{id}` | 제안 승인·반려·해제 | 관리자 |
| 수집기 | `GET /api/collector/state` | 마지막 수집 블록 | 분석가·관리자 |
| 수집기 | `POST /api/collector/blocks/latest` · `POST /api/collector/blocks/{blockNumber}` | 최신 블록·지정 블록 수동 수집 | 관리자 |
| 운영 설정 | `GET /api/admin/operational-settings` · `PATCH /api/admin/operational-settings` | 자동 수집, 알림, 최소 위험 점수, 웹훅 설정 | 관리자 |
| 알림 | `GET /api/notifications/history` | 알림 전송 이력 | 분석가·관리자 |
| 제재 주소 | `GET /api/sanctions` | OFAC 제재 주소 동기화 상태 | 분석가·관리자 |
| 제재 주소 | `POST /api/sanctions/sync` | 제재 주소 수동 동기화 | 관리자 |
| 사용자 | `GET /api/users` · `POST /api/users` · `PATCH /api/users/{id}` · `POST /api/users/{id}/password-reset` | 계정 조회·생성·역할 변경·비밀번호 초기화 | 관리자 |
| 감사 로그 | `GET /api/audit-logs` | 관리 작업 변경 이력 | 관리자 |

## 비밀번호 초기화 요청

- **접수** 요청 본문은 `{"username":"analyst"}`입니다. 아이디는 필수이며 최대 100자입니다. 유효한 형식이면 계정의 존재 여부, 중복 및 요청 제한과 관계없이 `202 Accepted`와 빈 본문을 반환합니다. 대기 요청은 생성 후 24시간 뒤 만료됩니다.
- **목록** `200 OK`에 `id`, `username`, `displayName`, `status`, `createdAt`, `expiresAt`, `reviewedAt`, `reviewedBy`, `reviewNote`를 담은 배열을 반환합니다. 상태는 `PENDING`, `APPROVED`, `REJECTED`, `EXPIRED`, `CANCELLED`입니다.
- **승인** 요청 본문 없이 호출합니다. `200 OK`의 `{request, temporaryPassword}`에서 임시 비밀번호를 한 번 전달하며 응답에는 `Cache-Control: no-store`가 붙습니다. 기존 세션을 무효화하고 다른 대기 요청을 취소합니다. 사용자가 임시 비밀번호로 로그인하면 비밀번호를 변경할 때까지 업무 API 사용이 차단됩니다. 비밀번호 변경 성공 후 새 비밀번호로 다시 로그인합니다.
- **거절** 요청 본문은 `{}` 또는 `{"note":"본인 확인 불가"}`입니다. 메모는 선택이며 최대 500자입니다. `200 OK`에 처리된 요청을 반환합니다.
- **처리 충돌** 승인·거절 시 대상이 없으면 `404`, 이미 처리됐거나 만료됐으면 `409`입니다. 두 응답 모두 목록을 다시 조회해 현재 상태를 확인합니다.

관리자 본인 확인 및 임시 비밀번호 전달 방법은 [운영 절차](operations.md#비밀번호-초기화-요청-처리)를 참고하세요.
