# AGENTS.md — app

<!-- 이 모듈 지침의 원본. CLAUDE.md는 @AGENTS.md로 가져오고 GEMINI.md는 심볼릭 링크다. -->

`modules/app`은 모듈러 모놀리스의 **유일한 실행 모듈**이다(포트 8080, Actuator `127.0.0.1:8081`).
iam·stop·reservation·content·settlement·campaign 도메인 모듈을 한 JVM에서 띄우고, 보안 필터 체인·통합 설정·모듈 간 포트 어댑터를 둔다.
도메인 로직은 두지 않는다.

Base package: `com.media.bus.app` (진입점 `com.media.bus.BusApplication`)

## Build

```bash
./gradlew :modules:app:test
./gradlew :modules:app:bootJar        # modules/app/build/libs/app.jar
./gradlew :modules:app:bootRun --args='--spring.profiles.active=local'
./gradlew generateAllOpenApiDocs      # openapi 프로필(H2, 127.0.0.1:8090)로 띄워 통합 명세 생성
```

## 구성

| 위치 | 역할 |
|---|---|
| `BusApplication` | 스캔 범위를 `app`·`iam`·`stop`·`reservation`·`content`·`settlement`·`campaign`으로 한정. `common`·`auth-contract`는 자동 구성으로만 빈 등록 |
| `security/SecurityConfig` | 단일 `SecurityFilterChain`. 인가 규칙은 `permitAll`이고 인증·경로 정책은 아래 필터가 한다. 인가(카테고리·권한)는 컨트롤러 `@Authorize` |
| `security/SessionAuthenticationFilter` | 예전 gateway 역할: 신뢰 헤더 제거, 라우트 허용 목록(밖이면 404), 공개 경로 정확 일치, `X-Site` 헤더 확인(없으면 403 `A0032`), 로그인 세션 확인(401 `A0031`), `/api/v1/admin` 사이트·회원 유형 검사(403), `MemberPrincipal`·MDC `memberId` 설정(403으로 막힌 요청의 로그에도 남게 회원을 확인한 직후에 넣는다). 회원 확인 중 `DataAccessException`은 그대로 던져 `SessionStoreFailureFilter`에 맡기고, 나머지는 `ExceptionAdvisor`가 응답한다 |
| `security/SiteSessionIdResolver` | `X-Site`에 맞는 쿠키에서만 세션 ID를 읽고 쓴다. 헤더가 없거나 공개 API면 찾지 않는다 |
| `security/SessionConfig` | Spring Session의 쿠키·JSON 저장 형식, 503 필터 등록 |
| `security/SessionStoreFailureFilter` | Valkey·DB 연결 장애를 401이 아니라 503 `00290`으로 응답(로그아웃 방지). 컨트롤러 안의 장애는 `ExceptionAdvisor`가 같은 코드로 응답한다. Spring Session 필터보다 바깥 |
| `security/InMemorySessionConfig` | Valkey 없이 띄우는 문서 생성·테스트 전용(`app.session.in-memory=true`). 운영에서 켜지 않는다 |
| `security/ApiPathPolicy` | 라우트 prefix·공개 엔드포인트(메서드+경로 정확 일치)·문서 경로·관리자 사이트 prefix(`ADMIN_SITE_PREFIXES`) 목록 |
| `security/CorsConfig` | 관리자 사이트 경로는 관리자 origin만 허용. 필터가 끝낸 413에도 헤더가 붙게 `CorsFilter`를 본문 제한 필터 바로 앞에도 등록한다 |
| `security/RequestBodyLimitFilter` | 본문이 1MB를 넘으면 413 `00283`. 나눠 보낸(chunked) 본문은 읽으면서 센다 |
| `security/RequiredDatabaseUsernameCheck` | `prod`에서 `DB_USERNAME`이 없으면 다른 빈을 만들기 전에 시작을 멈춘다. 그 밖의 프로필은 기본값 `postgres`를 쓴다 |
| `adapter/*` | 소비 모듈 포트 구현. 제공 모듈 Service·Facade 호출 + DTO 변환 + 예외 변환(`callProvider`) |
| `resources/application*.yml` | 설정은 여기에만 둔다(기본·`local`·`openapi`·`prod`) |
| `resources/db/changelog/db.changelog-master.xml` | 모듈별 master(iam → stop → reservation → content → settlement)를 include |

## 규칙

