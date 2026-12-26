# AGENTS.md — iam

<!-- 이 모듈 지침의 원본. CLAUDE.md는 @AGENTS.md로 가져오고 GEMINI.md는 심볼릭 링크다. -->

`modules/iam`는 로그인 세션·회원 관리, 관리자 API를 담당하는 도메인 라이브러리 모듈이다. 실행은 `modules/app`이 한다.
Base package: `com.media.bus.iam`

## 모듈 간 호출

- 다른 모듈에 제공: reservation의 `MemberLookupPort`를 `app`의 `ReservationMemberLookupAdapter`가 `MemberService.findByMemberId`로 구현한다. HTTP internal API는 두지 않는다.
- 정산에 제공(예정): `sales.service.CommissionPolicyQueryService`(readOnly) — 기준일 요율표·할증 자치구(`rateTablesOn`), 대행사 요율(`agencyRatesOn`), 판매자 유형(`sellerTypesOn`), 계약 오버라이드 요율(`overrides`, `(contractId, rate)`만). 판이 없으면 값이 빠지거나 null이고, 정산은 기본값으로 채우지 않고 보류한다. `overrides`는 레거시 `admin.repository.ContractCommissionOverrideRepository`를 직접 읽는 CM-7 전 임시 진입점이다.
- 다른 모듈을 사용: 관리자 기능은 `iam.port`의 `StopAdminPort`(정류장), `BookingStopLookupPort`(부킹용 정류장 값), `RegionLookupPort`(지역), `ReservationAdminPort`(예약), `ContractAdminPort`(계약), `ContractPricingAdminPort`(판매 조건), `ContentAdminPort`(콘텐츠·문의)를 쓴다. 구현은 `app`의 어댑터다. 포트 DTO는 `iam.port.dto.{stop,reservation}`에 두고, stop·reservation 클래스를 참조하지 않는다(enum은 이름 문자열). 기본값을 두지 않는다 — 어댑터가 필드를 빠뜨리면 컴파일이 실패해야 한다.
- 컨트롤러는 회원 정보를 `@CurrentMember MemberPrincipal`로만 받는다. `X-User-*` 헤더를 읽지 않는다.

## Database

- Schema: `auth`(회원·역할·권한·판매자·수수료), `audit`(감사 로그). ORM은 Exposed DAO, 변경은 Liquibase(`db/changelog/iam/`)다.
- V012(테스트 계약 정산 비율 오버라이드 정리)의 경위와 검증은 `docs/agents/one-time-cleanup-migrations.md`.

## 로그인 세션 정책

