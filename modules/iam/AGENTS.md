# AGENTS.md — iam

<!-- 이 모듈 지침의 원본. CLAUDE.md는 @AGENTS.md로 가져오고 GEMINI.md는 심볼릭 링크다. -->

`modules/iam`는 로그인 세션·회원 관리, 관리자 API를 담당하는 도메인 라이브러리 모듈이다. 실행은 `modules/app`이 한다.
Base package: `com.media.bus.iam`

## Build

```bash
./gradlew :modules:iam:test
./gradlew :modules:app:bootRun --args='--spring.profiles.active=local'   # 실행은 app 모듈
```

## Dependencies

- `modules/common` — 공통 인프라
- `modules/auth-contract` — `MemberPrincipal`, `LoginSite`, `MemberType`
- `spring-session-core` — 세션 저장소 인터페이스. Valkey 연결·쿠키 설정은 `app`에 있다

## 패키지 구조

```
modules/iam/src/main/kotlin/com/media/bus/iam/
  admin/                 # 어드민 회원 관리
    controller/AdminController
    service/AdminMemberService
    guard/AdminRegisterRequestValidator
    dto/CreateAdminMemberRequest
  auth/                  # 인증 (로그인, 가입)
    controller/AuthController
    service/AuthService
    service/RoleResolutionService   # 회원 역할 조회 공통 서비스
    service/MemberPrincipalService  # DB의 상태·역할·권한으로 MemberPrincipal 생성
    session/             # LoginSessionService(세션 시작·확인·종료), LoginSession(세션에 담는 값), LoginSessionProperties
    entity/              # RoleEntity, PermissionEntity, MemberRoleEntity, RolePermissionEntity (Exposed DAO)
    repository/          # RoleRepository, MemberRoleRepository, RolePermissionRepository
    guard/               # RegisterRequestValidator
    dto/                 # LoginRequest, RegisterRequest, SessionResponse
    result/AuthResult    # IAM 전용 Result 코드 (A 접두사)
  member/                # 회원 관리
    controller/MemberController   # 회원 본인 조회·수정·탈퇴
    service/MemberService
    entity/MemberEntity           # Exposed DAO, DateBaseTable 상속
    entity/enumerated/MemberStatus
    repository/MemberRepository
    dto/                 # MemberResponse 등
  port/                  # StopAdminPort, ReservationAdminPort (구현은 app 어댑터)
    dto/{stop,reservation}/   # 포트 입출력 DTO
  sales/                 # 판매자(대행사·직원 유형)와 수수료 요율 판
    controller/          # AdminSalesController(/api/v1/admin/sales), AdminCommissionPolicyController(/api/v1/admin/commission)
    service/             # SalesAgencyService, SellerTypeService, CommissionRateService, CommissionPolicyQueryService(정산용 공개 진입점)
    facade/              # 감사 기록
    query/               # CommissionPolicyQueryService 반환 DTO
```

## 주요 API

| Method | Path | 설명 |
|--------|------|------|
| POST | `/api/v1/auth/register` | 회원 가입 (이메일 인증 토큰 발급) |
| POST | `/api/v1/auth/login` | 로그인 → 세션 쿠키(HttpOnly). 본문에는 아무 값도 주지 않는다 |
| GET  | `/api/v1/auth/verify-email` | 이메일 인증 (Redis 1회성 토큰) |
| POST | `/api/v1/auth/logout` | 로그아웃 (현재 세션 삭제) |
| GET·DELETE | `/api/v1/auth/sessions` | 내 세션 목록 · 나머지 기기 로그아웃 |
| POST | `/api/v1/auth/admin/login` | 관리자 사이트 로그인. 관리자 계정만 허용, 관리자 전용 쿠키 |
| POST | `/api/v1/auth/admin/logout` | 관리자 세션 로그아웃 |
| POST | `/api/v1/auth/admin/reactivate` | INACTIVE 관리자 계정 재활성화 (일반 재활성화는 관리자 계정을 받지 않음) |
| GET | `/api/v1/admin/regions` | 시도·시군구 지역 목록(`level`·`parentCode`). `StopAdminPort` → stop `RegionService` |