- **공개 경로를 추가하면** `ApiPathPolicy.PUBLIC_ENDPOINTS`에 메서드+정확한 경로로 넣는다. 접두 비교를 쓰지 않는다.
- **새 URL prefix**(`/api/v1/<new>`)를 만들면 `ApiPathPolicy.ROUTED_PREFIXES`에 넣는다. 안 넣으면 404다. 관리자 사이트에서만 부르는 prefix면 `ADMIN_SITE_PREFIXES`에도 넣는다(`X-Site` 검사와 CORS가 함께 쓴다).
- **`CorsFilter`를 빈으로 내놓지 않는다.** Spring Security가 `corsFilter` 이름의 빈을 찾으므로 `FilterRegistrationBean`으로만 등록한다.
- **시작할 때 검증하는 설정:** `cors.allowed-origin`(빈 값 금지), `reservation.hold`의 기간·유지 시간·묶음 크기, `content.inquiry`. 어긋나면 앱이 시작하지 않는다(`StartupSettingSpecTest`).
- **로그인 세션(Spring Session + Valkey)**
  - 세션을 읽거나 만드는 요청은 `X-Site: user|admin` 헤더가 필수다. 어느 쿠키를 쓸지 정하고, 다른 사이트는 붙일 수 없어 **CSRF도 막는다.** CORS 허용 origin을 `*`로 넓히면 이 방어가 깨진다.
  - 세션이 필요 없는 공개 API는 Valkey가 멈춰도 동작해야 한다. Spring Security·MVC가 내부에서 `getSession`을 부르므로 `SiteSessionIdResolver`가 `ApiPathPolicy.usesSession`으로 한 번에 막는다.
  - `repository-type: indexed`라 **Valkey가 꺼져 있으면 앱이 시작되지 않는다.**
  - ElastiCache처럼 `CONFIG` 명령을 막는 Valkey를 쓰면 `spring.session.data.redis.configure-action: none`으로 두고, 서버 파라미터에 `notify-keyspace-events=Egx`를 설정한다.
- **인증 필터를 빈으로 등록하지 않는다.** 빈이면 Spring Boot가 서블릿 필터로도 등록해 체인 밖에서 한 번 더 돈다.
- **어댑터**
  - 제공 모듈의 공개 진입점(Service·Facade)만 부른다. Facade가 있으면 Facade를 부른다(회원 재검증·정류소 결합·선점 캐시 해제 보존).
  - Repository·Exposed Entity·Table을 받지 않는다. `@Transactional`을 붙이지 않는다.
  - 호출은 `callProvider { }`로 감싼다: 4xx 예외는 그대로, 5xx 예외 → `ServiceException`(500/`00100`), `BulkheadFullException` → 429/`00270`. 기준은 예외 타입이 아니라 `BaseException.httpStatus`다.
  - 소비자의 문자열 코드값은 `parseCode`/`parseOptionalCode`로 enum 변환한다. `fromName`의 `null`을 필터로 넘기면 전체 조회가 되므로 반드시 400으로 바꾼다.
  - iam의 관리자 포트는 다루는 대상별로 나뉜다: 계약 `ContractAdminPort`, 예약 `ReservationAdminPort`, 판매 조건 `ContractPricingAdminPort`, 정류장 `StopAdminPort`, 부킹용 정류장 값 `BookingStopLookupPort`, 지역 `RegionLookupPort`. 새 메서드는 맞는 포트에 둔다.
  - DTO는 필드별로 명시 변환하고, enum은 `.name`(예전 JSON 직렬화 값)으로 옮긴다. 기본값이 있는 필드는 어댑터 테스트로 유지 여부를 고정한다.
- **프록시 뒤 클라이언트 IP:** `application.yml`이 `forward-headers-strategy: native`와 `remoteip.internal-proxies: ${TRUSTED_PROXIES:루프백}`를 둔다. 운영은 `docker-compose.yml`이 `TRUSTED_PROXIES`를 Caddy 컨테이너의 고정 IP 하나로 지정한다(사설 대역 전체 금지). 공개 문의 호출 제한이 `request.remoteAddr`를 쓴다.
- **로컬 저장소 설정:** `application-local.yml`은 운영 `CONTENT_STORAGE_*`·`CAMPAIGN_STORAGE_*`를 읽지 않고 `LOCAL_CONTENT_STORAGE_*`·`LOCAL_CAMPAIGN_STORAGE_*`(기본값은 로컬 RustFS 더미)만 읽는다. `allow-default-credentials: false`라 키를 빈 값으로 주면 미설정으로 보고, 기본 자격 증명 체인(개발자의 실제 AWS 키)을 쓰지 않는다(`LocalStorageProfileTest`).
- **요청 DTO의 생략 가능한 Boolean·List는 nullable로 둔다.** Jackson 설정이 Kotlin 기본값을 쓰지 않아 non-null 기본값 필드를 JSON에서 빼면 400이 된다. 기본값은 어댑터에서 채운다(`RequestBodyDeserializationTest`가 막는다).
- **Actuator**는 관리 포트(루프백)에만 있다. 공개 8080에서는 404다.

## 테스트

