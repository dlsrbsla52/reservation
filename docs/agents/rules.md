# 규칙 대장 (lint·hook)

AGENTS.md의 규칙 중 기계가 판정할 수 있는 것을 빌드와 hook으로 강제한다. 목적은 AI가 문장 규칙을 해석하지 않고 빌드 실패 메시지를 보고 바로 고치게 하는 것이다. 그래서 위반 메시지는 규칙 ID, 대신 할 것, 참고 파일 순으로 쓴다.

## 장치

| 층 | 도구 | 위치 | 실행 |
|---|---|---|---|
| 컴파일러 | 예외 클래스에 `message` 파라미터가 없다 | `modules/common/.../exceptions` | `compileKotlin` |
| 바이트코드 | forbiddenapis 3.11 + 내장 시그니처(main) | `lint/forbidden-apis*.txt` | `forbiddenApisMain`·`forbiddenApisTest` (`check`에 포함) |
| 소스 | ktlint 1.8.0 + bus 규칙 | `lint/ktlint-rules`, `.editorconfig` | `ktlintCheck-<module>` (`check`에 포함), `ktlintFormat` |
| 구조 | 아키텍처 테스트 | `modules/app/src/test/.../architecture`, `AdminControllerAuthorizeCoverageTest` | `test` |
| hook | SessionStart·PreToolUse·PostToolUse·Stop | `.claude/hooks/` (Claude `.claude/settings.json`, Codex `.codex/hooks.json`) | Claude Code, Codex |

모듈 하나의 lint 묶음은 `./gradlew :modules:<module>:busLint`다. Stop hook(`compile-gate.sh`)이 바뀐 모듈마다 이 태스크와 `test`를 부르므로, 도구를 늘릴 때는 루트 `build.gradle.kts`의 `busLint`에만 추가한다.

## 규칙

