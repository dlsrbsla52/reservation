# AGENTS.md — reservation

<!-- 이 모듈 지침의 원본. CLAUDE.md는 @AGENTS.md로 가져오고 GEMINI.md는 심볼릭 링크다. -->

`modules/reservation`은 버스 예약 핵심 비즈니스를 담당하는 도메인 라이브러리 모듈이다. 실행은 `modules/app`이 한다.
Base package: `com.media.bus.reservation`

## 설계 패턴

- **Facade 패턴** — 타 모듈 포트 호출(트랜잭션 외부)과 DB 저장(트랜잭션 내부)을 명시적으로 분리. 관리자 진입점(`ReservationFacade`의 admin 메서드, `InternalContractFacade`)이 입력 검증을 맡는다
- **IAM 재검증** — 계약 생성 시 `memberId`가 있으면 `MemberLookupPort`로 iam DB에서 회원을 다시 확인한다
- **모듈 경계** — stop·iam 데이터는 Repository 직접 참조 금지 → 포트(`StopLookupPort`, `MemberLookupPort`) 경유. 이 모듈은 다른 도메인 모듈에 Gradle 의존하지 않는다

## 선점(hold) 정책

- **선착순 즉시 선점** — 회원 예약과 파트너 부킹은 같은 `reservation` 테이블을 쓰고(`channel`로 구분), 생성 즉시 정류소 광고면(`stop_id` + `slot_no`)을 선점한다. 광고면당 진행 중(`PENDING`/`CONSULTING`/`APPROVED`/`CONFIRMED`) 건은 1건이고, 이미 선점된 광고면 요청은 즉시 거절한다(`R0007`).
- **만료** — 회원 예약의 선점은 `reservation.hold.duration`(7일) 뒤 `EXPIRED`로 끝난다. 상담 시작(`CONSULTING`) 시 그 시점부터 다시 계산하고, 관리자가 연장할 수 있다. 정리는 `ReservationHoldExpiryScheduler`와 예약 생성 시점의 만료 확인이 함께 한다.
- **회원당 한도** — 회원이 동시에 선점할 수 있는 수는 `reservation.hold.max-active-per-member`다. 동시 요청이 한도를 넘지 못하게 예약 저장은 회원별로 한 번에 하나만 처리하고(`booking_lock` 행을 `SKIP LOCKED`로 잠근다), 겹치면 기다리지 않고 거절한다(`R0014`). 기다리게 하면 회원 한 명이 DB 자리를 모두 차지할 수 있다.
- **만료된 선점을 되살릴 때도 한도를 본다** — 만료 시각이 지난 건은 한도에서 빠지므로, 회원 예약의 연장·상담 시작과 파트너 부킹의 승인·기한 변경은 그 건이 만료됐으면 회원·거래처를 잠그고 다시 세어 신청과 같은 코드(`R0009`, 잠금이 겹치면 `R0014`)로 거절한다. 만료되지 않은 건은 이미 한도에 들어 있어 세지 않는다. 만료된 건을 되살리는 경로를 새로 만들면 같은 확인을 넣는다. 부킹 확정은 예외다. 만료됐지만 정리되지 않은 가부킹 완료도 한도를 보지 않고 확정한다(`PartnerBookingConfirmSpecTest`).
- **계약 독점** — 같은 광고면에서 점유 계약(`PENDING`/`ACTIVE`)의 기간은 겹칠 수 없다(`C0004`). 희망 시작일 하루(한국 시각 0시부터 다음 날 0시 전까지)와 겹치는 점유 계약이 있으면 예약 단계에서 거절한다(`R0008`).
- **확정 부킹이 있는 정류장에도 직접 계약은 저장된다** — 의도한 정책이다. 직접 계약 등록은 부킹을 보지 않는다(`PartnerBookingConfirmPostgresIT`가 고정한다).
- **희망 계약 시작일은 필수** — `desiredContractStartDate`는 컬럼이 V001부터 NOT NULL이고 요청 DTO도 non-null이다. 빠지면 역직렬화 단계에서 400/`00260`이다.
- **요청 본문의 null 원소** — MVC의 Jackson은 Kotlin nullability를 검사하지 않는다(`Set<UUID>`에 `""`·`null`이 null 원소로 들어온다). 원소 위치의 `@NotNull`은 Kotlin이 바이트코드에 남기지 않아 동작하지 않으므로, DTO `init`에서 막는다(`CreateStopReservationRequest`).
- **정합성은 DB가 보장한다** — 부분 유니크 인덱스 `uq_reservation_active_slot`, 제외 제약 `ex_contract_slot_period`, 상태 전이의 `SELECT ... FOR UPDATE`. 이 조건은 `ReservationStatus.holdsSlot`, `ContractStatus.occupiesSlot`과 같아야 하므로 한쪽을 바꾸면 changelog도 함께 바꾼다.
- **Redis 게이트(`StopHoldGate`)는 부하 차단용** — 몰린 요청 중 1건만 DB로 보낸다. 정합성을 맡기지 않으며 Redis 장애 시 통과시킨다. Redis 연산은 트랜잭션 밖(Facade)에서만 한다.
- **게이트를 얻은 뒤의 일은 `StopHoldGate.holding(pass) { }` 안에서 한다** — 성공이나 이미 잡힌 정류장이면 점유로 확정하고, 그 밖의 실패면 놓는다. 얻지 못한 게이트는 확정하지도 놓지도 않는다.
- **묶음 신청은 정류장마다 결과를 돌려준다** — 정류장은 `StopResolutionService.lookUpForSale`로 한 번에 조회하고, 조회가 실패하면 정류장마다 같은 코드를 준다. 회원 예약은 게이트를 처음 얻었을 때 조회한다(모두 게이트에서 거절된 요청은 DB에 가지 않는다). 한 정류장에서 난 예외가 앞에서 저장한 정류장의 결과를 지우지 않게 한다.
- **묶음 처리 중에는 정류장 정보가 오래될 수 있다** — 처음에 한 번 읽은 이름과 부킹 가능 여부로 묶음 끝까지 저장한다(조회를 줄이려고 정한 것이다). 그사이 등급표가 바뀌어 판매 대상에서 빠진 정류장도 신청될 수 있다. 파트너 부킹은 승인과 확정에서 등급을 다시 확인한다(`R0015`). 회원 예약의 계약 전환은 등급을 다시 보지 않는다.
- **현재 상태의 원본은 `reservation.status`** — `reservation_consultation`은 이력이다. 상태 변경은 `ReservationService`의 전이 메서드로만 하고 두 곳을 같은 트랜잭션에서 쓴다. `COMPLETED`는 계약 전환(`completeToContract`)으로만 된다.
- **제약 위반 변환** — Exposed DAO는 쓰기를 커밋까지 미루므로, 제약 위반을 409로 돌려주려면 서비스 안에서 `common.persistence.flushTranslating`으로 먼저 내보낸다.
- **광고면 확장** — 지금은 모든 row가 `StopSlot.DEFAULT_NO`(1)이다. 면이 여러 개가 되면 요청 DTO에서 면 번호를 받아 넘긴다.