- **세션 ID를 밖으로 내보내지 않는다.** 세션 ID만 알면 그 회원으로 로그인된다. 응답·URL·로그·감사 로그에는 `LoginSession.displayId`를 쓴다.
- 세션에는 JSON 문자열만 담는다(`LoginSession.toAttributes`). 비밀번호·이메일·아이디 같은 개인정보는 담지 않는다.
- 유지 시간은 `auth.session`(application.yml)이 정한다: 일반 7일(최대 30일), 관리자 30분(최대 12시간). 최대 시간은 로그인할 때 세션에 적어 두고 `findMember`가 확인한다.
- **로그인을 바로 끊어야 하는 기능은 Facade(트랜잭션 밖)에서 감사 기록을 남긴 뒤 `LoginSessionService.endAllAfterCommit(memberId, 사유)`를 부른다.** 탈퇴·정지·비활성화·비밀번호 변경·재설정·초기화·역할 변경·대행사 거래 중지가 부르고 있다. 세션 저장소 장애면 ERROR만 남기고 업무는 성공으로 끝난다. 다만 세션 저장소 장애가 이어지면 처리됐는데 503일 수 있다(응답 직전에 요청자의 세션을 저장하다 실패하는 경우). 503을 받으면 다시 조회해 확인한다. 강제 로그아웃만 Facade가 확인 트랜잭션이 끝난 뒤, 감사 기록 전에 `endAll`을 불러 장애면 503으로 실패하고 감사 기록도 없다(회원 행을 잠근 채 Valkey를 부르지 않는다). 빠뜨려도 5분(`recheck-interval`)마다 DB의 상태·역할·권한을 다시 확인해 끊지만, 그동안은 계속 쓸 수 있다.
- 역할의 권한 목록을 바꾸면(회원이 아니라 역할 전체) 최대 5분 늦게 반영된다.
- **활성 최고 관리자를 줄이는 변경(역할 변경·정지·탈퇴·비활성화)은 같은 트랜잭션에서 상태·역할을 바꾸기 전에 `ActiveMasterGuard`를 부른다.** 마지막 한 명이면 409 `A0067`이다. 본인 역할은 바꿀 수 없고(400 `A0065`), 최고 관리자 역할의 `MANAGE`는 해제할 수 없다(400 `A0066`).
- **회원 상태는 `MemberEntity.transition(MemberStatusAction, 사유, 바꾼 회원)`으로만 바꾼다.** 허용 상태와 거절 코드는 `MemberStatusAction`이 정하고 이력이 함께 남는다.
- **상태·비밀번호·역할을 바꾸기 전에 회원 행을 `MemberRepository.findByIdForUpdate`로 잠근다.** 잠금 순서는 회원 행(여러 개면 ID 오름차순 `findAllByIdsForUpdate`) → 최고 관리자 역할 행(`ActiveMasterGuard`)이다. 역할 권한 할당·해제는 요청자의 회원 행만 잠그고 역할 행은 잠그지 않는다(동시 할당은 유니크 제약이 막는다). 회원 행을 따로 잠그면 서로 정지하는 두 요청이 교착한다. 잠그며 읽은 엔티티는 먼저 읽어 둔 것이어도 새 값으로 바뀐다. 잠그기 전에 변수로 꺼낸 값(상태, 역할, 비밀번호 버전)은 옛 값이므로 판단은 잠근 뒤에 읽은 값으로 한다.
- **관리자가 회원 계정·권한을 바꾸거나 강제 로그아웃할 때는 요청자 행을 잠그고, 지금 `ACTIVE`가 아니면 403 `A0069`로 거절한다. 새로 만드는 기능도 확인한다.** 대상 회원이 있으면(정지·해제·역할 변경·비밀번호 초기화·파트너 임시 비밀번호·강제 로그아웃) `lockWithActiveRequester`로 대상과 요청자 행을 한 번에 ID 순서로 잠그고, 없으면(관리자·파트너 계정 생성, 역할 권한 할당·해제) 트랜잭션 첫 줄에서 `lockActiveRequester`를 부른다. 세션 끊기가 실패하면 정지된 관리자의 세션이 최대 5분 남기 때문이다. 요청자의 역할은 DB로 다시 보지 않는다. 본인 정지(400 `A0011`)와 본인 해제(400 `A0068`)도 거절한다.
- 정지하면 `passwordRevision`이 바뀐다. 해제해도 정지 전의 세션과 재설정 토큰은 통하지 않는다. 이미 정지된 회원을 다시 정지하면 상태·이력·버전은 그대로 두고 세션만 다시 끊는다(앞서 끊지 못한 세션을 끊는 방법이다).
- 이메일은 `normalizeEmail()`(공백 제거·소문자)로 저장하고 비교한다. 대소문자만 다른 옛 회원이 여럿이면 입력과 글자가 같은 회원만 고른다(`pickByEmail`).
- 관리자 계정은 일반 로그인(`/api/v1/auth/login`)과 재활성화를 쓸 수 없다(403 `A0019`). 관리자 로그인은 관리자 계정만 받는다(403 `A0020`).
- 최고 관리자가 만든 계정과 비밀번호를 초기화한 회원(`POST /api/v1/admin/members/{memberId}/temporary-password`, 일반 회원 포함)은 비밀번호를 바꾸기 전까지 비밀번호 변경·로그아웃·내 정보 말고는 403 `A0034`다(`auth.member.password_change_required`, `ApiPathPolicy.isAllowedBeforePasswordChange`).
- 로그인이 필요하거나 끝났으면 401 `A0031`이다. 프런트는 **이 코드일 때만** 로그아웃한다. 비밀번호 불일치 같은 다른 401에 이 코드를 쓰지 않는다.
- `/api/v1/admin` 하위 컨트롤러는 `@Authorize`가 필수다. `AdminControllerAuthorizeCoverageTest`가 누락을 막는다. 최고 관리자·개발자 관리자 + MANAGE는 `@ManagersOnly`, 최고 관리자 + MANAGE는 `@MasterOnly`(`iam.support`)를 쓰고, 같은 대상에 `@Authorize`와 함께 달지 않는다.