| ID | 판정 기준 | 범위 | 강제 | 자동 수정 |
|---|---|---|---|---|
| `bus:NoThreadLocal` | `ThreadLocal`·`InheritableThreadLocal` 참조(전체 경로·typealias 포함) | 전 모듈 main·test | forbiddenapis | 없음 |
| `bus:NoHardcodedExceptionMessage` | 예외를 문자열로 생성. `IllegalStateException`·`IllegalArgumentException`·`RuntimeException`·`Exception`·`NoSuchElementException`의 String 생성자. `error()`·`require {}`·`check {}`·`requireNotNull`·`checkNotNull`도 바이트코드에 이 생성자로 남는다 | 전 모듈 main | 컴파일러 + forbiddenapis | 없음 |
| `bus:no-hardcoded-exception-message` | 위와 같은 판정을 소스에서 한다. forbiddenapis가 모르는 외부 예외(`MalformedJwtException("…")`)까지 잡는다 | 전 모듈 main | ktlint | 없음 |
| `bus:NoMockito` | `org.mockito.**`, `@MockitoBean`·`@MockitoSpyBean` | 전 모듈 test | forbiddenapis | 없음 |
| `bus:comment-policy` | `//`·`/* */` 주석 금지(`// 예외:`·`language=`·`noinspection`만 허용). KDoc은 함수·클래스·object·보조 생성자·typealias에 한 줄만 | `app`·`iam`·`stop`·`reservation`·`content`·`settlement`·`campaign` main·test | ktlint | 주석 삭제, 여러 줄 KDoc은 첫 문장(제목이면 제목)으로 줄임 |
| `bus:test-method-name` | `@Test` 계열 메서드 이름이 백틱 + 한글 | 전 모듈 test | ktlint | 없음 |
| `bus:no-method-display-name` | 메서드의 `@DisplayName`(클래스는 허용) | 전 모듈 test | ktlint | 어노테이션 삭제 |
| `bus:entity-factory-name` | `*EntityClass` companion의 `of`·`from`·`newInstance` | 전 모듈 | ktlint | 없음 |
| `bus:no-requires-new` | `REQUIRES_NEW`·`PROPAGATION_REQUIRES_NEW` 참조(import 줄은 제외하고 쓴 곳만) | 전 모듈 main | ktlint | 없음 |
| `bus:NoJackson2` | `com.fasterxml.jackson.{databind,core,module,datatype,dataformat}.**` 참조. 어노테이션 패키지는 Jackson 3도 써서 허용 | 전 모듈 main·test | forbiddenapis | 없음 |
| `bus:NoJavax` | `javax.{servlet,validation,persistence,transaction}.**` 참조 | 전 모듈 main·test | forbiddenapis | 없음 |
| `bus:NoRestTemplate` | `RestTemplate`·`RestTemplateBuilder` 참조 | 전 모듈 main·test | forbiddenapis | 없음 |
| `bus:NoOptional` | `java.util.Optional` 참조(Optional을 돌려주는 라이브러리 메서드 호출 포함) | 전 모듈 main | forbiddenapis | 없음 |
| `bus:NoValueInjection` | `@Value` 사용. 설정은 `@ConfigurationProperties` data class로 받는다 | 전 모듈 main | forbiddenapis | 없음 |
| forbiddenapis 내장 | `jdk-unsafe`(기본 로케일·타임존·charset 의존: `OffsetDateTime.now()`, `String.format`, `DateTimeFormatter.ofPattern(String)` 등), `jdk-deprecated`, `jdk-internal`, `jdk-non-portable`, `jdk-system-out`, `jdk-reflection` | 전 모듈 main | forbiddenapis | 없음 |
| `bus:transactional-proxy` | private 함수의 `@Transactional`, 같은 클래스의 `@Transactional` 메서드를 트랜잭션 없는 메서드에서 호출(이름 기준, 수신자 없음·`this`) | 전 모듈 main | ktlint | 없음 |
| `bus:no-field-injection` | 프로퍼티의 `@Autowired`·`@Inject`·`@Resource` | 전 모듈 main | ktlint | 없음 |
| `bus:validation-use-site` | 생성자 `val`·`var` 파라미터의 Bean Validation 어노테이션에 use-site 접두(`@field:`)가 없음 | 전 모듈 main | ktlint | 없음 |
| `bus:request-body-valid` | `@RequestBody` 파라미터에 `@Valid`·`@Validated`가 없음 | 전 모듈 main | ktlint | 없음 |
| `bus:controller-contract` | `@RestController`·`@Controller` 클래스의 try-catch, 주 생성자의 `*Repository` 타입, `@*Mapping` 함수의 반환 타입이 `ApiResponse<…>`가 아님 | 전 모듈 main | ktlint | 없음 |
| `bus:adapter-contract` | `com.media.bus.app.adapter` 패키지의 `@Transactional`, `.repository.` import | 전 모듈 main | ktlint | 없음 |
| `bus:no-swallowed-broad-catch` | `Exception`·`Throwable`·`RuntimeException`을 잡고 다시 던지지도, 예외 객체를 로그 호출 인자로 넘기지도 않음 | 전 모듈 main | ktlint | 없음 |
| `bus:no-run-catching` | `runCatching` 호출 | 전 모듈 main | ktlint | 없음 |
| `bus:base-enum` | enum이 `BaseEnum`을 구현하지 않음(`Result` 구현 enum 제외), 또는 companion에 `fromName`이 없음 | 전 모듈 main | ktlint | 없음 |
| `bus:table-schema` | `*Table(...)`을 상속한 object의 테이블 이름에 스키마(`.`)가 없음 | 전 모듈 main | ktlint | 없음 |
| `bus:no-jvm-interop` | `@JvmStatic`·`@JvmField` | 전 모듈 main·test | ktlint | 없음 |
| `bus:no-synchronized` | `synchronized(...)` 호출, `@Synchronized` | 전 모듈 main·test | ktlint | 없음 |
| `bus:no-not-null-assertion` | `!!` | 전 모듈 main·test | ktlint | 없음 |
| `bus:no-relaxed-mock` | `relaxed = true` 인자(`mockk`, `@MockK`). `relaxUnitFun = true`는 허용 | 전 모듈 test | ktlint | 없음 |
| `bus:test-has-assertion` | `@Test` 계열 메서드에 `assert*`·`verify*`·`coVerify*`·`confirmVerified`·`expect*`·`should*`·`fail*`·`andExpect*` 참조가 없음(같은 파일의 검증 도우미 호출은 인정) | 전 모듈 test | ktlint | 없음 |
| `bus:signature-wrapping` | 클래스 주 생성자의 파라미터가(1개여도) 한 줄에 하나씩이 아님. 함수·보조 생성자는 파라미터가 3개 이상인데 한 줄에 하나씩이 아님, 또는 2개 이하인데 줄 길이 안에서 한 줄로 쓸 수 있는 것을 여러 줄로 씀(주석·여러 줄 파라미터가 있으면 합치지 않음) | 전 모듈 main·test | ktlint | 있음 |
| `bus:blank-line-before-return` | 블록 안 `return` 문 앞에 빈 줄이 없음(블록의 첫 문장, `if (x) return`·`?: return`처럼 식 안에 든 것은 제외) | 전 모듈 main·test | ktlint | 있음 |
| `bus:blank-line-around-control-block` | 여러 줄 `if`·`for`·`while`·`do`·`try`·`when` 문 앞뒤에 빈 줄이 없음(블록의 첫·마지막 문장, 식으로 쓴 것은 제외) | 전 모듈 main·test | ktlint | 있음 |
| `bus:class-body-first-blank-line` | 클래스·object·interface 본문이 빈 줄로 시작하지 않음(enum, 익명 object, 한 줄·빈 본문 제외) | 전 모듈 main·test | ktlint | 있음 |
| ktlint 표준 | IntelliJ 스타일(`intellij_idea`)에 줄 길이 145(`max-line-length`), 호출 인자 한 줄에 하나씩(`argument-list-wrapping`), `wrapping`·`chain-wrapping`·trailing comma를 켰다. 끈 규칙과 이유는 `.editorconfig`에 있다 | 전 모듈 | ktlint | 있음(줄 길이는 일부) |