검증: 위 동작은 PostgreSQL 기능(부분 유니크 인덱스, 제외 제약, 행 잠금)에 기대므로 목이나 H2로는 확인할 수 없다. `StopHoldPostgresIT`(CI에서 돌고 로컬은 환경변수가 있을 때만)가 새로 만든 DB에 Liquibase changelog를 적용하고 실제 서비스를 여러 스레드에서 동시에 호출한다. Spring 컨텍스트 없이 서비스를 직접 만들므로 `@Transactional` 대신 호출마다 Exposed `transaction {}`으로 감싼다.

```bash
docker run -d --rm --name reservation-it-pg -e POSTGRES_PASSWORD=it -p 25433:5432 postgres:18.3
RESERVATION_IT_JDBC_URL=jdbc:postgresql://localhost:25433/postgres \
  ./gradlew :modules:reservation:test --tests "*StopHoldPostgresIT"
docker stop reservation-it-pg
```

`StopHoldRedisPostgresIT`는 Valkey도 필요하다. 일회용 Valkey를 띄우고 `RESERVATION_IT_REDIS_PORT`에 그 포트를 준다(둘 중 하나라도 없으면 건너뛴다). 게이트 토큰 비교를 보는 `StopHoldGateRedisIT`는 Valkey만 있으면 된다.