| 테스트 | 고정하는 것 |
|---|---|
| `BusApplicationContextTest` | 앱 전체 기동(H2, Redis 불필요): 빈 충돌, 포트당 어댑터 1개, 보안 체인 1개에 인증 필터 포함, 실제 매핑이 라우트 허용 목록 안, 8080/8081 포트 정책, 없는 경로 404 |
| `SessionAuthenticationFilterTest` | 헤더 위조 차단, 로그인 확인, `X-Site` 헤더, 관리자 경계, 라우트 허용 목록 |
| `SessionFilterErrorSpecTest` | 회원 확인 중 오류의 처리 위치, 403으로 막힌 요청의 MDC `memberId` |
| `web/RequestRejectionSpecTest` | 413·CORS 거절·preflight 응답의 상태와 CORS 헤더(실제 요청) |
| `configuration/StartupSettingSpecTest` | 잘못된 설정이면 시작 실패, DB 연결 대기 3초, 벌크헤드 이름과 풀 크기 |
| `SiteSessionIdResolverTest` | 사이트별 쿠키 선택, 쿠키 속성(`__Host-`·HttpOnly·Secure·Strict), 형식이 다른 세션 ID 거절 |
| `LoginSessionValkeyTest` | **실제 Valkey(Testcontainers, Docker 필요)** 로 로그인·로그아웃·강제 로그아웃·동시 로그인·장애(503) 확인. Docker가 없으면 건너뛴다 |
| `migration/ChangelogSchemaPostgresIT` | **실제 PostgreSQL**(`RESERVATION_IT_JDBC_URL`)의 빈 DB에 루트 master changelog 전체를 적용하고, 클래스패스에서 찾은 모든 Exposed Table과 칸 이름·null 허용을 대조. 새 Table은 저절로 들어간다. Table 없이 changelog에만 두는 표는 예외 목록에 이유와 함께 적는다 |
| `security/*RacePostgresIT`·`AdminMasterLockoutPostgresIT` | 실제 PostgreSQL에서 겹친 요청. DB는 `support/PostgresContextInitializer`가 컨텍스트마다 새로 만든다. 그중 셋은 컨텍스트와 DB를 함께 쓴다. `RemainingRequesterRacePostgresIT`만 고정 이름 DB(`remaining_requester_race_it`)를 지우고 다시 만들므로 같은 서버에서 동시에 두 번 돌리지 않는다 |
| `WebSurfaceArchitectureTest` | internal 매핑 0개, 관리자 핸들러 `@Authorize`, 관리자 전용 `@Authorize` 핸들러는 `/api/v1/admin` 하위에만, 신뢰 헤더 `@RequestHeader` 금지, OpenAPI 스키마 이름 중복 금지 |
| `ModuleBoundaryTest` | 도메인 모듈(iam·stop·reservation·content·settlement·campaign) 사이 Gradle 의존 금지 |
| `*AdapterTest` | DTO 변환(필드 누락, enum 문자열), 오류 변환. `IamContentAdminAdapterTest`는 content 어댑터(생략 Boolean·List 기본값, 메모 null 유지, 문의 삭제) |
| `web/ForwardedClientIpTest` | `X-Forwarded-For`는 신뢰 프록시(`TRUSTED_PROXIES`, 기본 루프백)가 보낼 때만 `remoteAddr`에 반영, 신뢰 밖 주소는 무시(`UntrustedForwardedClientIpTest`) |
| `security/MemberAccountProtectionTest` | 비활성·정지·탈퇴 회원의 401과 세션 삭제, 회원 정보 수정(이메일 변경 400, 전화번호 형식), 비밀번호 재설정 요청을 실제 DB(H2)로 확인. Redis·감사 로그는 `web/RedisAuditMockTestConfig`로 목 처리 |
| `security/PersonalDataPathCoverageTest` | 개인정보 필드를 주고받는 모든 핸들러가 접근 로그 가림 경로(`AccessLoggingFilter`)에 들어 있음. 예외 목록의 낡은 항목도 실패 |
| `web/RequestBodyDeserializationTest` | Spring이 쓰는 `JsonMapper`로 관리자 content 요청 DTO의 생략 필드 역직렬화, 모든 `@RequestBody` DTO에 null 아닌 기본값 필드가 없는지 검사 |

- **스프링 컨텍스트를 늘리지 않는다.** `@Import` 조합이나 `@TestPropertySource`가 다르면 앱이 한 벌 더 뜨고 끝날 때까지 메모리를 차지한다. 켜지 않으면 통과만 시키는 훅은 `support/PartnerApiTestConfig`에 넣고, 켠 테스트가 `@AfterEach`에서 끈다.
- 앱이 남기는 모든 로그에서 개인정보를 찾는 검증은 `support/AppLogs.kt`의 `logsOf { }`를 쓴다. 클래스 하나의 로그만 볼 때는 `common`의 `LogCapture`를 쓴다.
