# 자주 나는 원인 (Java/Spring)

증상만 보고 고치지 말고, 아래에서 원인 후보를 고른 뒤 확인한다.

| 증상 | 자주 있는 근본 원인 | 확인 방법 |
|---|---|---|
| `NullPointerException` (언박싱 줄) | `Map<Long, …>`에 `int`/`Integer` 키로 조회(박싱 타입 불일치), 없는 키 조회, 초기화 순서 | 키 타입과 실제 넣은 키를 출력 |
| `NullPointerException` (필드) | 생성자 주입 누락, `@Autowired` 필드를 `new`로 만든 객체에서 사용, JSON 필드 이름 불일치 | 객체를 누가 만들었는지 추적 |
| `LazyInitializationException` | 트랜잭션 밖(컨트롤러, 직렬화)에서 지연 로딩 | 조회 메서드의 트랜잭션 범위, 페치 조인 여부 |
| `@Transactional`이 안 먹음 | 같은 클래스 안 호출(프록시를 안 거침), private 메서드, 체크 예외는 기본 롤백 안 함 | 호출 경로, `rollbackFor` |
| 값이 가끔 틀림 | `==`로 `Long`/`String` 비교(-128~127만 같음), `double` 금액 계산, 공유 가변 필드(싱글턴 빈의 필드) | 비교 연산자, 빈 스코프 |
| 날짜가 하루 어긋남 | 시간대(`LocalDateTime` vs `ZonedDateTime`, 서버·DB 시간대), 경계 `<` vs `<=` | 시간대 설정, 경계값 테스트 |
| `400 Bad Request` | DTO 기본 생성자·setter 없음, 필드 이름·타입 불일치, `@Valid` 실패 | 요청 본문과 DTO 비교, 응답 메시지 |
| `500` + `DataIntegrityViolationException` | 유니크 제약 중복, NOT NULL 컬럼 누락, 길이 초과 | 실제 SQL과 스키마 |
| 테스트만 실패 | 테스트끼리 데이터 공유(순서 의존), 고정되지 않은 시각·난수, 프로필 설정 차이 | 테스트 하나만 실행해 보기 |
| 빌드 실패 | 의존성 버전 충돌, Java 버전 불일치, 생성된 코드(QueryDSL·MapStruct) 오래됨 | `./gradlew dependencies`, `clean build` |