같은 방식의 IT: 만료된 선점 되살리기의 한도는 `HoldRevivalLimitPostgresIT`, 계약 행 잠금은 `ContractRowLockPostgresIT`, 계약 기간 제외 제약은 `ContractPeriodConstraintPostgresIT`, 판매 조건 목록의 스냅숏은 `ContractPricingPolicyListPostgresIT`.

접속 계정은 `RESERVATION_IT_DB_USER` / `RESERVATION_IT_DB_PASSWORD`로 바꾼다(기본 postgres / it). DB를 만들고 지우므로 개발·운영 서버를 가리키지 않는다. 모든 IT를 한 번에 돌리는 방법은 `docs/agents/integration-tests.md`.

## 파트너 부킹 (`booking/`, `contracttarget/` 패키지)

진입점은 `PartnerBookingFacade`·`ContractTargetFacade`다. 거래처 거래 중지와 정류장 등급처럼 다른 모듈이 아는 것은 부르는 쪽(iam)이 확인한다.

- **상태** — 신청 `PENDING`(가부킹 신청) → 승인 `APPROVED`(가부킹 완료) → 확정 `CONFIRMED`. 되돌리면 `APPROVED`이고, 정류장을 풀려면 이어서 가부킹을 취소한다. 회원 예약은 이 상태를 쓰지 않는다.
- **승인·반려·가부킹 취소·되돌리기·기한 변경은 건별, 확정과 확정 정보 수정은 전부 아니면 전무다.** 확정은 모든 건을 확인한 뒤에 쓴다. 한 그룹(`booking_confirm_group`)에는 같은 거래처의 부킹만 묶는다(`R0021`).
- **확정 정보 수정은 새 그룹과 새 줄을 만든다.** 앞 그룹과 앞 줄은 기록이라 고치지 않는다. 글자 칸(시안·관리보고일자·교체·비고)만 지금 줄에서 고친다.
- **만료는 기본이 없음이다**(`hold_expires_at`이 null). 기본 유지 일수는 관리자 설정이고, `CONFIRMED`는 만료 일시를 가질 수 없다(`ck_reservation_confirmed_no_expiry`). 만료 조건을 새로 쓸 때 null을 빠뜨리지 않는다.
- **잠금 순서는 거래처·회원 → 정류장(키 순) → 부킹 행(ID 순) → 계약 대상이다.** 부킹 행을 쥔 채 정류장 잠금을 기다리지 않는다. 새 쓰기 경로도 이 순서를 지킨다.
- **단가·등급·지역은 확정할 때의 값을 줄에 저장한다.** 나중에 등급표나 단가가 바뀌어도 그대로다.
- **담당자명·연락처·메일·병원명·사업자등록번호는 로그와 감사 로그에 남기지 않는다.** 파트너 응답에는 단가·등급·계약 대상의 번호와 주소를 넣지 않는다.
- 기존 판매분 넣기(`ExistingSaleService`)는 납부가 끝난 0원 계약을 만들고 `contract.origin = EXISTING_SALE`로 표시한다. 정산은 이 계약을 실적에서 빼야 한다.
- 검증: 동시 신청·확정·판매분은 `PartnerBookingPostgresIT`·`ExistingSalePostgresIT`·`BookingConfirmTargetLockPostgresIT` 등(`RESERVATION_IT_JDBC_URL`).

## 판매 조건과 금액 계산

