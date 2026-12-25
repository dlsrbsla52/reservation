# 예약 시스템 개발 프로젝트

> **`Java 25 (LTS)`** · **`Spring Boot 4.1.2`** · **`Kotlin 2.3.20 (K2)`** 기반 **모듈러 모놀리스(Modular Monolith)**

## 시스템 아키텍처 (모듈러 모놀리스)

애플리케이션 하나(`app`, JVM 1개, 포트 8080)가 도메인 모듈 여섯 개를 함께 실행합니다. 도메인 모듈은 Gradle 모듈로 분리되어 있고 **서로 컴파일 의존하지 않습니다.** 모듈 사이의 호출은 소비 모듈이 정의한 **포트(인터페이스)** 를 `app`의 **어댑터**가 구현하는 방식으로만 연결됩니다.

> 2026-11 MSA(Spring Cloud Gateway + 서비스 3개, HTTP S2S 호출)에서 전환했습니다. 트래픽 대비 JVM 4개의 메모리 비용, S2S 부분 실패·오류 변환 관리, 배포 순서 맞추기 부담을 줄이기 위해서입니다. 스키마 분리·모듈 경계·URL 계약은 그대로 두어 다시 쪼갤 때 어댑터만 HTTP 구현으로 바꾸면 되게 했습니다. 배경과 단계: [`docs/modular-monolith-migration-plan.md`](docs/modular-monolith-migration-plan.md), 모듈 간 호출 대응표: [`docs/modular-monolith-s2s-mapping.md`](docs/modular-monolith-s2s-mapping.md)

| 모듈 | 종류 | 역할 |
|------|------|------|
| **app** | 실행 | 진입점(`BusApplication`), 단일 보안 필터 체인·세션 인증 필터, 통합 설정(`application*.yml`), Liquibase 루트 master, 모듈 간 포트 어댑터 |
| **iam** | 도메인 | 로그인 세션, 인증·인가, 회원 라이프사이클(가입·조회·수정·제재·탈퇴), 관리자 API |
| **stop** | 도메인 | 정류소·단가 관리, 서울 열린데이터광장 일괄 등록, 지도 조회 |
| **reservation** | 도메인 | 예약 생성·변경·취소, 정류소 광고면 선점, 계약 |
| **content** | 도메인 | 홈페이지 콘텐츠(포트폴리오·공지·FAQ·온라인 문의), 이미지 저장소(S3) |
| **settlement** | 도메인 | 판매자 수수료 월 정산(급여형 순위·요율 결정). HTTP API는 아직 없다 |
| **campaign** | 도메인 | 송출리포트·게첨 일정·소재. 지금은 키트 설정 변환기와 비공개 저장소(S3)만 있다 |
| **auth-contract** | 라이브러리 | `MemberPrincipal`, `LoginSite`, `@Authorize`·`@CurrentMember` |
| **common** | 라이브러리 | `ApiResponse`, 글로벌 예외 처리, Exposed 기반 엔티티, Bulkhead, 로깅, 진입점 입력 검증 |

```
                     ┌──────────────────────── app (8080) ────────────────────────┐
 Client ──HTTPS──▶   │ SecurityFilter → SessionAuthenticationFilter → Controller  │
                     │                                                            │
                     │   iam ──port──▶ adapter ──▶ stop / reservation / content   │
                     │   reservation ──port──▶ adapter ──▶ stop / iam             │
                     └───────────────┬───────────────────────────┬────────────────┘
                                     │ DataSource 1개             │
                          PostgreSQL (schema: auth·audit·stop·reservation·content·settlement)   Valkey
```

의존 방향:

```
app ──► iam, stop, reservation, content, settlement, campaign ──► auth-contract ──► common
도메인 모듈끼리는 서로 컴파일 의존 금지 (ModuleBoundaryTest)
```

## 기술 스택 요약

> Kotlin은 언어, JDK 25는 컴파일 타깃 + 런타임입니다. 두 축을 분리해서 선정 근거를 기록합니다.