## 판매자·수수료 요율

상세(기간 겹침 검사, 판 고르기, 시작일 하한, 묶음 등록, 할증 자치구 검증, 감사 형식, PostgreSQL 검증)는 `docs/agents/iam-sales-commission.md`. 이 영역을 고치기 전에 읽는다.

- 파트너(대행사)는 조직 데이터 `auth.sales_agency`이고, 로그인하는 직원은 `PARTNER` 회원 유형으로 회사 하나에 속한다(아래 "파트너 계정"). 직원의 급여형·인센티브형은 권한과 따로 적용 기간 데이터(`auth.seller_type_period`)다.
- 요율표·할증 자치구·대행사 요율은 **쌓기만 하는 판**이다. 고치거나 지우지 않는다.
- 요율 값, 대행사 이름, 할증 자치구는 관리자가 넣는다. 코드·시드·테스트·`.http`에 실제 값을 넣지 않는다(테스트는 더미 요율).

## 파트너 계정과 부킹 (`partner/` 패키지)

- 파트너 계정은 관리자 화면에서만 만든다(회원가입·역할 설정에 `PARTNER`가 나오지 않는다). 관리자 사이트로 로그인하고 `/api/v1/partner/**`와 인증·내 정보 경로만 쓸 수 있다. 그 밖의 관리자 경로는 403이다.
- **회사는 로그인한 회원에서만 정한다.** 요청의 회사 ID를 믿지 않는다. 다른 회사의 부킹은 404(`R0017`)이고 현황판에는 정류장·지역·상태·광고 종료일만 나온다(회사, 병원, 담당자, 가부킹 만료 일시, 부킹 ID는 내보내지 않는다).
- 회사를 거래 중지하거나 계정을 정지하면 로그인을 바로 끊는다. 거래 중지 회사의 직원은 로그인과 신청이 막히고(`A0049`), 그 회사 부킹은 승인·확정할 수 없다(`A0063`).
- 부킹 관리·계약 대상·등급별 단가·기존 판매분 API는 `ADMIN_MASTER`·`ADMIN_DEVELOPER` + `MANAGE`만 쓴다.
- 판매 구역은 부킹을 막지 않는다(파트너는 전 지역을 판다). 구역 데이터는 요율 기준이다.

## 감사 로그

- 관리자가 **값을 바꾸거나 회원·문의의 개인정보를 조회하는 API를 만들면** `AuditLogService`로 기록한다. 조회·작업은 `adminAction()`, 전후 값이 있으면 `adminChange()`를 쓴다. 동작은 `AdminAuditLogTest`가 확인한다.
- **감사 기록은 `@Transactional` 서비스 안이 아니라, 서비스가 끝난 뒤 트랜잭션 밖(Facade)에서 부른다.** 업무 트랜잭션이 커밋하고 DB 연결을 돌려준 뒤, 감사 로그가 자기 트랜잭션으로 저장된다(트랜잭션을 겹치지 않고 순서대로 나눈다). 서비스가 예외 없이 돌아왔으면 이미 커밋된 것이라 롤백된 작업은 남지 않는다. 기록에 트랜잭션 안에서만 읽을 수 있는 값(역할 이름, 바꾸기 전 값 등)이 필요하면 서비스가 그 값을 돌려준다(`AdminAuthorizationFacade`). `AuditOutsideTransactionTest`가 확인한다.
- **트랜잭션 안에서 부르면 기록하지 않고 ERROR만 남긴다.** 같은 트랜잭션에 넣으면 감사 저장 실패가 업무 커밋을 깨고, 따로 저장하려면 연결을 하나 더 써야 한다(`REQUIRES_NEW`는 `bus:no-requires-new`로 금지). 이 ERROR가 보이면 호출을 Facade로 옮긴다.
- **검색어, 입력한 로그인 아이디, 상담 메모 같은 원문을 남기지 않는다.** 검색은 조건 이름과 건수만, 없는 아이디는 해시만 남긴다. 입력값을 `detail`에 넣을 때는 문자열을 이어 붙이지 말고 `auditDetail()`로 JSON을 만든다.
- 예약·계약의 변경 전 값은 따로 조회하지 않고, 행을 잠근 reservation 모듈이 돌려준 값(`AdminValueChange`)을 쓴다.
- 429로 막힌 로그인 시도는 기록하지 않는다. 공격 중에 테이블이 불어난다.
- 대상별 감사 형식(action·기록 방식·detail)은 `docs/agents/iam-sales-commission.md`의 "감사 형식"을 따른다.