근거는 로컬 정책 문서 3.2절·5장이다. 금액·비율·보너스 개월은 이 저장소의 코드·테스트·문서·`.http`에 옮기지 않는다(테스트는 3%·11%·할증 12,345원·정가 111,111원 같은 정책과 무관한 더미 값).

- **판매 조건은 데이터다** — 할인 구간·보너스 개월·단기 할증·혜택 개월 범위·연간 무료 시안 변경·해지 통보 일수·해지월 이후 청구 개월을 `contract_pricing_policy`(+ `_plan_rule`, `_discount_tier`)에 적용 시작일 이력으로 둔다. **시드를 넣지 않는다.** 관리자 API는 iam `/api/v1/admin/contract/pricing-policies`(ADMIN_MASTER + MANAGE).
- **판 고르기** — 기준일에 적용 시작일이 기준일 이하인 가장 늦은 판을 쓴다(`ContractPricingPolicyService.findRuleEffectiveOn`). 없으면 409 `C0024`. 기준일은 체결일(KST)이다(정책 Q19).
- **적용된 판은 바꾸지 않는다** — 적용 시작일은 내일(KST) 이후만 받고(`C0022`), 오늘 이전 판은 지우지 못한다(`C0025`). 삭제는 판을 `FOR UPDATE`로 잠근 뒤에 오늘을 정한다. 바꾸려면 다음 판을 등록한다. 같은 적용 시작일은 409 `C0026`(동시 등록은 유니크 제약에서 같은 코드로 바꾼다).
- **`PricingRule`이 값 검증을 맡고 DB CHECK가 같은 범위를 막는다** — 납부 방식마다 한 번, 할인 구간은 최소 유상 정류장 수 1부터 오름차순, 할인율 0~100(소수 2자리), 금액은 원 단위. 단기 할증이 붙는 개월(1~상한)과 혜택 개월은 겹치지 않는다(`C0027`, 정책 리뷰 R4). 한쪽 범위를 바꾸면 V005 CHECK도 changelog로 바꾼다. 저장된 판이 검증을 통과하지 못하면(구간 구조처럼 CHECK가 못 막는 손상) 400이 아니라 500(`00130`)과 판 ID 로그로 끝난다.
- **저장 자릿수** — 금액·할인율은 소수 2자리로 저장하고, 등록 응답도 `PricingRule.normalized()`로 같은 자릿수로 돌려준다.
- **`ContractPriceCalculator.quote`** — 할인 구간은 "유상 정류장 수 이하인 가장 큰 구간", 할인·보너스 개월·무료 시안 변경은 계약 개월 수가 혜택 범위 안일 때만, 단기 할증은 상한 개월 이하일 때 정류장마다 붙는다. 할인은 정류장별 (정가 월액 + 할증)에 적용해 **원 미만을 버린 뒤**(정책 Q18) 청구 개월을 곱한다. 보너스 개월은 노출 개월에만 더한다. 전부 무상이면 400 `C0016`.
- **무상 줄** — 정가 월액만 남기고 할증·할인 후 월 금액·정가 합계·판매 합계는 0이다. 그래서 묶음 정가·판매 합계는 줄 합계와 같고, 무상 줄은 할인액에 들어가지 않는다. 할인 개수에서도 뺀다.
- 검증: 계산 규칙은 `ContractPriceCalculatorTest`·`PricingRuleTest`, 저장·적용 시작일·삭제·CHECK·동시 등록은 `ContractPricingPolicyPostgresIT`(위와 같은 `RESERVATION_IT_JDBC_URL`로 실행), API 오류 코드는 app의 `AdminContractPricingApiTest`.

## Database

- Schema: `reservation`. ORM은 Exposed DAO, 변경은 Liquibase(`db/changelog/reservation/`)다.
- V004(테스트 예약·계약 정리)의 경위와 `TestDataCleanupPostgresIT`는 `docs/agents/one-time-cleanup-migrations.md`.