**모듈 간 호출**
- 다른 모듈에 제공: reservation의 `MemberLookupPort`를 `app`의 `ReservationMemberLookupAdapter`가 `MemberService.findByMemberId`로 구현한다. HTTP internal API는 두지 않는다.
- 정산에 제공(예정): `sales.service.CommissionPolicyQueryService`(readOnly) — 기준일 요율표·할증 자치구(`rateTablesOn`), 대행사 요율(`agencyRatesOn`), 판매자 유형(`sellerTypesOn`), 계약 오버라이드 요율(`overrides`, `(contractId, rate)`만). 판이 없으면 값이 빠지거나 null이고, 정산은 기본값으로 채우지 않고 보류한다. `overrides`는 레거시 `admin.repository.ContractCommissionOverrideRepository`를 직접 읽는 CM-7 전 임시 진입점이다.
- 다른 모듈을 사용: 관리자 기능은 `iam.port.StopAdminPort`·`ReservationAdminPort`를 쓴다. 구현은 `app`의 어댑터다. 포트 DTO는 `iam.port.dto.{stop,reservation}`에 두고, stop·reservation 클래스를 참조하지 않는다(enum은 이름 문자열). 기본값을 두지 않는다 — 어댑터가 필드를 빠뜨리면 컴파일이 실패해야 한다.
- 컨트롤러는 회원 정보를 `@CurrentMember MemberPrincipal`로만 받는다. `X-User-*` 헤더를 읽지 않는다.

## Database

- Schema: `auth` (Role, Permission, MemberRole, RolePermission)
- Schema: `member` (Member 엔티티)
- ORM: Exposed DAO 패턴
- Migration: Liquibase (`src/main/resources/db/changelog/`)
- V012는 개발 DB에서 한 번만 도는 테스트 계약 정산 비율 오버라이드 정리다. reservation V004보다 먼저 커밋되므로 V004가 상한에 걸려 멈추면 지운 오버라이드는 수동으로 복구한다(리뷰 R1). `CommissionOverrideCleanupPostgresIT`(기본 비활성)가 상한 멈춤과 정리를 일회용 PostgreSQL에서 확인한다. 테스트마다 DB(`iam_cleanup_it*`)를 지우고 다시 만든다.

```bash
docker run -d --rm --name iam-it-pg -e POSTGRES_PASSWORD=it -p 25434:5432 postgres:18.3
IAM_IT_JDBC_URL=jdbc:postgresql://localhost:25434/postgres \
  ./gradlew :modules:iam:test --tests "*CommissionOverrideCleanupPostgresIT"
docker stop iam-it-pg
```

## 로그인 세션 정책

- **세션 ID를 밖으로 내보내지 않는다.** 세션 ID만 알면 그 회원으로 로그인된다. 응답·URL·로그·감사 로그에는 `LoginSession.displayId`를 쓴다.
- 세션에는 JSON 문자열만 담는다(`LoginSession.toAttributes`). 비밀번호·이메일·아이디 같은 개인정보는 담지 않는다.
- 유지 시간은 `auth.session`(application.yml)이 정한다: 일반 7일(최대 30일), 관리자 30분(최대 12시간). 최대 시간은 로그인할 때 세션에 적어 두고 `findMember`가 확인한다.
- **로그인을 바로 끊어야 하는 기능은 `LoginSessionService.endAll(memberId)`를 부른다.** 탈퇴·정지·비활성화·비밀번호 변경·역할 변경이 부르고 있다. 빠뜨려도 5분(`recheck-interval`)마다 DB의 상태·역할·권한을 다시 확인해 끊지만, 그동안은 계속 쓸 수 있다.
- 역할의 권한 목록을 바꾸면(회원이 아니라 역할 전체) 최대 5분 늦게 반영된다.
- 관리자 계정은 일반 로그인(`/api/v1/auth/login`)과 재활성화를 쓸 수 없다(403 `A0019`). 관리자 로그인은 관리자 계정만 받는다(403 `A0020`).
- 최고 관리자가 만든 계정은 비밀번호를 바꾸기 전까지 비밀번호 변경·로그아웃·내 정보 말고는 403 `A0034`다(`auth.member.password_change_required`, `ApiPathPolicy.isAllowedBeforePasswordChange`).
- 로그인이 필요하거나 끝났으면 401 `A0031`이다. 프런트는 **이 코드일 때만** 로그아웃한다. 비밀번호 불일치 같은 다른 401에 이 코드를 쓰지 않는다.
- `/api/v1/admin` 하위 컨트롤러는 `@Authorize`가 필수다. `AdminControllerAuthorizeCoverageTest`가 누락을 막는다.