## 인증 API 호출 제한

- 한도는 `application.yml`의 `iam.rate-limit`에 있다. `count`가 0이면 제한하지 않는다. 넘으면 429 `A0033`이고, Valkey에 연결하지 못하면 503이다.
- **비밀번호가 맞는지 알려 주는 API를 새로 만들면 `AuthService` 첫 줄에서 `AuthRateLimiter`를 부르고, 기존 API와 같은 횟수를 쓴다.** 따로 세면 그만큼 더 시도할 수 있다. 비밀번호 계산보다 먼저 부른다.
- 비밀번호 재설정은 찾은 회원의 한도를 넘어도 429를 주지 않고 발송만 멈춘다. 429를 주면 가입 여부가 드러난다.
- `TRUSTED_PROXIES`를 지정하지 않고 배포하면 모든 방문자가 같은 IP로 세어져 전체 로그인이 막힌다.

## 메일 토큰 확인 (로컬)

메일 발송 전이라 이메일 인증·비밀번호 재설정 토큰은 Valkey에서 찾는다. 토큰만 있으면 비밀번호를 바꿀 수 있으므로 로그에 남기지 않는다.

```bash
valkey-cli --scan --pattern 'email-verify:*'      # 키의 뒷부분이 토큰, 값이 회원 ID
valkey-cli --scan --pattern 'password-reset:*'    # 값은 회원 ID:passwordRevision
```

두 토큰 모두 DB에 저장한 뒤에 지운다. 429나 DB 오류로 저장하지 못하면 같은 토큰으로 다시 시도할 수 있다. 재설정이 겹치면 행을 잠그고 `passwordRevision`을 비교해 하나만 저장한다.
재설정 토큰은 만들 때의 `passwordRevision`을 담는다. 그 뒤 비밀번호가 바뀌었거나 회원이 활성 상태가 아니면 확정할 때 거절한다.

## 비밀번호 계산

- **`PasswordVerifier`·`AuthMemberStore`** — 비밀번호 계산(BCrypt)과 그 앞뒤의 DB 작업. **`@Transactional` 안에서 비밀번호를 계산하지 않는다.** 계산하는 동안(약 100ms) DB 자리를 잡아 로그인이 몰리면 예약까지 429가 된다. 회원 조회(`AuthMemberStore`) → 계산(`PasswordVerifier`) → 다시 조회해 확인·저장(`AuthMemberStore`) 순으로 나눈다(`PasswordHashLoadTest`)

## 참조 문서

| 문서 | 읽을 때 | 경로 |
|---|---|---|
| 판매자·수수료 요율 | `sales/` 패키지, 요율 판·판매자 유형 기간, 그 감사 기록을 고칠 때 | `docs/agents/iam-sales-commission.md` |
| 한 번만 도는 정리 마이그레이션 | V012를 다루거나 `CommissionOverrideCleanupPostgresIT`를 돌릴 때 | `docs/agents/one-time-cleanup-migrations.md` |