| 레이어 | 선택 | 선정 이유 |
|--------|------|-----------|
| **언어** | Kotlin 2.3.20 (K2 컴파일러) | Null 안전성, `data class`, `sealed interface`, JDK API 직접 호출 가능 |
| **런타임/타깃** | JDK 25 (LTS, 2025-09) | Virtual Thread 핀닝 해소(JEP 491, JDK 24) + `ScopedValue` 정식 표준화(JEP 506, JDK 25) |
| **프레임워크** | Spring Boot 4.1.2 (Spring Framework 7) | Boot 4 BOM 통합, 최신 Auto-Configuration |
| **웹** | Spring MVC (Tomcat) + Virtual Thread | 블로킹 코드 그대로 높은 동시성 |
| **ORM** | Exposed 1.6.1 (DAO + DSL) | Kotlin 친화적 type-safe SQL, JPA 대비 가벼움 |
| **DB** | PostgreSQL 18.3 | DataSource 1개, 모듈별 schema 격리 (`auth`·`audit` / `stop` / `reservation` / `content` / `settlement`) |
| **캐시/세션** | Valkey 8.1.6 (Redis 호환) | Redis BSL 라이선스 회피, BSD-3-Clause |
| **인증** | Spring Session + Valkey (HttpOnly 쿠키) | 로그아웃·정지가 바로 적용되고, 서버를 늘려도 세션을 공유 |
| **회복성** | Resilience4j 2.4.0 (Bulkhead, Semaphore) | DB connection pool 고갈 사전 차단 |
| **로깅** | Log4j2 + LMAX Disruptor 4.0 | 비동기 락프리 로깅, Virtual Thread 핀닝 회피 |
| **API 문서** | springdoc-openapi 3.2.0 | 통합 OpenAPI 3 명세 + Swagger UI |
| **마이그레이션** | Liquibase | 모듈별 changelog를 루트 master가 include |
| **테스트** | JUnit 5 + MockK 1.13.10 + Kover 0.9.11 | Kotlin 친화적 Mock, 전 모듈 합산 커버리지 |
| **정적 검사** | forbiddenapis 3.11 + ktlint 1.8.0(전용 규칙 포함) | 금지 API와 코드 규칙을 빌드에서 강제 |
| **CI** | GitHub Actions | PR·main push마다 lint, 전체 테스트, 실행 JAR. 커버리지는 main push에서만 |
| **빌드/배포** | Gradle 9.9.0 (Kotlin DSL) + Docker BuildKit | 멀티 스테이지 + `--mount=type=cache` 캐시 마운트, 실행 이미지 1개 |

## 빌드와 실행

```bash
./gradlew clean build                                          # 전체 빌드 + 테스트
./gradlew check                                                # lint(forbiddenapis·ktlint) + 전체 테스트
./gradlew :koverLog                                            # 전 모듈 합산 커버리지
./gradlew :modules:app:bootJar                                 # modules/app/build/libs/app.jar
./gradlew :modules:app:bootRun --args='--spring.profiles.active=local'
```

로컬에서 앱을 직접 실행할 때는 인프라만 컨테이너로 올립니다. 비밀값(`POSTGRES_PASSWORD` 등)은 프로젝트 루트 `.env`에 둡니다(`.env.example` 참고, git 제외).

```bash
docker compose -f docker-compose-local.yml up -d database valkey
```

## API 문서 (Swagger UI)

> 통합 Swagger UI 하나를 제공합니다. **`local` 프로필에서만** 열리고, 기본(운영) 프로필에서는 404입니다.

| 대상 | Swagger UI | OpenAPI JSON |
|------|------------|--------------|
| 전체 API | http://localhost:8080/swagger-ui.html | http://localhost:8080/api-docs |

PostgreSQL·Redis 없이 명세 파일을 생성하려면 다음 태스크를 실행합니다. 앱을 `openapi` 프로필(H2 메모리 DB, `127.0.0.1:8090`)로 띄워 내려받습니다.

```bash
./gradlew generateAllOpenApiDocs   # → modules/app/build/docs/openapi/openapi.yaml
```

- 모듈이 합쳐지면서 같은 이름의 DTO가 한 명세에 섞이지 않도록 고유 스키마 이름을 붙였습니다(`AdminStopBoundsResponse` / `StopMapBoundsResponse` 등). `WebSurfaceArchitectureTest`가 스키마 이름 중복을 막습니다.

---

## Docker Compose 배포 및 로컬 통합 테스트

단일 서버 배포, 메모리 제한, 로컬 실행, 프론트엔드 확장 기준은 [Docker Compose 단일 서버 배포 가이드](docs/infra/docker-compose-deployment.md)를 참고합니다.

```bash
docker compose -f docker-compose-local.yml up --build -d   # 로컬 전체 스택
scripts/build-and-push.sh                                  # 운영: 맥에서 이미지 빌드·검사·ECR 푸시
scripts/deploy.sh <태그>                                   # 운영: 서버에서 블루그린 배포
```

### 구성 요약

| 컴포넌트 | 버전 | 포트 | 용도 |
|----------|------|------|------|
| app (운영은 `app-blue`·`app-green`) | — | 8080 (Actuator는 컨테이너 안 `127.0.0.1:8081`) | 전체 API. 운영 compose는 `mem_limit: 1g`, `-Xmx640m` |
| Caddy | 2.11.9 | 80 (운영만, CloudFront에서만 접속) | 블루그린 전환, 방문자 IP 전달 |
| PostgreSQL | 18.3 | 15433 (로컬만 노출) | 주 데이터베이스 (모듈별 schema 격리) |
| Valkey (Redis 호환) | 8.1.6 | 6379 (로컬만 노출) | 로그인 세션 / 캐시 / 분산 락 |

---

## 모듈 간 호출 (포트 · 어댑터)

모듈 사이에는 HTTP 호출이 없습니다. 같은 프로세스 안에서 포트 인터페이스를 통해 호출합니다.

