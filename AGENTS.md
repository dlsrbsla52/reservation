# AGENTS.md — reservation (bus)

<!-- 지침 원본. Claude Code는 CLAUDE.md의 @AGENTS.md import로, Gemini·Antigravity는 GEMINI.md 심볼릭 링크로 이 파일을 읽는다. 지침은 이 파일과 modules/*/AGENTS.md에만 쓴다. -->

## 응답 규칙

- 모든 설명, 주석, 커밋 메시지는 한국어로 작성한다.
- 코드 주석은 `app`·`iam`·`stop`·`reservation`·`content`·`settlement`·`campaign`에서 쓰지 않는다(함수·클래스의 한 줄 KDoc만 허용, 진짜 예외 케이스는 `// 예외: <이유>`이고 사용자 승인이 필요하다). `common`·`auth-contract`는 설명 주석을 둔다. 근거·범위는 `docs/agents/rules.md`.
- 구현 배경, 설계 의도, 잠재적 사이드 이펙트는 코드 주석이 아니라 작업 보고와 커밋 메시지로 설명한다. 작업을 마치면 영향 범위와 검증 결과를 함께 보고한다.
- AWS 환경(Aurora, Secrets Manager)과 CI/CD(GitHub Actions, Docker) 파이프라인을 고려한 아키텍처 관점의 조언을 병행한다.

## 개요

Spring Boot 4.1.4 모듈러 모놀리스 (root: `bus`), Kotlin 2.3.20, Gradle 멀티 모듈(목록은 아래 모듈 표). ORM: Exposed 1.6.1. 실행 모듈: `modules/app`(JVM 1개, 포트 8080). 공통 인프라: `modules/common`, 인증 계약: `modules/auth-contract`.

- 2026-11 MSA(gateway + 서비스 3개)에서 전환했다. 배경과 단계는 `docs/modular-monolith-migration-plan.md`, 모듈 간 호출 대응표는 `docs/modular-monolith-s2s-mapping.md`.

## 빌드와 실행

```bash
./gradlew clean build                                         # 전체 빌드
./gradlew :modules:app:bootJar                                # 실행 JAR (modules/app/build/libs/app.jar)
./gradlew :modules:app:bootRun --args='--spring.profiles.active=local'
./gradlew :modules:<module>:test                              # 단일 모듈 테스트
./gradlew :modules:<module>:test --tests "패키지.클래스.메서드"
./gradlew generateAllOpenApiDocs                              # 통합 OpenAPI (modules/app/build/docs/openapi/openapi.yaml)

# Docker (운영)
AWS_PROFILE=mbus-prod-admin scripts/build-and-push.sh        # 맥: 이미지 빌드·취약점 검사·ECR 푸시
scripts/deploy.sh <태그>                                      # 서버: 블루그린 배포(--init, --rollback, --status)
scripts/dc logs -f --tail=200 app-blue                        # 서버: 그 밖의 compose 명령

# Docker (로컬 개발)
docker compose -f docker-compose-local.yml up --build -d
docker compose -f docker-compose-local.yml up -d database valkey   # 앱은 IDE에서 실행할 때
```

## 모듈

모듈 코드를 수정하기 전에 해당 모듈의 `AGENTS.md`를 먼저 읽는다.

| 모듈 | 역할 | 지침 |
|---|---|---|
| `app` | 실행 모듈(8080, Actuator 127.0.0.1:8081). 보안 필터 체인, 통합 설정, 모듈 간 포트 어댑터 | `modules/app/AGENTS.md` |
| `iam` | 로그인 세션·회원 관리, 관리자 API | `modules/iam/AGENTS.md` |
| `stop` | 버스 정류소 CRUD | `modules/stop/AGENTS.md` |
| `reservation` | 예약 핵심 비즈니스 | `modules/reservation/AGENTS.md` |
| `content` | 홈페이지 콘텐츠(포트폴리오·공지·FAQ·온라인 문의), 이미지 저장소(S3) | `modules/content/AGENTS.md` |
| `settlement` | 판매자 수수료 월 정산(급여형 순위·요율 결정). 판매 목록·요율을 읽는 포트는 CM-8에서 추가 예정 | `modules/settlement/AGENTS.md` |
| `campaign` | 송출리포트(보고서)·게첨 일정·소재. 지금은 키트 설정 변환기와 비공개 저장소(S3)만 있다 | `modules/campaign/AGENTS.md` |
| `auth-contract` | 인증 계약(회원 정보·권한·사이트) 공유 라이브러리 | `modules/auth-contract/AGENTS.md` |
| `common` | 공통 인프라 라이브러리 | `modules/common/AGENTS.md` |

인프라: PostgreSQL 18.3 (port **15433**), Valkey 8.1.6 / Redis (port **6379**)

공개 경로: `/api/v1/{auth,member,admin,partner,stop,reservation,contract,content}/**`만 8080에서 받는다. 그 밖의 경로(`/actuator`, `/error`, swagger 등)는 `app`의 인증 필터가 404로 끝낸다(로컬 프로필은 swagger 허용).
- **모듈 간 호출은 포트·어댑터로만 한다.** 소비 모듈이 포트 인터페이스를 정의하고(`iam.port.*`, `reservation.*.port.*`), `app`의 어댑터(`com.media.bus.app.adapter`)가 제공 모듈의 Service·Facade를 호출해 구현한다. HTTP internal API(`/api/v1/internal/**`)는 만들지 않는다 — `WebSurfaceArchitectureTest`가 막는다.
- 어댑터는 제공 모듈의 공개 진입점(Service·Facade)만 부른다. Repository·Exposed Entity를 받지 않고, `@Transactional`을 붙이지 않는다. 입력 검증은 제공 모듈 진입점에 둔다(`InputValidator`).
- `/api/v1/admin/**`는 인증 필터가 관리자 사이트 로그인(`X-Site: admin` + 관리자 쿠키) + 관리자 회원 유형만 통과시킨다. 관리자 화면이 쓰는 기능은 서비스 공개 API를 직접 부르지 말고 iam admin API → 포트로 위임한다.
- 회원 정보는 `@CurrentMember MemberPrincipal`로만 받는다. `X-User-*` 헤더를 읽지 않는다(인증 필터가 모든 요청에서 제거한다).
- 로그인은 Spring Session + Valkey다. **세션 ID는 그 자체가 로그인 자격이므로 응답·URL·로그·감사 로그에 남기지 않는다.** 밖에는 표시용 ID(`displayId`)만 내보낸다. 상세는 `modules/iam/AGENTS.md`.

## 코드 규칙 (반드시 지킨다)

**빌드가 강제한다.** 위반하면 `[bus:*]` 메시지가 대신 할 것과 참고 파일을 알려 준다. 판정 기준은 `docs/agents/rules.md`.

- **Kotlin** — `@JvmStatic`·`@JvmField`·`java.util.Optional`·`!!`·`runCatching`을 쓰지 않는다. nullable 타입(`T?`)과 `?:`를 쓴다
- **Virtual Threads** — `ThreadLocal` 대신 `ScopedValue`, `synchronized` 대신 `ReentrantLock`
- **Spring** — 생성자 주입, `@Value` 대신 `@ConfigurationProperties` data class, Jackson 3(`tools.jackson`), `RestClient`. `@Transactional`은 private 함수나 같은 클래스 안 호출로 쓰지 않는다
- **예외** — 메시지를 문자열로 쓰지 않는다(`error()`·`require {}`·`check {}` 포함). 모듈 Result enum에 코드를 추가하고 `BusinessException(XxxResult.Y)`(4xx)나 `ServiceException(XxxResult.Y)`(5xx)를 던진다. 디버깅용 값은 log로 남긴다. Controller에서 try-catch를 쓰지 않고, `Exception`·`Throwable`을 잡으면 다시 던지거나 예외 객체를 로그에 넘긴다
- **Enum·Entity** — 코드성 Enum은 `BaseEnum` 구현 + companion `fromName()`. Entity 팩토리 이름은 `create`(또는 `createXxx`). Exposed Table은 스키마를 명시한다(`"auth.member"`)
- **응답** — 핸들러는 `common`의 `ApiResponse<T>`를 돌려준다
- **테스트** — 목은 MockK로 만들고(`relaxed = true` 금지, 필요한 호출만 스텁) Guard/Validator는 익명 Stub으로 둔다. 메서드 이름은 백틱 한국어 문장이고 `@DisplayName`은 클래스에만 단다. 검증을 하나 이상 가진다
- **포맷** — 손으로 맞추지 않고 `./gradlew ktlintFormat`을 돌린다(주 생성자는 한 줄에 하나씩, 줄 길이 145, `return`·제어문 앞뒤 빈 줄)

**빌드가 다 잡지 못한다.** 직접 지킨다.

- **모듈 경계** — 기존 아키텍처와 모듈 경계를 우선한다. `iam`/`stop`/`reservation`/`content`/`settlement`/`campaign`은 서로 Gradle 의존하지 않는다(`ModuleBoundaryTest`). 타 모듈 호출은 소비 모듈의 포트 → `app` 어댑터 경유
- **Entity** — Exposed DAO 패턴. Table object + Entity class를 나누고 정적 팩토리 메서드(`companion object`)로만 생성한다
- **KDoc** — 함수·클래스에만 한 줄 요약(`/** 요약 */`)으로 쓴다. `common`·`auth-contract`는 여러 줄 마크다운 KDoc을 유지한다
- **DB 마이그레이션** — Liquibase changelog만 사용, 수동 DDL 금지. 모듈별 `db/changelog/{iam,stop,reservation,content,settlement}/`에 두고 `app`의 루트 master가 include한다. 새 changelog 파일의 `logicalFilePath`는 모듈 경로(`db/changelog/{module}/<파일명>.xml`)로 지정한다(V001 등 전환 전 파일은 예전 이력 경로 `db/changelog/<파일명>.xml`을 유지한다)
- **DB 마이그레이션(블루그린)** — 새 changelog가 적용되는 동안과 롤백 뒤에 직전 버전 앱이 같은 DB로 요청을 받는다. changeset 하나하나가 직전 버전과 호환돼야 한다(중간에 실패하면 앞 changeset은 커밋된 채 남는다). 컬럼 삭제, 이름·타입 변경, 기존 컬럼 NOT NULL, enum 값 추가는 배포를 나눈다(`docs/agents/db-migration.md`). NOT NULL 컬럼 추가는 changelog에 DB 기본값을 준다(Exposed `.default()`는 DB에 기본값을 만들지 않는다). Table에서 컬럼을 빼는 배포는 같은 changelog에서 그 컬럼의 NOT NULL을 푼다. 적용된 changeset은 고치지 않는다. 기존 테이블 인덱스는 `CONCURRENTLY`(`runInTransaction="false"`), 제약은 `NOT VALID` 뒤 다른 changeset에서 `VALIDATE`. 기동 마이그레이션은 배포 대기(120초) 안에 끝나야 한다. 잠금 대기 상한은 `docker-compose.yml`의 `SPRING_LIQUIBASE_URL`에 있다.
- **스키마 격리** — DataSource는 하나지만 모듈별 schema를 쓴다(`auth`·`audit` iam / `stop` / `reservation` / `content` / `settlement`). 다른 모듈 스키마의 테이블을 조인하지 않는다

## 구현 작업과 PR

- **기능 구현·동작 변경은 테스트를 먼저 쓰고 잠근 뒤 구현한다.** 완료 조건만 받은 별도 에이전트가 테스트를 쓰고, `.claude/hooks/spec-lock.sh lock`으로 잠근다. 잠긴 테스트는 고치지 않고 구현을 맞춘다. 순서는 `implement-task` 스킬(`.claude/skills/implement-task/SKILL.md`)에 있다. 오타·문서·포맷·설정 변경과 동작이 그대로인 리팩터링은 해당하지 않는다.
- **작업 보고는 `.github/pull_request_template.md`의 칸을 채워서 낸다.** 동작이 바뀐 곳과 확인하지 못한 것을 빼지 않는다. 주제가 다른 변경(예: 로그 정리와 토큰 처리 방식 변경)은 한 커밋에 섞지 않는다.
- PR에서 `.github/labeler.yml`의 경로(인증·보안, 금액·정산, DB 스키마, 설정·배포, 검사 장치)를 바꾸면 "확인: ..." 라벨이 붙는다. 라벨이 붙을 변경은 보고의 "사람이 봐야 할 곳"에 파일과 이유를 적는다.

## 검증

- 바꾼 모듈마다 `./gradlew :modules:<module>:test`를 실행한다. `:modules:app:test`(아키텍처·보안·어댑터 테스트)와 `:modules:app:bootJar`도 확인한다.
- 여러 모듈이나 공유 모듈(`common`, `auth-contract`)을 바꿨으면 `./gradlew clean build`로 전체를 확인한다.
- 커버리지는 `./gradlew :koverLog`(합계)·`:koverHtmlReport`(`build/reports/kover/html`)로 본다. 전체 테스트를 돌린다.
- GitHub Actions(`.github/workflows/ci.yml`)가 PR과 main push마다 lint·`:modules:app:bootJar`와 모듈 묶음 3개의 테스트를 나눠 동시에 돌린다. 커버리지는 main push에서만 돈다(`coverage.yml`). PostgreSQL 18.3·Valkey 8.1.6을 붙여 `*IT`도 모두 돌리고, 허용 목록 밖에서 건너뛴 테스트가 있으면 실패한다.
- **로컬 `check`는 `{접두사}_IT_*` 환경변수가 없으면 `*IT`를 건너뛴다.** 행 잠금·제약·changelog·Exposed Table을 바꿨으면 `docs/agents/integration-tests.md`대로 일회용 DB를 띄워 돌린다.
- lint는 `check`에 묶여 있다(`./gradlew check`). 모듈 하나만 볼 때는 `./gradlew :modules:<module>:busLint`, 자동 수정은 `./gradlew ktlintFormat`. 규칙·메시지·우회 방지 장치는 `docs/agents/rules.md`에 있다. lint 위반은 코드를 고쳐 통과시키고 `lint/`·`.editorconfig`·`@Suppress`로 피하지 않는다.
- Claude Code(`.claude/settings.json`)와 Codex(`.codex/hooks.json`, 이 맥 전용) 모두 같은 hook 스크립트(`.claude/hooks/`)로 편집 후 턴 종료 시 바뀐 모듈의 테스트와 `busLint`를 돌리고 lint 우회를 막는다. 도메인 모듈만 바꾸면 `app` 테스트는 돌지 않으니 직접 실행한다. Codex는 사용자 확인(ask)을 지원하지 않아 우회 시도는 거절된다.

## 비밀값

- 비밀값(`POSTGRES_PASSWORD`, `REDIS_PASSWORD`, `SEOUL_API_KEY` 등)은 **프로젝트 루트 `.env`에만** 둔다. `.env`는 git·docker 빌드 컨텍스트에서 제외돼 있고, `.env.example`이 템플릿이다.
- 읽는 경로: 로컬 compose(`docker-compose-local.yml`)는 `.env`를 자동으로 읽어 `${VAR}`를 치환하고, 로컬 실행은 `modules/app`의 `application.yml` `spring.config.import`가 읽는다. 환경변수가 `.env`보다 우선한다. 설정 파일(`application*.yml`)은 `modules/app`에만 둔다.
- 운영(`prod` 프로필)은 `.env` 대신 **AWS Secrets Manager**의 비밀 `bus/prod`를 앱이 시작할 때 직접 읽는다(`application-prod.yml`). EC2의 IAM 역할로 접근하므로 액세스 키를 두지 않는다. 환경변수가 이 값보다 우선한다.
- yml·compose·테스트에 실제 값이나 운영에 쓰일 수 있는 기본값을 넣지 않는다. 테스트는 명백한 더미 값을 쓴다.
- IntelliJ HTTP Client의 계정 비밀번호는 `HTTP/env/http-client.private.env.json`(git 제외)에 두고 `.http`에서는 `{{password}}`로 참조한다.
- `local/*`, `backup/*` 브랜치는 비밀값 정리 전 원본 이력을 담은 로컬 전용 브랜치다. `.git/hooks/pre-push`가 push를 막는다.

## 참조 문서

| 문서 | 읽을 때 | 경로 |
|---|---|---|
| 규칙 대장 | lint·hook 규칙의 판정 기준, 규칙을 추가·변경할 때 | `docs/agents/rules.md` |
| 블루그린 DB 마이그레이션 규칙 | changelog나 Exposed Table·enum을 바꿀 때 | `docs/agents/db-migration.md` |
| 실제 서버를 쓰는 테스트 | `*IT`를 돌리거나 만들 때, CI의 테스트 환경을 고칠 때 | `docs/agents/integration-tests.md` |
| lint 파일 지도 | `lint/`·`.editorconfig`·hook 스크립트를 고칠 때 | `docs/agents/lint-files.md` |
| 모듈별 상세 | 각 모듈 `AGENTS.md`의 "참조 문서" 표 | `docs/agents/` |

## 주의할 파일

- `.claude/**`는 Claude Code 설정(hooks, skills)이고, `.codex/`와 `.omx/`는 Codex 설정과 상태다. 사용자가 요청한 경우에만 수정한다.
- `GEMINI.md`는 이 파일을 가리키는 로컬 심볼릭 링크다(git 제외). 따로 편집하지 않는다.
