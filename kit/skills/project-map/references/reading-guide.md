# 코드에서 구조 근거 찾기

언어·프레임워크별로 진입점과 연결을 찾는 방법. 찾은 줄은 근거 표에 `파일:줄`로 남긴다.

## Java / Spring
| 찾을 것 | 검색어 (`grep -rn`) |
|---|---|
| HTTP 진입점 | `@RestController`, `@Controller`, `@RequestMapping`, `@GetMapping`, `@PostMapping` |
| 스케줄·배치 | `@Scheduled`, `implements Job`, `@StepScope` |
| 메시지·이벤트 수신 | `@KafkaListener`, `@RabbitListener`, `@EventListener`, `@TransactionalEventListener` |
| 이벤트·메시지 발행 | `ApplicationEventPublisher`, `publishEvent(`, `KafkaTemplate`, `RabbitTemplate` |
| 외부 HTTP 호출 | `RestClient`, `RestTemplate`, `WebClient`, `@FeignClient`, `HttpClient` |
| 저장소 | `@Entity`, `@Table(name`, `extends JpaRepository`, `@Mapper`, `JdbcTemplate` |
| 캐시 | `@Cacheable`, `RedisTemplate`, `CacheManager` |
| 트랜잭션 경계 | `@Transactional` (흐름도에 표시) |
| 설정 | `application.yml`/`.properties`의 `datasource`, `*.base-url`, `kafka.bootstrap` 키 이름만 |

## Node / TypeScript
| 찾을 것 | 검색어 |
|---|---|
| HTTP 진입점 | `app.get(`, `router.post(`, `@Controller(` (NestJS), `export async function GET` (Next.js) |
| 외부 호출 | `fetch(`, `axios.`, SDK 클라이언트 생성 |
| 저장소 | `prisma.`, `new Pool(`, `mongoose.model(`, TypeORM `@Entity` |
| 메시지 | `kafkajs`, `amqplib`, `bullmq` |

## Python
| 찾을 것 | 검색어 |
|---|---|
| HTTP 진입점 | `@app.get(`, `@router.post(`, `urlpatterns`, `@api_view` |
| 외부 호출 | `requests.`, `httpx.`, SDK 클라이언트 |
| 저장소 | `models.Model`, `declarative_base`, `Session(`, `psycopg` |
| 작업 큐 | `@celery.task`, `@shared_task` |

## 쓰지 않는 의존성 가려내기
1. 빌드 파일(`build.gradle`, `pom.xml`, `package.json`, `requirements.txt`)의 주요 라이브러리를 적는다
2. 라이브러리마다 대표 클래스·함수 이름을 코드에서 검색한다 (예: data-redis → `RedisTemplate|@Cacheable|RedisConnectionFactory`)
3. 사용처가 0이면 그림에 넣지 않고 "그림에서 뺀 것: 의존성만 있고 사용 코드 없음"으로 적는다

## 흐름 따라가기 요령
- 진입점 메서드에서 시작해 **실제 호출 줄**만 따라간다. 인터페이스면 구현체를 찾아 들어간다
- 같은 클래스 안 메서드 호출은 상자를 늘리지 않는다
- 비동기 지점(이벤트 발행 → 리스너, 메시지 발행 → 컨슈머)은 흐름도에서 따로 표시한다 (`-)` 화살표 또는 `Note`)
- 예외로 끊기는 분기(결제 실패 등)는 `alt`/`opt` 블록으로 하나만 보여 준다