| 포트 (소비 모듈) | 어댑터 (`app`) | 호출하는 제공 모듈 진입점 |
|------------------|----------------|---------------------------|
| `reservation…StopLookupPort` | `ReservationStopLookupAdapter` | `StopService` |
| `reservation…MemberLookupPort` | `ReservationMemberLookupAdapter` | `MemberService` |
| `iam.port.StopAdminPort` | `IamStopAdminAdapter` | `StopService`, `StopPriceService`, `StopMapQueryService`, `StopRegisterService`, `RegionService` |
| `iam.port.ContentAdminPort` | `IamContentAdminAdapter` | `PortfolioService`, `NoticeService`, `FaqService`, `InquiryService`, `ContentImageService` |
| `iam.port.ReservationAdminPort` | `IamReservationAdminAdapter` | `InternalContractFacade`, `ReservationFacade` |

```kotlin
// reservation 모듈 (소비자) — stop 을 모른다
interface StopLookupPort {
    fun getStopsByPks(pks: Collection<UUID>): List<StopInfo>
}

// app 모듈 (어댑터) — stop 의 공개 진입점을 호출하고 reservation DTO 로 변환한다
@Component
class ReservationStopLookupAdapter(private val stopService: StopService) : StopLookupPort {
    override fun getStopsByPks(pks: Collection<UUID>): List<StopInfo> {
        if (pks.isEmpty()) return emptyList()
        return callProvider { stopService.getBusStopsByIds(pks).map(::toStopInfo) }
    }
}
```

**규칙**
- 어댑터는 제공 모듈의 **공개 진입점(Service·Facade)** 만 부릅니다. Facade가 있으면 Facade를 불러 회원 재검증·정류소 결합·선점 캐시 해제 같은 업무 흐름을 건너뛰지 않습니다.
- 어댑터는 Repository·Exposed Entity를 받지 않고, `@Transactional`을 붙이지 않습니다. 트랜잭션은 제공 모듈 Service가 엽니다.
- 입력 검증은 제공 모듈 진입점에 있습니다(`common`의 `InputValidator`가 DTO의 Bean Validation 제약을 실행). 직접 호출에서는 컨트롤러 `@Valid`가 실행되지 않기 때문입니다.
- 오류 변환은 `callProvider { }`가 맡습니다: 4xx `BusinessException`은 그대로, `BulkheadFullException`은 429/`00270`, 그 밖의 서버 오류는 500/`00100`.
- HTTP internal API(`/api/v1/internal/**`)는 만들지 않습니다. `WebSurfaceArchitectureTest`가 매핑이 생기면 빌드를 실패시킵니다.

---

## 로그인 세션과 인증 아키텍처

로그인 정보는 서버(Valkey)에 두고, 브라우저에는 세션 ID만 **HttpOnly 쿠키**로 준다. 자바스크립트가 읽을 수 없어 XSS로 로그인을 빼 갈 수 없다.

| 사이트 | 쿠키 (HTTPS) | 안 쓰면 만료 | 최대 |
|--------|------|------|------|
| 일반 | `__Host-mbus_session` | 7일 | 30일 |
| 관리자 | `__Host-mbus_admin_session` (브라우저를 닫으면 삭제) | 30분 | 12시간 |

- 쿠키 속성은 `HttpOnly; Secure; SameSite=Strict; Path=/`다. 로컬(`COOKIE_SECURE=false`)에서는 `__Host-`와 `Secure`를 뗀다.
- 유지 시간은 `application.yml`의 `auth.session`에서 바꾼다.
- 세션에는 회원 ID·유형·권한·사이트·기기 정보만 JSON 문자열로 저장한다.

### 인증 흐름