예외 메시지는 모듈 Result enum에 둔다: `CommonResult`(00000–00299), `AuthResult`(A), `StopResult`(S), `ReservationResult`(R), `ContractResult`(C), `ContentResult`(W), `SettlementResult`(P), `CampaignResult`(G). 디버깅에 필요한 값은 예외가 아니라 log로 남긴다.

## 결정 기록

- `BaseEnum` 대상에서 `Result` 구현 enum(결과 코드)은 뺀다. (2026-11-21)
- `app` 어댑터는 제공 모듈의 `entity.enums` import를 허용한다. 금지 대상은 `..repository..` 패키지와 Exposed `Table`·`Entity` 하위 타입이다. (2026-11-21)
- 포맷 기준은 IntelliJ 기본 Kotlin 스타일에 포맷 규칙(시그니처 줄바꿈, 줄 길이 145, 빈 줄, trailing comma)을 더한 것이다. 포맷 규칙은 ktlint가 기준이고 IntelliJ Reformat만으로는 재현되지 않는다(Ktlint 플러그인의 저장 시 자동 수정이나 `./gradlew ktlintFormat`). 2026-11-21의 "IntelliJ가 재현하지 못하는 규칙은 끈다"는 원칙을 포맷 규칙에 한해 풀었다. import 와일드카드는 IntelliJ Optimize Imports(같은 패키지 5개 이상, `java.util.*`)가 정한다. (2026-12-13)
  - 시그니처는 표준 `function-signature`·`class-signature` 대신 `bus:signature-wrapping`을 쓴다. 표준 규칙은 어느 옵션이든 식 본문(`fun x() = ...`)의 줄바꿈까지 바꾼다.
  - 연산자(`&&`·`+` 등)는 줄 끝, `.`·`?.`·`?:`는 줄 앞이다(`chain-wrapping`). Kotlin은 줄 앞의 `+`·`-`를 단항 연산자로 읽는다.
  - 멤버 사이 빈 줄은 1줄이다. 클래스 본문 첫 빈 줄과 반대인 표준 `no-empty-first-line-in-class-body`는 끈다.
