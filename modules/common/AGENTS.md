# AGENTS.md — common

<!-- 이 모듈 지침의 원본. CLAUDE.md는 @AGENTS.md로 가져오고 GEMINI.md는 심볼릭 링크다. -->

`modules/common`은 모든 모듈이 소비하는 공유 라이브러리 (`jar`, `bootJar` 없음).
Base package: `com.media.bus.common`

## Auto-Configuration

`META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports` 등록. 소비 모듈은 컴포넌트 스캔 없이 모든 빈을 자동 수신한다.

| Auto-config 클래스 | 조건 | 등록 빈 |
|---|---|---|
| `CommonCoreAutoConfiguration` | `@ConditionalOnClass(Aspect.class)` | `TransactionalBulkheadAspect` |
| `CommonWebMvcAutoConfiguration` | Servlet 환경 | `ExceptionAdvisor` |
| `CommonLoggingAutoConfiguration` | Servlet 환경 | `MdcLoggingFilter` (requestId + memberId → MDC), `AccessLoggingFilter` |
| `CommonSwaggerAutoConfiguration` | `@ConditionalOnClass(OpenAPI)` | OpenAPI 문서 설정 |
| `CommonAsyncAutoConfiguration` | 항상 | `mdcTaskDecorator`(`@Async` 기본 실행기에 MDC 전파) |

보안 필터 체인은 등록하지 않는다. 체인은 `modules/app`의 `SecurityConfig` 하나뿐이다. 예전에 두던 "체인이 없으면 permitAll" 기본 체인은 `app` 체인이 빠졌을 때 인증 없이 열리는 구조라 지웠다.

## 소비 모듈 필수 설정

```yaml
hig:
  bulkhead:
    database-name: <name>   # resilience4j.bulkhead.instances 키와 일치해야 함
```

이름이 등록돼 있지 않으면 앱이 기동하지 않는다(`00271`). Resilience4j는 모르는 이름이면 기본값(동시 25)으로 새로 만들어 연결 풀 보호가 조용히 사라지기 때문이다.

## 응답과 예외

- 컨트롤러는 `ApiResponse<T>`를 직접 반환한다(`ApiResponse.success(data)`). 페이지는 `PageResult<T>`를 `data`로 넣고, 항목만 바꿀 때는 `PageResult.map { }`을 쓴다. 래핑 인프라(ResponseBodyAdvice)는 없다.
- **HTTP 상태는 예외가 갖는다**(`BaseException.httpStatus`): `BusinessException`은 `Result.httpStatus()`, 인증 401, 권한 403, `ServiceException`은 항상 500. `ExceptionAdvisor`와 `callProvider`가 이 값만 본다. `BaseException`은 추상 클래스라 직접 던지지 못한다.
- 저장소 연결 장애(`isStoreUnavailable`: 연결 실패, 시간 초과, SQLState `08*`·`57P01~03`)는 DB든 Valkey든 503 `00290`이다. 제약 위반·문법 오류는 500이다.
- `Retry-After`는 `BULKHEAD_FULL`(429)에만 붙는다.
- 오류 응답은 `ErrorView.of(status, result, path)`로 만든다(필터에서 쓰는 `app`의 `ErrorResponseWriter`도 같다).
- 새 예외는 `BaseException(result, cause)`를 상속하고 상태가 500이 아니면 `httpStatus`를 재정의한다. 예외 클래스에는 `message` 파라미터가 없고 메시지는 항상 `Result.message`다. 모듈별 Result enum과 코드 접두는 `docs/agents/rules.md`에 있다.

`Exception` catch-all은 Spring MVC가 원래 4xx로 처리하던 예외까지 먼저 잡는다. 클라이언트 오류 예외는 전용 처리기를 둬야 500이 되지 않는다(`ExceptionAdvisorRequestErrorTest`).

**예약된 Result 코드**: `00000`–`00299` (common 전용). 다른 모듈에서 사용 금지.


## 동시성 패턴

### TransactionalBulkheadAspect
모든 `@Transactional` 메서드와 `@Repository` 빈을 Resilience4j 세마포어 Bulkhead로 감싼다.
재진입 추적: `ScopedValue<Boolean>` — `ThreadLocal` 대체 금지.

**`REQUIRES_NEW`는 쓰지 않는다(`bus:no-requires-new`).** 바깥 트랜잭션의 DB 연결을 쥔 채 연결을 하나 더 꺼내는데, 재진입 추적 때문에 이 aspect가 퍼밋을 더 받지 않는다. 그래서 퍼밋 수만큼만 연결을 쓴다는 전제가 깨진다(커밋 뒤 콜백 `afterCommit`도 바깥 퍼밋 안에서 돈다).
따로 커밋해야 하는 작업(감사 로그 등)은 바깥 트랜잭션이 끝난 뒤(Facade 등)에 기본 `@Transactional` 메서드로 부른다. 트랜잭션을 겹치지 않고 순서대로 나누면 연결은 한 번에 하나만 쓴다.

