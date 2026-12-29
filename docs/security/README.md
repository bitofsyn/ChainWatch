# 보안 점검

Trivy의 `Fail on findings` 단계가 실패하면 Security → Code scanning에서 발견 항목의 패키지명, 설치 버전, 수정 버전을 확인합니다. 의존성을 업데이트한 뒤에는 같은 이미지 검사 작업이 통과했는지 확인합니다.

OWASP Top 10(2025)을 기준으로 자동 점검을 돌리고, 찾은 취약점과 고친 과정을 기록합니다.

## 무엇을 어떻게 점검하나

| 항목 | 자동 점검 | 사람이 확인할 부분 |
|---|---|---|
| A01 접근 제어 | `EndpointAccessPolicyTest`: 등록된 API 전부를 로그인 없이, 조회자로 호출해 거절되는지 확인 | 같은 역할끼리 남의 데이터를 볼 수 있는지 |
| A02 보안 설정 오류 | ZAP(실행 중인 앱), Trivy(Dockerfile), `headers.test.js`(CSP) | Cloudflare·Render·홈서버 설정 |
| A03 소프트웨어 공급망 | Trivy(의존성·이미지), Dependabot, Actions를 커밋 해시로 고정 | 새 의존성을 들일지 여부 |
| A04 암호화 실패 | CodeQL, Trivy(비밀값) | 키 교체, 저장 데이터 암호화 |
| A05 인젝션 | CodeQL, ZAP | |
| A06 안전하지 않은 설계 | 없음 | 요청 제한, 업무 흐름 악용 |
| A07 인증 실패 | 인증·세션 테스트 | 로그인 정책 |
| A08 무결성 실패 | CodeQL(워크플로), Actions 해시 고정 | 배포 권한 |
| A09 로깅·알림 실패 | 감사 로그 테스트 | 알림이 실제로 도착하는지 |
| A10 예외 처리 | `InvalidInputTest`: 본문을 받는 API 전부에 깨진 입력을 보내 500이 나오지 않는지 확인, ZAP | |

지금까지 찾아 고친 문제는 [취약점 기록](findings.md)에 있습니다.

자동 점검이 통과했다고 Top 10 전체가 안전하다는 뜻은 아닙니다. A06처럼 도구로 찾기 어려운 항목은 사람이 봐야 합니다.

## 언제 도나

| 워크플로 | 시점 | 실패 기준 |
|---|---|---|
| [`security.yml`](../../.github/workflows/security.yml) | PR, `main` 푸시, 매주 월요일 06:00 | Trivy: 수정 버전이 있는 High 이상. CodeQL: 결과를 Code scanning에 표시 |
| [`security-zap.yml`](../../.github/workflows/security-zap.yml) | 매주 월요일 06:30, 점검 설정이 바뀐 PR | Medium 이상 |

ZAP은 CI가 띄운 컨테이너만 공격하고 운영 사이트는 건드리지 않습니다. 로그아웃처럼 점검을 끊는 API와 외부 서버를 부르는 API는 대상에서 뺐습니다.

저장소와 Actions 로그가 공개라 로그에는 건수만 남깁니다. 상세 결과는 **Security → Code scanning**에서 봅니다(쓰기 권한 필요).

## 취약점이 나오면

1. 실제로 영향을 받는지 확인합니다. 쓰지 않는 기능의 취약점일 수 있습니다.
2. 고칩니다. 라이브러리 버전만 따로 올렸다면 `backend/build.gradle.kts`에 이유가 남습니다. Spring Boot를 올릴 때 필요 없어진 줄은 지웁니다.
   OS 패키지라면 해당 Dockerfile의 `OS_PATCH_DATE`를 오늘 날짜로 바꿔 패치를 다시 받습니다.
3. 고칠 수 없으면 [`.trivyignore.yaml`](../../.trivyignore.yaml)에 이유와 재검토 날짜를 적습니다. 날짜가 지나면 점검이 다시 실패합니다. ZAP 결과는 `zap-to-sarif.py`의 `ACCEPTED`에 적습니다.
4. 다시 생기지 않게 막을 테스트나 점검을 추가합니다.
5. **운영에 배포한 뒤** [취약점 기록](findings.md)에 발견 방법, 실제 영향, 수정, 재발 방지를 기록합니다. 고치지 않은 취약점은 공개 저장소에 적지 않습니다.