- `REQUIRES_NEW`를 금지한다. 바깥 트랜잭션의 DB 연결을 쥔 채 연결을 하나 더 꺼내는데, `TransactionalBulkheadAspect`는 재진입으로 보고 퍼밋을 더 받지 않아 DB 동시 처리 제한(퍼밋 19, 풀 20)이 지키는 연결 수를 넘는다. 감사 로그가 이 방식으로 연결을 하나 더 썼다. 따로 커밋해야 하는 작업은 바깥 트랜잭션이 끝난 뒤 순서대로 부른다. (2026-12-12)
- Spring 권장 방식과 AI가 자주 틀리는 형태를 규칙으로 옮겼다. (2026-12-13)
  - `Optional` 금지는 main에만 건다. 테스트는 JDK `HttpClient`(`headers().firstValue`)가 `Optional`을 돌려준다.
  - 넓은 catch는 허용 파일 목록 대신 "다시 던지거나 예외 객체를 로그에 넘긴다"로 판정한다. fail-open 경로(`StopHoldGate`)도 스택을 남긴다.
  - relaxed 목 대신 필요한 호출만 스텁한다. `app` 통합 테스트의 Redis 목은 `answerAsEmptyRedis()`(`web/RedisAuditMockTestConfig.kt`)로 빈 Redis처럼 답하게 한다.
  - 시각은 타임존에 기대는 `now()`(`OffsetDateTime`·`LocalDate` 등)만 내장 시그니처로 막는다. `Instant.now()`는 막지 않는다. `Clock` 주입을 전면 강제할지는 정하지 않았다.
  - `transactional-proxy`의 자기 호출 판정은 이름 기준이다. 같은 이름의 트랜잭션 없는 오버로드가 있으면 그 이름은 보지 않는다.
- 주석 정책 도입 시(2026-11-21) 지운 주석은 git 이력에 있다. 운영 절차였던 내용(`StopHoldPostgresIT` 실행 방법)은 `modules/reservation/AGENTS.md`로 옮겼다.

## AI 우회 방지

lint 가드(`.claude/hooks/lint-guard.sh`)가 두 겹으로 막는다. 보호 대상은 lint 설정(`lint/**`·`.editorconfig`·루트 `build.gradle.kts`·`settings.gradle.kts`의 bus-lint 블록·`gradle/gradle-daemon-jvm.properties`), 가드 자신(`.claude/hooks/**`·`.claude/settings.json`·`.codex/hooks.json`), 예외 표시(`// 예외:` 주석·`@Suppress` 추가)다.

- **미리 막기(PreToolUse)**: 편집 도구가 보호 대상을 고치거나, 셸 명령이 보호 대상을 언급하면서 쓰기 수단(`python`·`sed -i`·`>`·`mv` 등)을 쓰면 사용자 확인을 받는다. 명령 문자열을 보는 것이라 놓칠 수 있다.
  - Codex는 PreToolUse의 `ask`를 지원하지 않아 같은 경우를 거절(`deny`)하고 사용자에게 요청하라고 안내한다(`lint-guard.sh codex`). Codex 편집은 `apply_patch` 패치 텍스트에서 파일과 추가 줄을 읽는다.