### CommonAsyncAutoConfiguration
- `mdcTaskDecorator` — Spring Boot가 기본 `@Async` 실행기에 적용한다. 호출 시점 MDC를 실행 스레드로 넘긴다(`MdcContextUtil.wrap()`)
- 전용 실행기(CPU·IO)와 `@BoundedConcurrency`는 쓰는 곳이 없어 지웠다. `@Async`가 필요해지면 기본 실행기를 쓴다

## 진입점 입력 검증 (`InputValidator`)

모듈 간 호출은 HTTP가 아니라 같은 프로세스 안의 직접 호출이라 제공 모듈 컨트롤러의 `@Valid`가 실행되지 않는다.
다른 모듈이 부르는 Service·Facade 진입점에서 `InputValidator.validate(request)`로 DTO 제약을 실행한다.
실패하면 `BusinessException(CommonResult.VALIDATION_FAIL)`(400/`00260`, 기본 메시지)을 던진다.
`@Validated` 프록시 검증은 `ConstraintViolationException` 처리기가 없어 500이 되므로 쓰지 않는다.

## 객체 저장소 (`storage`)

S3 호환 저장소를 모듈마다 같은 방식으로 쓴다. 빈이 아니다.

- `ObjectStorage(properties, name, notConfigured, failed)` — presigned PUT·GET, HEAD, 범위 GET, 커밋 뒤 삭제와 오류 변환. 모듈의 저장소 클래스(`ContentStorage`, `CampaignStorage`)가 **`private` 필드로 갖는다. 상속하거나 밖으로 내보내지 않는다** — 키 접두사·크기·만료 검사는 모듈에 있고, `ObjectStorage`를 직접 부르면 그 검사를 비켜 간다(`CampaignStorageErrorTest`).
- `deleteAfterCommit(keys, findInUse)` — `findInUse`를 주면 묶음(1,000개)마다 삭제 요청 직전에 불러, 돌려준 키는 지우지 않는다. 확인에 실패하면 그 묶음을 지우지 않고 경고만 남긴다. 커밋 뒤 콜백이 아니라 콜백이 시작한 가상 스레드에서 부르므로, DB를 읽으면 자리를 따로 하나 얻는다.
- `ObjectStorageProperties` — 모듈의 `@ConfigurationProperties`(`content.storage`, `campaign.storage`)가 구현하는 인터페이스. 설정 키를 모듈별로 평평하게 유지한다.
- `ObjectStorageClientFactory` — `credentialsProvider`(키가 둘 다 비면 `DefaultCredentialsProvider`, 있으면 정적 키), `createClient`(체크섬 `WHEN_REQUIRED`, 호출 타임아웃), `createPresigner`(`browserEndpoint`).
- 키를 하나만 채우거나, 키가 비었는데 `allowDefaultCredentials`가 `false`(로컬 프로필)면 `configured`가 `false`다. 모듈은 호출 전에 자기 결과 코드로 거절한다(`W0016`, `G0010`).
- `signatureDuration` — presigned URL 서명 기간을 역할 임시 자격 증명의 만료 앞(여유 30초)까지로 줄인다. 응답의 만료 시각이 실제와 어긋나지 않는다.
- 버킷·접근 권한·공개 여부는 모듈이 정한다. 공개 이미지(`content`)와 비공개 보고서·소재(`campaign`)는 버킷을 나눈다.

## Exposed 기본 엔티티

JPA 대신 Exposed DAO 패턴을 사용한다. Table object와 Entity class를 분리하여 정의한다.

- `BaseEntity` / `BaseTable` — UUID PK. DAO와 DSL insert 모두 기본값이 UUIDv7이다
- `DateBaseEntity` / `DateBaseTable` — 위 + `createdAt`/`updatedAt` 감사 필드. **`updatedAt`은 DAO로 고친 행이 flush될 때 자동으로 바뀐다.** 엔티티에서 직접 넣지 않는다(직접 넣으면 그 값이 저장된다). DSL `update`는 자동으로 바뀌지 않으므로 필요하면 `it[updatedAt] = seoulNow()`를 넣는다. flush 전에 엔티티를 읽으면 옛 값이다
- `Table.createdAtColumn()` — `updated_at`이 없는 이력성 테이블의 `created_at` 칸

UUID v7은 시간 정렬 가능한 monotonically increasing UUID. B-tree 인덱스 친화적, Virtual Thread 안전.

## 공용 함수

