🍀 팀 스킬 **장애 원인 분석** · 지표 → DB → 로그 → 최근 변경 순서로 확인 (운영은 읽기만)

**3줄 요약**
1. 운영 `GET /submissions.html` 500의 원인은 로컬에서 재현한 세션 속성 중복 INSERT가 **아닙니다**. 운영 에러 42건은 모두 세션을 조회하는 `SELECT … FROM SPRING_SESSION … WHERE S.SESSION_ID = ?` 쿼리에서 난 `invalid byte sequence for encoding "UTF8": 0x00`입니다. 코드 위치는 추가 확인이 필요합니다(저장소에 Java 소스가 없음).
2. 근거: `logs/prod.log`(12-26 09:00~12:00 UTC)에서 중복 키 에러는 **0건**, 0x00 에러는 **42건**이고, `/submissions.html` 500 42건과 시각이 1:1로 맞습니다. 500은 8~30ms로 끝나 200(8~119ms)보다 빠르므로, 세션을 읽는 첫 단계에서 실패한 것으로 보입니다.
3. 다음: 세션 쿠키 이름을 `JSESSIONID`에서 다른 이름으로 바꾸는 것이 가장 유력한 해결책입니다(코드·배포는 사람 승인 필요). 먼저 실패한 요청의 쿠키 값을 직접 확인해 가설을 증거로 굳혀야 합니다.

| 근거 | 로컬 재현 (`local-repro.log`) | 운영 (`prod.log`) |
|---|---|---|
| 에러 종류 | `DuplicateKeyException` (`spring_session_attributes_pk`) 1건 | 같은 에러 **0건** / `DataIntegrityViolationException … 0x00` **42건** |
| 실패한 SQL | `INSERT INTO SPRING_SESSION_ATTRIBUTES` | `SELECT … WHERE S.SESSION_ID = ?` |
| 발생 조건 | 같은 세션으로 0.01초 간격 20번 연타 | 수 분 간격으로 흩어져 발생 (예: 09:04:23, 09:08:57, 09:09:17, 09:13:25) |
| `/submissions.html` 결과 | 20번 중 500 1건 | 70건 중 500 **42건(60%)**, 200 28건 |
| 다른 경로 | — | `/`, `/login`, `/masters.html`, `/api/*`는 500 0건 |

**유력한 원인 (가설, 직접 증거는 아직 없음)**
- 정황 1: 커밋 `ebf2907`(12-20)에서 세션 저장소를 Tomcat 메모리에서 Spring Session JDBC로 바꿨는데, 쿠키 이름은 `JSESSIONID` 그대로 뒀습니다(`src/main/resources/application.yaml:10`).
- 정황 2: Spring Session의 기본 `DefaultCookieSerializer`는 쿠키 값을 Base64로 디코딩해서 세션 ID로 씁니다. 전환 전에 Tomcat이 발급한 `JSESSIONID`(16진수 문자열)가 브라우저에 남아 있으면, 이 값이 디코딩되면서 깨진 바이트가 나옵니다. 그 안에 0x00이 섞이면 PostgreSQL이 text 파라미터를 거부하고, 그 결과가 지금 보이는 에러 메시지와 같습니다.
- 이 가설은 "연타할 때만"이 아니라 "옛 쿠키를 가진 사용자가 들어올 때마다" 나는 지금의 발생 양상과 맞습니다.

**다른 원인 후보**
- 세션 속성 동시 INSERT 경합: 아닙니다. 운영에서 0건이고, 운영 500은 연속 요청이 아니라 수 분 간격으로 흩어져 있습니다. 연타라는 인위적인 조건에서만 나는 별개의 문제이고, 운영 500의 원인은 아닙니다.

**조치 제안 (모두 사람 승인 필요)**
- 즉시: 쿠키 이름을 바꿉니다(예: `server.servlet.session.cookie.name: SESSION`). 옛 `JSESSIONID`를 무시하게 되므로 사용자는 한 번 다시 로그인합니다. 되돌리려면 설정을 원래대로 돌리면 됩니다.
- 대안: `CookieSerializer` 빈에서 `setUseBase64Encoding(false)`를 설정하거나, 깨진 세션 ID를 만나면 새 세션으로 처리하게 합니다.
- 별도 과제: 로컬에서 재현한 중복 INSERT는 운영 영향이 없으니 우선순위를 낮춰 따로 봅니다.

**추가 확인 필요**
- 직접 증거: 500이 난 요청의 `Cookie` 헤더 값을 확인해야 합니다. 지금 access 로그에는 쿠키가 남지 않습니다. 브라우저 개발자 도구로 값을 보거나, 쿠키 길이와 형식만 로그에 남겨 보는 방법을 제안합니다. 로컬에서 16진수 32자짜리 `JSESSIONID`를 수동으로 넣고 `/submissions.html`을 호출해 같은 0x00 에러가 나는지 보면 바로 확인할 수 있습니다.
- 전환(12-20) 전의 정상 구간 로그가 없어서 전후 비교를 못 했습니다. 받아 둔 로그는 12-26 09:00~12:00 UTC 3시간뿐입니다.
- 왜 `/submissions.html`에서만 세션을 조회하는지(다른 페이지는 세션을 안 읽는지)는 확인하지 못했습니다. 저장소에 Java 소스가 없습니다.
- DB: 지금 `spring_session` 테이블은 0행이라 저장된 세션 ID 형식으로는 근거를 얻지 못했습니다. 지표(Prometheus)는 설정 정보가 없어 보지 못했습니다.

**3줄 요약**
1. 운영 500의 원인은 중복 INSERT가 아닙니다. 세션 조회 SQL의 `invalid byte sequence … 0x00` 에러이고, 위치는 추가 확인이 필요합니다.
2. 운영 로그에서 중복 키 에러 0건, 0x00 에러 42건이며 `/submissions.html` 500 42건과 1:1로 일치합니다.
3. 쿠키 이름을 `JSESSIONID`로 유지해 옛 Tomcat 쿠키가 깨진 세션 ID로 쓰인다는 가설이 가장 유력합니다. 쿠키 값을 직접 확인한 뒤 쿠키 이름을 바꾸는 것을 승인해 주세요.