## 판매자·수수료 요율

- 대행사는 회원 유형이 아니라 로그인 없는 조직 데이터(`auth.sales_agency`)다. 직원의 급여형·인센티브형은 권한과 따로 적용 기간 데이터(`auth.seller_type_period`)다.
- 판매자 유형 기간은 활성 관리자 회원에게만 넣는다. 겹침은 DB 제외 제약이 아니라 **회원 행을 `FOR UPDATE`로 잠근 뒤 서비스가 검사한다**(btree_gist가 reservation 스키마에 있고 iam changelog가 먼저 돈다). 새 기간은 마지막 기간의 시작일보다 뒤에서 시작해야 하고, 끝나지 않은 이전 기간은 새 시작일 전날로 끝난다(그 기간 ID를 새 기간의 `closed_period_id`에 남긴다).
- 잘못 넣은 기간은 **그 회원의 마지막 기간이고 시작일이 하한(아래) 이후일 때만** 취소한다(`DELETE .../seller/{memberId}/type/{periodId}`, 행 삭제). 같은 회원 행 잠금을 쓰고, 그 기간이 자동으로 끝냈던 이전 기간은 종료일을 다시 비운다. 감사는 `SELLER_TYPE_ADD`·`SELLER_TYPE_CANCEL`이다(아래 "감사 로그").
- 요율표(`commission_rate_table`)·할증 자치구(`commission_premium_district_version`)·대행사 요율(`sales_agency_rate`)은 **쌓기만 하는 판**이다. 고치거나 지우지 않는다. 기준일의 판은 시작일이 기준일 이하인 것 중 가장 늦은 것이고, 같은 시작일이면 **등록 순번(`revision`)이 큰 판**이다(정정용). 순번은 등록을 직렬화한 뒤(요율표는 유형별·할증 자치구는 하나의 `pg_advisory_xact_lock`, 대행사 요율은 대행사 행 `FOR UPDATE`) 같은 시작일의 최대값 + 1로 매기고, 유니크 제약이 뒷받침한다. 앱 시계(`created_at`)나 UUID 순서로 판정하지 않는다.
- 판매자 유형 기간·요율표·할증 자치구·대행사 요율의 시작일은 **이번 달 1일(한국 날짜) 이후**만 받는다(400 `A0040`). 그보다 앞서 시작한 판매자 유형 기간은 취소도 하지 않는다(409 `A0046`). 요율은 판매월이 끝난 뒤 정산 때 고정되므로, 막을 것은 정산한 달의 소급이지 이번 달 안의 늦은 입력이 아니다. 하한 계산은 `SalesCalendar.earliestEffectiveFrom()` 한 곳에 있고, 정산 모듈이 생기면 "마지막으로 확정한 달의 다음 달 1일"로 바꾼다.
- 대행사 이름 중복은 검사 뒤 저장 전에 다른 요청이 먼저 저장해도 409 `A0036`이다(저장 직후 flush해서 유니크 위반 `23505`를 바꾼다).
- H2 테스트는 `pg_advisory_xact_lock`을 아무 일도 하지 않는 함수로 대신한다(`SalesTestDatabase`, `BusAppContextTest`). 직렬화는 `SalesCommissionPostgresIT`로 확인한다.
- **판매자 목록**(`GET /api/v1/admin/sales/sellers`)은 판매자 유형을 넣을 수 있는 회원(활성 관리자, `SellerTypeService`의 기준과 같은 상수)을 관리자 회원 검색과 같은 칸·정렬로 읽고, 그 회원들의 기간을 한 번에 읽어 기준일 유형(`sellerTypesOn`과 같은 판정)·다음 기간·취소할 수 있는 기간(취소와 같은 판정 `cancelRejection`)을 붙인다. 유형 조건(`SALARIED`·`INCENTIVE`·`NONE`)은 페이지 전에 회원 조회 조건으로 건다. 회원 개인정보를 주므로 `MEMBER_SEARCH`로 조건 이름과 건수만 남긴다.
- **요율 묶음 등록**(`POST /api/v1/admin/commission/policy-versions`)은 같은 시작일의 인센티브형·급여형 요율표와 할증 자치구 판 중 하나 이상을 한 트랜잭션에 쌓는다(모두 저장 또는 모두 실패, 셋 다 없으면 400 `A0047`). 검증은 단건 등록과 같은 함수(`requireTierFields`·`normalizeDistricts`)와 같은 요청 칸 제약(`CommissionRateTableFields`)이고, 모두 검사한 뒤 **인센티브형 → 급여형 → 할증 자치구 순서로** 잠가 교착을 막는다. 감사는 만들어진 판마다 단건과 같은 형식(`*_CREATE` + `supersededId`)으로 남긴다.
- **할증 자치구 코드는 stop 지역 기준 데이터(법정동코드 시도 2자리·시군구 5자리)로 검증한다.** 단건·묶음 모두 `normalizeDistricts`에서 `StopAdminPort.getRegionsByCodes`로 각 시군구가 있고 사용 중이며 상위가 함께 보낸 사용 중인 시도인지 확인하고, 아니면 400 `A0048`이다. 지금 정책(6.2·6.3, 강남·서초·송파)은 자치구 단위라 시도 전체 할증은 받지 않는다(`sigunguCode` 필수).
- 요율 값, 대행사 이름, 할증 자치구는 관리자가 넣는다. 코드·시드·테스트·`.http`에 실제 값을 넣지 않는다(테스트는 더미 요율).
- 기존 기본율 10%(`manager_commission`)와 `contract_commission_override`는 아직 남아 있다. 정리는 CM-7에서 한다.
- PostgreSQL 제약·행 잠금은 `SalesCommissionPostgresIT`(기본 비활성)로 확인한다. 일회용 DB만 가리킨다.