- **상태 비교(Stop)**: 턴이 끝날 때 보호 대상의 실제 내용을 세션 시작 때와 비교한다(`lint-guard.sh verify`). 어떤 도구로 바꿨든 잡는다. 승인되지 않은 변경이 있으면 한 번 막아 에이전트가 되돌리거나 사용자에게 보고하게 하고, 그 뒤에도 남아 있으면 턴이 끝날 때마다 사용자에게 알린다.
- **승인으로 보는 것**: 사용자가 확인 창에서 승인한 변경(권한 모드가 `default`·`acceptEdits`·`plan`일 때), 또는 사용자가 프롬프트에서 직접 실행한 `! .claude/hooks/lint-guard.sh accept`. auto 모드처럼 사람이 확인하지 않는 모드에서 통과한 변경은 승인으로 보지 않는다. 승인 안 된 변경이 이미 있으면 다른 변경의 승인에 묻어가지 못한다.
- 승인 기록은 `.git/bus-lint-guard/`에 세션별로 둔다. 에이전트가 `accept`를 실행하거나 이 폴더를 건드리는 셸 명령은 거절한다.
- 컴파일·lint 게이트(`compile-gate.sh`)는 Edit·Write 기록과 함께 세션 시작 커밋 뒤로 git 기준으로 바뀐 파일도 검사한다. 셸이나 MCP 편집 도구로 고친 코드도 턴 종료 검사를 받는다. 바뀐 모듈의 테스트도 같이 돌고, 실패하면 테스트 이름과 메시지를 돌려준다.
- 완료 조건 테스트 잠금(`spec-lock.sh`): 구현 전에 별도 에이전트가 쓴 테스트를 `lock`으로 잠그면 편집 도구의 수정은 거절되고, 셸로 바꾸거나 지운 것은 턴이 끝날 때 막힌다. 이미 잠긴 파일을 다른 내용으로 다시 잠글 수 없고, `restore`로 잠근 시점의 내용을 되돌린다. 잠금을 푸는 것(`unlock`)은 사용자가 프롬프트에서 직접 한다. 테스트를 먼저 쓰는 순서 자체는 `implement-task` 스킬과 AGENTS.md 지침이 맡고 hook이 강제하지 않는다. 구현을 테스트에 끼워 맞추는 것(값 하드코딩 등)은 막지 못한다.
- forbiddenapis는 `suppressAnnotations`를 비워 `@SuppressForbidden`류 우회를 막는다.
- Stop hook의 차단 메시지는 규칙·설정 파일을 고쳐 통과시키지 말라고 지시한다.
- 한계: 문자열을 조립해 경로를 숨기는 식의 의도적 회피는 미리 막기를 통과할 수 있고, 승인 기록 폴더는 파일 시스템 권한으로 보호되지 않는다. 상태 비교가 뒤에서 잡는 것을 전제로 한다.

## IntelliJ

- Reformat Code·Optimize Imports는 `.editorconfig`의 `ij_kotlin_*` 값을 따른다(Settings > Editor > Code Style > "Enable EditorConfig support"가 켜져 있어야 한다).
- bus 규칙과 ktlint 표준 규칙을 편집기에서 보고 코드 정리로 고치려면 Marketplace의 "Ktlint" 플러그인을 설치하고 Settings > Tools > KtLint에서 다음을 지정한다.
  - Mode: Distract free(저장 시 자동 수정) 또는 Manual
  - External rule set JARs: `lint/ktlint-rules/build/libs/ktlint-rules-1.0.0.jar` (`./gradlew -p lint/ktlint-rules jar`로 만든다)
- 규칙 jar는 JDK 25 대상이다. IntelliJ 2026.3은 JBR 25에서 돌아 그대로 읽힌다.

## 규칙 추가 절차

1. 리뷰에서 같은 지적을 두 번 하면 이 표에 후보로 적는다.
2. 판정 기준을 기계가 판정할 수 있는 문장으로 쓴다. 모호하면 사용자에게 결정을 받는다.
3. 강제 위치를 고른다: JDK·라이브러리 API 사용은 forbiddenapis, 파일 하나의 구문은 ktlint bus 규칙, 여러 파일·리플렉션은 아키텍처 테스트.
4. 메시지를 "규칙 ID, 대신 할 것, 참고 파일"로 쓰고 위반 예제로 테스트한다(`lint/ktlint-rules/src/test`).
5. 기존 코드 위반은 묵인 목록(baseline)에 넣지 않고 고친다. AI는 주변 코드를 따라 쓴다.

후보: 엔드포인트·권한 스냅샷 테스트, `Clock` 주입 강제, 컴파일 경고를 오류로(`allWarningsAsErrors`), 테스트 약화 감지 hook, 로거 선언 형태(`private val log = LoggerFactory.getLogger(javaClass)`), compose 비밀값 기본값 금지.

## 원복

루트 `build.gradle.kts`·`settings.gradle.kts`의 `// >>> bus-lint` ~ `// <<< bus-lint` 블록, `lint/`, `.editorconfig`, `gradle/gradle-daemon-jvm.properties`, `.claude/hooks/lint-guard.sh`와 `.claude/settings.json`의 등록, `compile-gate.sh`의 `busLint` 호출을 되돌리면 도구가 빠진다. 코드 변경(예외 Result화, 주석 정리, 테스트 이름)은 별도 커밋으로 둔다.