```
[로그인]
  Client → POST /api/v1/auth/login  (X-Site: user)
         → iam: 아이디·비밀번호 확인 → 이전 세션 삭제 → 새 세션을 Valkey에 저장
         → Set-Cookie: 세션 ID

[인증이 필요한 API 호출]
  Client → 쿠키(자동) + X-Site: user | admin
         → SessionStoreFailureFilter: Valkey 장애면 503
         → SessionRepositoryFilter(Spring Session): X-Site 에 맞는 쿠키로 세션 조회 준비
         → StrictHttpFirewall: `;`, `%2F`, `//`, `..` 경로 거절(400)
         → CorsFilter: preflight 처리
         → SessionAuthenticationFilter
              1. 신뢰 헤더(X-User-* 등 6개) 제거 — 클라이언트가 보낸 회원 헤더는 무시
              2. 허용 prefix 밖 → 404
              3. X-Site 헤더 없음 → 403 A0032 (CSRF 방어)
              4. 세션 확인. 5분마다 DB에서 회원 상태·권한을 다시 확인 → 로그인 아님 401 A0031
              5. /api/v1/admin/** → 관리자 사이트 + 관리자 회원 유형이 아니면 403
              6. MemberPrincipal 을 request attribute 로, 회원 ID 를 MDC 로
         → AuthorizeHandlerInterceptor: @Authorize 평가 → 권한 불일치 403
         → CurrentMemberArgumentResolver: @CurrentMember 파라미터 주입

[로그아웃·강제 로그아웃]
  로그아웃, 탈퇴·정지·비밀번호 변경·역할 변경 → Valkey에서 세션 삭제 → 다음 요청부터 바로 401
```

### CSRF 방어

쿠키는 브라우저가 자동으로 붙이므로, 다른 사이트가 몰래 보낸 요청을 두 겹으로 막는다.

1. `SameSite=Strict` — 다른 사이트에서 시작된 요청에는 쿠키가 붙지 않는다.
2. `X-Site` 헤더 필수 — 다른 사이트는 CORS에서 막혀 이 헤더를 붙일 수 없다. **CORS 허용 origin을 넓히면 이 방어가 깨진다.**

### Spring Security 설계 원칙

Spring Security는 **필터 체인·방화벽·CORS·세션 정책 등 인프라**로 쓰고, 인증·인가 판정은 커스텀 계층이 합니다.

```
SecurityFilterChain (app, 하나)
  ├─ StrictHttpFirewall / CorsFilter
  ├─ SessionAuthenticationFilter   인증 + 경로 허용 목록 + 사이트 구분 (예전 gateway 역할)
  └─ authorizeHttpRequests: anyRequest().permitAll()   (판정은 필터와 인터셉터가 끝낸다)
HandlerInterceptor
  └─ AuthorizeHandlerInterceptor + @Authorize           인가 (카테고리·권한·이메일 인증)
```

- **회원 정보는 로그인 세션에서만 만든다.** 예전 MSA는 gateway가 넣은 `X-User-*` 헤더를 하위 서비스가 그대로 믿었습니다. 모놀리스에서는 앱의 모든 핸들러가 8080에 열리므로 헤더 신뢰 경로(`MemberPrincipalExtractFilter`, 컨트롤러의 `@RequestHeader("X-User-Id")`)를 없앴습니다. 컨트롤러는 `@CurrentMember MemberPrincipal`로만 받습니다(`WebSurfaceArchitectureTest`가 강제).
- **인증 필터는 빈으로 등록하지 않는다.** 빈이면 Spring Boot가 서블릿 필터로도 등록해 체인 밖에서 한 번 더 돕니다.
- **관리자 API는 2중 방어.** 인증 필터의 사이트 검사 + 모든 관리자 핸들러의 `@Authorize`(테스트로 누락 방지).

**AOP 대신 HandlerInterceptor를 사용하는 이유**

AOP(`@Around`)는 내부적으로 `RequestContextHolder`(ThreadLocal 기반)를 통해 `HttpServletRequest`에 접근합니다. Virtual Thread 환경에서 `ThreadLocal` 사용을 지양하므로, `HttpServletRequest`를 직접 받는 `HandlerInterceptor`를 채택했습니다. `MemberPrincipal`도 SecurityContext(ThreadLocal) 대신 request attribute에 둡니다.

---

## 로깅 (Logging & MDC 전파)
> **Log4j2 + LMAX Disruptor** 비동기 로거를 사용합니다. 모든 환경에서 사람이 바로 읽을 수 있는 패턴 로그를 stdout으로 출력하며, Docker 로그 회전으로 디스크 사용량을 제한합니다.

### MDC 자동 주입 필드

| 필드 | 주입 주체 | 설명 |
|------|-----------|------|
| `requestId` | `MdcLoggingFilter` | HTTP 요청 단위 고유 ID. `X-Request-ID` 헤더가 영숫자·`.`·`_`·`-` 64자 이내면 그 값을, 아니면 새 UUID를 쓴다. 응답 헤더로도 반환. 스케줄러 등 요청 밖 작업은 `MdcContextUtil.withJob("이름")`이 `이름-난수`를 넣는다 |
| `memberId` | `SessionAuthenticationFilter` | 로그인한 회원 ID. 클라이언트 헤더로는 바뀌지 않는다. 요청 끝에 `MdcLoggingFilter`가 제거 |

### 실제 사용법

```kotlin
private val log = LoggerFactory.getLogger(MyService::class.java)

// 로그 호출만 하면 requestId, memberId가 자동으로 붙는다
log.info("처리 시작 — itemId={}", itemId)
log.error("처리 실패", exception)
```

### `@Async` 비동기 MDC 자동 전파

`@Async` 메서드는 별도 스레드에서 실행되어 MDC가 전파되지 않습니다. **`CommonAsyncAutoConfiguration.mdcTaskDecorator`**가 Executor 제출 시점의 MDC를 실행 스레드에 주입합니다(Spring Boot가 기본 `@Async` 실행기에 자동 적용).

### 수동 비동기 MDC 전파 (`CompletableFuture.runAsync` 등)

```kotlin
import com.media.bus.common.logging.MdcContextUtil

CompletableFuture.runAsync(MdcContextUtil.wrap {
    log.info("비동기 작업 — MDC 자동 전파됨")
})
```

### 로그 포맷

```text
2026-11-17 20:34:56.631 INFO  [tomcat-handler-26] [req:32d1c138-...] [user:01a1e949-...] c.m.b.c.l.AccessLoggingFilter - ACCESS GET /api/v1/member/me -> 200 (12ms) ip=203.0.113.7
```

- `MdcLoggingFilter`는 모든 필터 중 가장 바깥에서 돌아, 세션 저장소 장애처럼 바깥 필터가 남기는 로그에도 `requestId`가 붙습니다.
- 접근 로그는 상태 코드·소요 시간·클라이언트 IP를 남기고, 1초 이상이면 WARN과 `SLOW`로 표시합니다.
- 클라이언트가 반복해서 만들 수 있는 상황(4xx, 429)은 스택트레이스 없이 WARN, 서버 잘못·장애는 예외와 함께 ERROR입니다.

### 참조 파일

| 파일 | 역할 |
|------|------|
| `common/logging/MdcLoggingFilter.kt` | requestId MDC 주입, 요청 끝에 MDC 정리 |
| `app/security/SessionAuthenticationFilter.kt` | 로그인한 회원 ID → MDC `memberId` |
| `common/logging/MdcContextUtil.kt` | 수동 비동기 MDC 전파 유틸 (`wrap(Runnable)`), 요청 밖 작업 묶기(`withJob`) |
| `common/logging/AccessLoggingFilter.kt` | 접근 로그(상태 코드·소요 시간·IP·`SLOW`), 개인정보 경로의 본문·쿼리 가림 |
| `common/autoconfigure/CommonAsyncAutoConfiguration.kt` | `@Async` 기본 실행기용 MDC `TaskDecorator` |

## 관측성(Observability) 현황

> 단일 EC2의 메모리와 디스크 사용량을 우선해 별도 관측성 스택을 운영하지 않습니다.

| 영역 | 현재 운영 방식 |
|------|------------------|
| **로그** | Log4j2 패턴 stdout + Docker `json-file` 로테이션 |
| **요청 상관관계** | `requestId` MDC. 요청 하나가 한 프로세스 안에서 끝나므로 모듈을 넘나들어도 같은 ID가 유지된다 |
| **헬스체크** | Actuator `/actuator/health` — 관리 포트(컨테이너 안 `127.0.0.1:8081`)에서만. compose healthcheck가 사용 |
| **런타임 로그 레벨** | 관리 포트의 `/actuator/loggers` (공개 8080에서는 404) |
| **에러 수집** | 없음. Sentry Gradle 플러그인만 선언돼 있고(`apply false`) 적용하지 않았다 |

Prometheus, Tempo, Loki, Alloy, Grafana는 현재 Compose 구성에 포함하지 않습니다. 서비스 규모와 운영 요구가 커진 뒤 별도 인스턴스 또는 관리형 서비스로 재검토합니다.

## 디버깅 (Remote JVM Debug)

`docker-compose-local.yml`의 `app` 컨테이너는 JDWP를 **18080**으로 엽니다.

1. IntelliJ `Run/Debug Configurations` → **+** → **Remote JVM Debug**
2. **Host**: `localhost` / **Port**: `18080` / **Use module classpath**: `bus.modules.app.main`
3. `docker compose -f docker-compose-local.yml up -d` 후 Breakpoint를 걸고 디버그 실행 → `Connected to the target VM`

💡 기동 과정(빈 생성, 컨텍스트 초기화)을 디버깅하려면 `JAVA_TOOL_OPTIONS`의 `suspend=n`을 `suspend=y`로 바꿔 재시작합니다. IDE에서 `:modules:app:bootRun`을 직접 디버그 실행해도 됩니다.

## 주의사항
> 이 프로젝트는 Java Virtual-Thread를 기본 사양으로 간주합니다.\
> Virtual Thread 환경에서는 스레드에 종속적인 데이터를 다룰 때 `ThreadLocal` 사용을 지양하고 `ScopedValue`(JDK 25+) 사용을 권장합니다.\
> \
> Virtual Thread를 DB 커넥션과 1:1로 매핑하면 순식간에 connection pool이 고갈될 수 있습니다.\
> 이를 막기 위해 Resilience4j Bulkhead를 AOP로 **`@Transactional`** 을 얻는 모든 로직에 적용합니다(`TransactionalBulkheadAspect`).\
> \
> 모놀리스로 합치면서 **모든 모듈이 같은 `orderDatabase` 퍼밋(19, Hikari 풀 20 − 1)을 나눠 씁니다.** 예전처럼 서비스마다 따로 있던 격리는 없으므로, 정류소 조회 폭주가 예약 쓰기 퍼밋을 잠식할 수 있다는 점을 전제로 부하를 검증하십시오.

---

## 코드 구조와 규칙

### 계층

| 층 | 역할 |
|----|------|
| Controller | 요청 변환, `@Authorize`, `ApiResponse<T>` 반환 |
| Facade | 여러 Service·포트를 묶는 흐름, 감사 로그 기록 |
| Service | 입력 검증(`InputValidator`), 트랜잭션(`@Transactional`), 업무 규칙 |
| Repository | Exposed 쿼리 |
| 포트 → 어댑터(`app`) | 모듈 사이 호출, DTO·오류 변환 |

- Exposed Entity는 모듈 밖으로 나가지 않습니다. HTTP 응답과 포트는 DTO를 주고받고, 포트의 DTO는 소비 모듈이 정의합니다(enum은 문자열).
- 모듈 안에서는 Service가 Repository를 직접 씁니다.

### 도메인 모델

- 엔티티는 정적 팩토리(`create`)로 만듭니다.
- 상태는 엔티티 메서드로만 바꿉니다. `ReservationEntity.status`는 `private set`이고 `changeStatus()`가 상태·선점 만료·수정 시각을 함께 바꿉니다. 가능한 전이는 `ReservationStatus.canTransitionTo()`에 있습니다.
- 경우가 나뉘는 값은 `sealed interface`로 둡니다: 조회 조건 `StopSearchCriteria`(`ByPk`·`ByStopId`·`ByArsNo`·`ByStopName`), 정책 요율을 찾은 결과 `PolicyRate`(`Found`·`Missing`), 요율 결정 결과 `RateResolution`(`Resolved`·`OnHold`).
- 코드성 Enum은 `BaseEnum`을 구현하고 `fromName()`을 둡니다.

### 예외와 결과 코드

- 모듈마다 Result enum이 코드·메시지·HTTP 상태를 갖습니다.

  | 모듈 | enum | 접두사 |
  |------|------|--------|
  | iam | `AuthResult` | `A` |
  | stop | `StopResult` | `S` |
  | reservation | `ReservationResult`, `ContractResult` | `R`, `C` |
  | content | `ContentResult` | `W` |
  | settlement | `SettlementResult` | `P` |
  | campaign | `CampaignResult` | `G` |
  | 공통 | `CommonResult` | 숫자 5자리 |

- 4xx는 `BusinessException(XxxResult.Y)`, 5xx는 `ServiceException(XxxResult.Y)`로 던집니다. 예외 메시지 문자열(`error()`·`require {}` 포함)은 lint가 막습니다.
- `ExceptionAdvisor`가 모든 예외를 `code`·`message` 형식으로 응답합니다.
- 4xx·429는 스택트레이스 없이 WARN, 5xx는 예외와 함께 ERROR로 남깁니다.
- 모듈 경계는 `callProvider`가, 서울 공공 API는 `SeoulBusApiClient`가 예외를 바꿉니다. 공공 API 호출 주소에는 키가 들어가므로 원래 예외를 로그와 원인에 넘기지 않습니다.

### 트랜잭션

- `@Transactional`은 Service의 public 함수에 둡니다. private 함수와 같은 클래스 안 호출에 붙이는 것은 lint가 막습니다.
- `TransactionalBulkheadAspect`가 트랜잭션을 여는 호출의 동시 실행 수를 제한합니다(커넥션 풀 20, 퍼밋 19).
- 감사 로그는 업무 트랜잭션이 끝난 뒤 Facade에서 별도 트랜잭션으로 씁니다. 기록에 실패해도 업무 결과는 그대로입니다(`AuditLogService`).
- 의존성은 생성자로 주입하고, 설정값은 `@ConfigurationProperties` data class로 받습니다.

### Valkey 사용처

| 용도 | 키 | 만료 | Valkey 장애 시 |
|------|----|------|----------------|
| 로그인 세션 (Spring Session) | Spring Session 기본 | 일반 7일·관리자 30분(미사용 기준) | 로그인이 필요한 API는 503, 공개 API는 동작 |
| 예약 선점 게이트·점유 캐시 | `reservation:hold:*` | 5초 / 30초 | 통과(정합성은 DB 제약) |
| 정류소 일괄 등록 락 | `stop:bulk-register:lock` | 30분 | — |
| 이메일 인증·비밀번호 재설정 토큰 | `email-verify:*`, `password-reset:*` | 발급 시 지정 | — |
| 호출 제한 | 로그인·아이디 찾기·공개 문의 | 창 길이 | — |

- 일회용 토큰은 `getAndDelete`로 확인과 동시에 지웁니다.

### DB 제약·잠금·인덱스

| 대상 | 방식 |
|------|------|
| 광고면당 진행 중 예약 1건 | 부분 유니크 인덱스 (`WHERE status IN ('PENDING','CONSULTING')`). 위반은 409 `R0007` |
| 계약 기간 겹침 | 제외 제약 |
| 예약 상태 변경 | 대상 행 `SELECT ... FOR UPDATE` |
| 회원별 동시 예약 | `pg_try_advisory_xact_lock`. 잡지 못하면 409 `R0014` |
| 선점 만료 배치 | `FOR UPDATE SKIP LOCKED`, 100건씩 |
| 지도 범위 조회 | `(y_crd, x_crd)` 복합 인덱스 `idx_stop_coord` |
| 정류소 ID·정류장 번호 형식 | CHECK 제약(9자리·5자리). 코드의 패턴과 일치하는지 `StopChangelogPatternTest`가 확인 |

- 다른 모듈의 데이터는 포트의 묶음 조회(`getStopsByPks`)로 한 번에 가져옵니다.
- 정류소 이름 조회는 전방 일치이고 최대 100건입니다.

### 외부 연동과 스케줄러

- 외부 API는 서울 열린데이터광장 정류소 API 하나입니다(`RestClient`). 관리자의 일괄 등록에서 부르고, Redis 락으로 동시에 하나만 실행합니다. 형식이 맞지 않는 행은 건너뛰고 건수를 세며, 모든 행이 거부되면 저장하지 않습니다.
- 스케줄러는 선점 만료(`ReservationHoldExpiryScheduler`)와 오래된 문의 삭제(`InquiryPurgeScheduler`) 두 개입니다. 실행마다 `MdcContextUtil.withJob`으로 로그를 묶습니다.

### 빌드

- 라이브러리 버전은 Spring Boot BOM을 따르고, BOM에 없는 것만 버전을 적습니다.
- ktlint 전용 규칙은 포함 빌드(`includeBuild("lint/ktlint-rules")`)입니다.
- Gradle 데몬과 ktlint 실행 JVM은 JDK 25로 고정돼 있습니다(`gradle/gradle-daemon-jvm.properties`).

---

## 테스트 현황

> 단위 테스트는 MockK, DB가 필요한 검증은 in-memory H2에 실제로 씁니다. 전 모듈 합산 라인 커버리지는 약 86%입니다(`./gradlew :koverLog`).
> PostgreSQL 전용 기능(부분 유니크 인덱스, 제외 제약, 잠금, changelog의 정규식·`DO` 블록)은 `*PostgresIT`로 확인합니다. CI는 PostgreSQL·Valkey를 붙여 모두 돌리고, 로컬은 환경변수가 있을 때만 돌립니다([실행 방법](docs/agents/integration-tests.md)).

| 모듈 | 테스트 파일 | 주요 대상 |
|------|------------|-----------|
| `app` | 38 | 앱 전체 기동, 인증 필터(헤더 위조·사이트·라우트), 실제 Valkey 로그인 세션(Testcontainers), **웹 표면 아키텍처**(internal 매핑 0개·관리자 `@Authorize`·`X-User-*` 헤더 금지·스키마 이름 중복), **모듈 경계**, 어댑터 계약, 회원 간 접근·개인정보 로그 |
| `common` | 14 | AOP(Bulkhead·Async MDC), MDC·접근 로그 필터, 예외 로그 수준, 입력 검증, 저장소 클라이언트 |
| `auth-contract` | 3 | MemberType, Interceptor / ArgumentResolver |
| `iam` | 33 | AuthService, 역할·권한, Repository, 회원·관리자 서비스, 수수료 비율·요율 판, 관리자 컨트롤러 `@Authorize` 커버리지 |
| `stop` | 25 | Seoul Bus API Client(API 키 노출 방지 포함), Entity 변경 이력, Guard, Service, 지역 기준 데이터, changelog 패턴 |
| `reservation` | 16 | 예약 서비스·Facade(선점·만료·부분 실패), 계약 금액 계산, 계약 Facade 입력 검증, PostgreSQL IT |
| `content` | 10 | 공지·FAQ·포트폴리오·문의 서비스, 문의 호출 제한, 이미지 저장소 |
| `settlement` | 7 | 판매자·체결 월별 묶음, 급여형 순위·요율 결정, 인센티브형·대행사 요율, 요율 값, 원 단위 수수료 계산 |
| `campaign` | 3 | 키트 설정 변환, 비공개 저장소 |

```bash
./gradlew test                                                # 전체 (모듈별 병렬, 바뀌지 않은 모듈은 빌드 캐시에서 가져온다)
./gradlew :modules:app:test                                   # 아키텍처·보안·어댑터
./gradlew :modules:iam:test --tests "패키지.클래스.메서드"
```

------|------------|-----------|
| `app` | 6 | 인증 필터(헤더 위조·발급처·라우트), 경로 정책, **웹 표면 아키텍처**(internal 매핑 0개·관리자 `@Authorize`·`X-User-*` 헤더 금지·스키마 이름 중복), **모듈 경계**, 어댑터 계약 |
| `common` | 7 | AOP(Bulkhead·Async MDC), MDC Filter, 입력 검증, PageResult |
| `auth-contract` | 4 | MemberType, Interceptor / ArgumentResolver |
| `iam` | 15 | Validator, AuthService, RoleResolution, Repository, MemberService, 관리자 서비스·컨트롤러 `@Authorize` 커버리지 |
| `stop` | 15 | Seoul Bus API Client, Entity 변경 이력, Guard, Service, 진입점 입력 검증 |
| `reservation` | 8 | 예약 Facade(선점·부분 실패), 계약 Facade 입력 검증, PostgreSQL IT |

```bash
./gradlew test                                                # 전체
./gradlew :modules:app:test                                   # 아키텍처·보안·어댑터
./gradlew :modules:iam:test --tests "패키지.클래스.메서드"
```

---

## 설계 트레이드오프 및 알려진 제약

> 트레이드오프를 명시적으로 기록하여 회수(언제·왜 바꿀지) 시점을 판단하기 쉽도록 합니다.

### 1. 모듈러 모놀리스 (장애 격리 vs 운영 비용)

- **선택**: JVM 1개 + Gradle 모듈 경계 + 포트·어댑터
- **장점**: 메모리·배포·S2S 오류 처리 비용 감소, 모듈 간 호출이 함수 호출이라 부분 실패가 없음
- **단점**: 한 모듈의 메모리 누수·스레드 고갈이 전체 API를 멈춘다. Bulkhead 퍼밋도 공유한다
- **회수 시점**: 특정 모듈만 따로 확장해야 하거나 장애 격리가 필요해지면, 그 모듈의 포트 어댑터를 HTTP 구현으로 바꾸고 별도 실행 모듈로 분리한다(스키마·URL은 이미 분리돼 있음)

### 2. 로그인 세션을 Valkey에 둔다 (즉시 로그아웃 vs Valkey 의존)

- **선택**: JWT 대신 Spring Session + Valkey (2026-12 전환)
- **장점**: 로그아웃·정지·비밀번호 변경이 바로 적용되고, 토큰 갱신·재사용 감지를 직접 만들지 않아도 된다
- **단점**: Valkey가 꺼져 있으면 앱이 시작되지 않고, 실행 중 꺼지면 로그인이 필요한 API가 모두 503이 된다(공개 API는 동작)
- **회수 시점**: Valkey 단일 장애가 문제가 되면 복제본을 두거나 관리형(ElastiCache)으로 옮긴다

### 3. Bulkhead는 Semaphore 카운터 (Hikari pool과 자동 동기화 X)

- **선택**: Resilience4j `Bulkhead`(semaphore) + `maxConcurrentCalls=19` (Hikari pool=20 − 1 여유, local은 10 − 1)
- **단점**: semaphore 카운터와 실제 connection 점유가 자동 동기화되지 않는다. `REQUIRES_NEW`(감사 로그 등)는 커넥션을 하나 더 쓴다
- **보완**: HikariCP `leakDetectionThreshold`, `connectionTimeout` 튜닝 검토

### 4. 예약 동시성 — DB 제약 + Redis 게이트

- **정합성**: 부분 유니크 인덱스(광고면당 진행 중 예약 1건), 제외 제약(계약 기간 겹침 금지), 상태 전이 `SELECT ... FOR UPDATE`
- **부하 차단**: Redis 게이트(`StopHoldGate`)가 몰린 요청 중 1건만 DB로 보낸다. 정합성은 맡기지 않고 Redis 장애 시 통과시킨다
- 상세: [`modules/reservation/AGENTS.md`](modules/reservation/AGENTS.md) "선점(hold) 정책"

### 5. 프록시 뒤 클라이언트 IP

- `X-Forwarded-For`는 신뢰 프록시가 보낼 때만 반영한다(`forward-headers-strategy: native`, `internal-proxies: ${TRUSTED_PROXIES}`, 기본값은 루프백). 운영은 `docker-compose.yml`이 `TRUSTED_PROXIES`를 Caddy의 고정 IP 하나로 지정하고, 앱 8080은 호스트에 공개하지 않는다([배포 가이드](docs/infra/docker-compose-deployment.md))

### 6. CI는 있고 CD는 없다

- GitHub Actions(`.github/workflows/ci.yml`)가 PR과 main push마다 `check`(lint + 실제 PostgreSQL·Valkey를 쓰는 테스트를 포함한 전체 테스트)·실행 JAR를 서버 4대로 나눠 돌린다. 커버리지는 main push에서만 돈다(`coverage.yml`). PR에서 바뀐 경로에 따라 "확인: ..." 라벨을 붙여 사람이 봐야 하는 변경을 표시한다(`pr-label.yml`)
- Docker 이미지 빌드와 배포는 파이프라인에 없다. 맥의 `scripts/build-and-push.sh`와 서버의 `scripts/deploy.sh`로 직접 한다. CI 통과를 병합 조건으로 거는 브랜치 규칙도 없다

### 7. 비밀값은 Secrets Manager, DB는 Aurora 미적용

- 운영(`prod` 프로필)은 AWS Secrets Manager의 `bus/prod`를 시작할 때 읽는다(EC2 IAM 역할). 로컬은 `.env`를 쓴다
- Aurora IAM 인증은 적용하지 않았다

### 8. 부하/내구성 테스트 도구 미포함

- 동시성·Bulkhead 공유·VT 효과 검증용 도구(k6 / Gatling 등) 미설정
- **권장**: 정류소 조회 폭주 중 예약 생성 시나리오를 k6 스크립트로 확보

### 9. 외부 API 호출 보호 미적용

- 서울 공공 API 호출에 timeout·재시도·서킷 브레이커가 없다. 지금은 관리자의 일괄 등록에서만 부르고 Redis 락으로 하나씩만 실행한다
- **회수 시점**: 사용자 요청 경로에서 외부 API를 부르게 되면 연결·응답 timeout과 서킷 브레이커를 넣는다

---

## 로드맵(우선순위)

1. **메모리 실측** — 유휴·일반 요청·정류소 일괄 등록 중 RSS와 `jcmd VM.flags`로 `mem_limit`·`-Xmx` 확정
2. **CI 보강** — Docker 이미지 빌드 검증, CI 통과를 병합 조건으로
3. **배포 자동화** — GitHub Actions에서 OIDC 역할로 이미지 푸시와 배포
4. **부하 시나리오(k6)** — 공유 Bulkhead 퍼밋 아래에서 조회·예약 혼합 부하
5. **응답 불능 감시** — `restart: unless-stopped`는 프로세스 종료만 복구하므로 외부 업타임 모니터 + 알림
6. **Testcontainers 전환** — H2 → PostgreSQL 18 (PostgreSQL 전용 기능 상시 검증)
7. **Aurora IAM 인증** — Secrets Manager 연동은 적용됨