```bash
docker run -d --rm --name iam-it-pg -e POSTGRES_PASSWORD=it -p 25503:5432 postgres:18.3
IAM_IT_JDBC_URL=jdbc:postgresql://localhost:25503/postgres ./gradlew :modules:iam:test --tests "*SalesCommissionPostgresIT"
docker stop iam-it-pg
```

## 감사 로그

- 관리자가 **값을 바꾸거나 회원·문의의 개인정보를 조회하는 API를 만들면** `AuditLogService`로 기록한다. 조회·작업은 `adminAction()`, 전후 값이 있으면 `adminChange()`를 쓴다. 동작은 `AdminAuditLogTest`가 확인한다.
- **감사 기록은 `@Transactional` 서비스 안이 아니라, 서비스가 끝난 뒤 트랜잭션 밖(Facade)에서 부른다.** 업무 트랜잭션이 커밋하고 DB 연결을 돌려준 뒤, 감사 로그가 자기 트랜잭션으로 저장된다(트랜잭션을 겹치지 않고 순서대로 나눈다). 서비스가 예외 없이 돌아왔으면 이미 커밋된 것이라 롤백된 작업은 남지 않는다. 기록에 트랜잭션 안에서만 읽을 수 있는 값(역할 이름, 바꾸기 전 값 등)이 필요하면 서비스가 그 값을 돌려준다(`AdminAuthorizationFacade`). `AuditOutsideTransactionTest`가 확인한다.
- **트랜잭션 안에서 부르면 기록하지 않고 ERROR만 남긴다.** 같은 트랜잭션에 넣으면 감사 저장 실패가 업무 커밋을 깨고, 따로 저장하려면 연결을 하나 더 써야 한다(`REQUIRES_NEW`는 `bus:no-requires-new`로 금지). 이 ERROR가 보이면 호출을 Facade로 옮긴다.
- **검색어, 입력한 로그인 아이디, 상담 메모 같은 원문을 남기지 않는다.** 검색은 조건 이름과 건수만, 없는 아이디는 해시만 남긴다. 입력값을 `detail`에 넣을 때는 문자열을 이어 붙이지 말고 `auditDetail()`로 JSON을 만든다.
- 예약·계약의 변경 전 값은 따로 조회하지 않고, 행을 잠근 reservation 모듈이 돌려준 값(`AdminValueChange`)을 쓴다.
- 429로 막힌 로그인 시도는 기록하지 않는다. 공격 중에 테이블이 불어난다.
- 관리자 데이터의 감사 형식은 대상 성격에 따라 정한다. target은 그 행(엔티티·판·기간) 자신의 id이고, detail의 id 키는 `id`다. 같은 종류의 값 맵은 Facade의 헬퍼 하나(`agencyValues`·`periodValues`·`rateTableValues` 등)로 만든다.