새 코드는 아래 함수를 쓴다. 모듈마다 같은 코드를 다시 만들지 않는다.

| 위치 | 함수 | 쓸 때 |
|---|---|---|
| `persistence` | `flushTranslating(SQLSTATE_UNIQUE_VIOLATION, onViolation)` | 쌓인 DAO 쓰기를 내보내며 제약 위반을 업무 예외로 바꿀 때 |
| `persistence` | `translating(sqlState, onViolation) { }` | DSL 쓰기나 직접 flush하는 블록의 제약 위반을 바꿀 때 |
| `persistence` | `containsPattern(text)`·`startsWithPattern(text)` | LIKE 검색. 검색어의 `%`·`_`를 글자로 다룬다 |
| `time` | `SEOUL_ZONE`·`seoulNow()` | 서울 기준 현재 시각 |
| `web/wrapper` | `PageWindow.of(page, size)` | 페이지 번호(0 이상)·크기(1~100) 보정과 `offset` |
| `ratelimit` | `RedisRateLimiter(redisTemplate, keyPrefix, unavailable)` | Redis 호출 제한. 한도 0 이하는 제한 없음이다. 쓰는 모듈이 `spring-boot-starter-data-redis`를 선언한다 |

테스트 도우미는 `src/testFixtures`(`com.media.bus.common.test`)에 있다. 쓰는 모듈은 `testImplementation(testFixtures(project(":modules:common")))`를 넣는다. `LogCapture.of(클래스) { }`는 로그 이벤트를 모으고, `PostgresTestDatabase.create(환경변수 접두사, DB 이름, changelog)`는 `*PostgresIT`용 DB를 만든다. 이름 뒤에 임의 값이 붙어 동시에 돌려도 겹치지 않고, `close()`나 JVM 종료 때 지운다. 나머지 changelog를 나중에 적용할 때는 `migrate(changelog)`를 부른다. 실행 방법은 `docs/agents/integration-tests.md`.

## 로깅

- **Log4j2** + **LMAX Disruptor 4.0** — `AsyncRoot` 락프리 비동기 로깅 (Virtual Thread 핀닝 방지)
- **`MdcLoggingFilter`** — 모든 필터 중 가장 바깥(`HIGHEST_PRECEDENCE + 10`)에서 돈다. Spring Session 필터와 세션 저장소 장애 필터가 남기는 로그에도 `requestId`가 붙어야 하기 때문이다(`MdcFilterOrderTest`). `X-Request-ID` 헤더는 영숫자·`.`·`_`·`-` 64자 이내일 때만 쓰고 아니면 새로 만든다. `requestId` MDC 주입, 요청 끝에 `requestId`·`memberId` 제거. `memberId`는 `app` 인증 필터가 로그인 세션 확인 후 `MDC_MEMBER_ID`로 넣는다(헤더를 읽지 않는다)
- **개인정보를 로그에 남기지 않는다.** 이름·연락처·이메일·메모를 주고받는 API를 만들면 `AccessLoggingFilter.PERSONAL_DATA_PATHS`에 경로를 추가한다(`app`의 `PersonalDataPathCoverageTest`가 빠진 경로를 찾는다). 판정은 디코딩한 경로로 한다. 값 가림은 `LogMasker`가 한다. 그 경로는 4xx·DEBUG에서도 본문을 남기지 않고 쿼리 값을 `***`로 가린다

- **`AccessLoggingFilter`** — `ACCESS` 줄에 상태 코드·소요 시간·`ip=`(신뢰 프록시를 반영한 `remoteAddr`)를 남긴다. 1초 이상이면 WARN과 `SLOW`, 예외가 필터 밖으로 나가면(응답 본문을 쓰다 난 예외 포함) 상태 코드 대신 `EXCEPTION(종류)`다
- **요청 밖 작업**(`@Scheduled` 등)은 `MdcContextUtil.withJob("이름") { }`로 감싼다. `requestId` 칸에 `이름-난수`가 들어가 한 실행의 로그가 묶인다
- **로그 수준** — 클라이언트가 반복해서 만들 수 있는 상황(4xx, 429)은 스택트레이스 없이 WARN, 서버 잘못·장애·데이터 불일치는 예외 객체와 함께 ERROR다. 4xx 상황에는 `BusinessException`을 쓴다(`ServiceException`은 500 + ERROR)

MDC는 ThreadLocal 기반이므로 새 스레드에서 자동 전파 안 됨.
`@Async` 메서드는 `mdcTaskDecorator`가 자동 처리. 수동 스레드 생성(`Thread.ofVirtual()` 포함) 시 `MdcContextUtil.wrap()` 사용.

로그 포맷: 모든 프로파일에서 Docker logs로 바로 읽을 수 있는 플레인 패턴 출력