| 대상 | action | 기록 | detail |
|---|---|---|---|
| 고칠 수 있는 엔티티(대행사) | `*_CREATE`·`*_CHANGE` | `CREATE`는 `adminAction`, `CHANGE`는 `adminChange` | 값 맵, 전후 값(같은 키) |
| 쌓기만 하는 판(요율표·할증 자치구·대행사 요율·판매 조건) | `*_CREATE`, 시작 전 판 삭제는 `*_DELETE` | `adminAction` | 새 판 값 전체 + `supersededId`(그 시작일에 적용되던 이전 판 id, 없으면 null). 판매 조건은 아직 `supersededId`가 없다 |
| 기간(판매자 유형) | `SELLER_TYPE_ADD`·`SELLER_TYPE_CANCEL` | `adminAction` | ADD: 새 기간 값 + `closedPeriodId`·`closedPeriodTo`(자동으로 끝낸 이전 기간과 그 종료일), CANCEL: 취소한 기간 값 + `reopenedPeriodId`·`reopenedPeriodTo`(다시 연 이전 기간과 비운 종료일). 해당이 없으면 null |

- 서비스는 감사에 쓸 전후 값을 `sales.dto.Change<T>(before, after)`로 돌려준다(판은 before가 대신한 이전 판). 판매자 유형은 `SellerTypePeriodChange(period, linked)`다.

## 인증 API 호출 제한

- 한도는 `application.yml`의 `iam.rate-limit`에 있다. `count`가 0이면 제한하지 않는다. 넘으면 429 `A0033`이고, Valkey에 연결하지 못하면 503이다.
- **비밀번호가 맞는지 알려 주는 API를 새로 만들면 `AuthService` 첫 줄에서 `AuthRateLimiter`를 부르고, 기존 API와 같은 횟수를 쓴다.** 따로 세면 그만큼 더 시도할 수 있다. 비밀번호 계산보다 먼저 부른다.
- 비밀번호 재설정은 찾은 회원의 한도를 넘어도 429를 주지 않고 발송만 멈춘다. 429를 주면 가입 여부가 드러난다.
- `TRUSTED_PROXIES`를 지정하지 않고 배포하면 모든 방문자가 같은 IP로 세어져 전체 로그인이 막힌다.

## 메일 토큰 확인 (로컬)

메일 발송 전이라 이메일 인증·비밀번호 재설정 토큰은 Valkey에서 찾는다. 토큰만 있으면 비밀번호를 바꿀 수 있으므로 로그에 남기지 않는다.

```bash
valkey-cli --scan --pattern 'email-verify:*'      # 키의 뒷부분이 토큰, 값이 회원 ID
valkey-cli --scan --pattern 'password-reset:*'
```

## 주요 서비스

- **`RoleResolutionService`** — 회원 역할 조회 공통 서비스. AuthService, MemberService에서 공유
- **`LoginSessionService`** — 로그인 세션 시작·확인·종료. `app`의 인증 필터와 컨트롤러가 함께 쓴다
- **`AuthService`** — 가입, 로그인(아이디·비밀번호 확인), 이메일 인증, 비밀번호 변경·초기화. 세션은 만들지 않는다
- **`PasswordVerifier`·`AuthMemberStore`** — 비밀번호 계산(BCrypt)과 그 앞뒤의 DB 작업. **`@Transactional` 안에서 비밀번호를 계산하지 않는다.** 계산하는 동안(약 100ms) DB 자리를 잡아 로그인이 몰리면 예약까지 429가 된다. 회원 조회(`AuthMemberStore`) → 계산(`PasswordVerifier`) → 다시 조회해 확인·저장(`AuthMemberStore`) 순으로 나눈다(`PasswordHashLoadTest`)
- **`AuditLogService`** — 감사 로그 기록. 저장에 실패해도 예외를 던지지 않는다. 아래 "감사 로그" 참고
- **`MemberService`** — 회원 조회·수정. `findByMemberId`는 reservation 회원 재검증 포트 어댑터도 쓴다
