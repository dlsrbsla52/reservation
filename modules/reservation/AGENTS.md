# AGENTS.md — reservation

<!-- 이 모듈 지침의 원본. CLAUDE.md는 @AGENTS.md로 가져오고 GEMINI.md는 심볼릭 링크다. -->

`modules/reservation`은 버스 예약 핵심 비즈니스를 담당하는 도메인 라이브러리 모듈이다. 실행은 `modules/app`이 한다.
Base package: `com.media.bus.reservation`

## Build

```bash
./gradlew :modules:reservation:test
./gradlew :modules:app:bootRun --args='--spring.profiles.active=local'   # 실행은 app 모듈
```

## Dependencies

- `modules/common` — 공통 인프라
- `modules/auth-contract` — `MemberPrincipal`, `MemberType`, `@Authorize`

## 패키지 구조

```
modules/reservation/src/main/kotlin/com/media/bus/reservation/
  contract/              # 계약 도메인
    controller/ContractController   # 회원 본인 계약 조회 (관리자 생성·조회는 InternalContractFacade — iam admin → app 어댑터 경유)
    service/ContractFacade          # 타 모듈 조회(트랜잭션 외부) + DB 저장(트랜잭션 내부) 분리
    service/InternalContractFacade  # 관리자 계약 진입점. 입력 검증·페이지 보정 포함
    service/ContractService         # @Transactional DB 저장
    service/MemberVerificationService  # 회원 재검증 (MemberLookupPort 경유)
    service/ContractPricingPolicyFacade   # 관리자 판매 조건 진입점. 입력을 PricingRule로 검증, 오늘(KST) 결정
    service/ContractPricingPolicyService  # 판매 조건 판 저장·조회(findRuleEffectiveOn)
    port/MemberLookupPort           # iam 회원 조회 포트. 구현은 app 어댑터
    pricing/                        # 금액 계산(DB·Spring 없음): PaymentPlan, PricingRule, ContractPriceCalculator
    entity/                         # ContractEntity, ContractDetailEntity, ContractPricing*Entity (Exposed DAO)
    dto/
  reservation/           # 예약 도메인
    controller/ReservationController
    service/ReservationFacade
    service/StopResolutionService   # 정류소 검증·결합 (StopLookupPort 경유)
    port/StopLookupPort             # stop 정류소 조회 포트. 구현은 app 어댑터
    entity/                         # ReservationEntity (Exposed DAO)
    dto/
```

## 설계 패턴

- **Facade 패턴** — 타 모듈 포트 호출(트랜잭션 외부)과 DB 저장(트랜잭션 내부)을 명시적으로 분리. 관리자 진입점(`ReservationFacade`의 admin 메서드, `InternalContractFacade`)이 입력 검증을 맡는다
- **IAM 재검증** — 계약 생성 시 `memberId`가 있으면 `MemberLookupPort`로 iam DB에서 회원을 다시 확인한다
- **모듈 경계** — stop·iam 데이터는 Repository 직접 참조 금지 → 포트(`StopLookupPort`, `MemberLookupPort`) 경유. 이 모듈은 다른 도메인 모듈에 Gradle 의존하지 않는다

## 선점(hold) 정책

- **선착순 즉시 선점** — 예약은 생성 즉시 정류소 광고면(`stop_id` + `slot_no`)을 선점한다. 광고면당 진행 중(`PENDING`/`CONSULTING`) 예약은 1건이고, 이미 선점된 광고면 요청은 즉시 거절한다(`R0007`).
- **만료** — 선점은 `reservation.hold.duration`(7일) 뒤 `EXPIRED`로 끝난다. 상담 시작(`CONSULTING`) 시 그 시점부터 다시 계산하고, 관리자가 연장할 수 있다. 정리는 `ReservationHoldExpiryScheduler`와 예약 생성 시점의 만료 확인이 함께 한다.
- **회원당 한도** — 회원이 동시에 선점할 수 있는 수는 `reservation.hold.max-active-per-member`다. 동시 요청이 한도를 넘지 못하게 예약 저장은 회원별로 한 번에 하나만 처리하고(`pg_try_advisory_xact_lock`), 겹치면 기다리지 않고 거절한다(`R0014`). 기다리게 하면 회원 한 명이 DB 자리를 모두 차지할 수 있다.
- **계약 독점** — 같은 광고면에서 점유 계약(`PENDING`/`ACTIVE`)의 기간은 겹칠 수 없다(`C0004`). 희망 시작일에 계약 중인 광고면은 예약 단계에서 거절한다(`R0008`).
- **희망 계약 시작일은 필수** — `desiredContractStartDate`는 컬럼이 V001부터 NOT NULL이고 요청 DTO도 non-null이다. 빠지면 역직렬화 단계에서 400/`00260`이다.
- **요청 본문의 null 원소** — MVC의 Jackson은 Kotlin nullability를 검사하지 않는다(`Set<UUID>`에 `""`·`null`이 null 원소로 들어온다). 원소 위치의 `@NotNull`은 Kotlin이 바이트코드에 남기지 않아 동작하지 않으므로, DTO `init`에서 막는다(`CreateStopReservationRequest`).
- **정합성은 DB가 보장한다** — 부분 유니크 인덱스 `uq_reservation_active_slot`, 제외 제약 `ex_contract_slot_period`, 상태 전이의 `SELECT ... FOR UPDATE`. 이 조건은 `ReservationStatus.holdsSlot`, `ContractStatus.occupiesSlot`과 같아야 하므로 한쪽을 바꾸면 changelog도 함께 바꾼다.
- **Redis 게이트(`StopHoldGate`)는 부하 차단용** — 몰린 요청 중 1건만 DB로 보낸다. 정합성을 맡기지 않으며 Redis 장애 시 통과시킨다. Redis 연산은 트랜잭션 밖(Facade)에서만 한다.
- **현재 상태의 원본은 `reservation.status`** — `reservation_consultation`은 이력이다. 상태 변경은 `ReservationService`의 전이 메서드로만 하고 두 곳을 같은 트랜잭션에서 쓴다.
- **제약 위반 변환** — Exposed DAO는 쓰기를 커밋까지 미루므로, 제약 위반을 409로 돌려주려면 서비스 안에서 `flushTranslating`으로 먼저 내보낸다.
- **광고면 확장** — 지금은 모든 row가 `StopSlot.DEFAULT_NO`(1)이다. 면이 여러 개가 되면 요청 DTO에서 면 번호를 받아 넘긴다.

검증: 위 동작은 PostgreSQL 기능(부분 유니크 인덱스, 제외 제약, 행 잠금)에 기대므로 목이나 H2로는 확인할 수 없다. `StopHoldPostgresIT`(기본 비활성)가 비어 있는 일회용 PostgreSQL에 Liquibase changelog를 적용하고 실제 서비스를 여러 스레드에서 동시에 호출한다. Spring 컨텍스트 없이 서비스를 직접 만들므로 `@Transactional` 대신 호출마다 Exposed `transaction {}`으로 감싼다.

```bash
docker run -d --rm --name reservation-it-pg -e POSTGRES_PASSWORD=it -p 25433:5432 postgres:18.3
RESERVATION_IT_JDBC_URL=jdbc:postgresql://localhost:25433/postgres \
  ./gradlew :modules:reservation:test --tests "*StopHoldPostgresIT"
docker stop reservation-it-pg
```

접속 계정은 `RESERVATION_IT_DB_USER` / `RESERVATION_IT_DB_PASSWORD`로 바꾼다(기본 postgres / it). 스키마를 만들고 데이터를 쓰므로 개발·운영 DB를 가리키지 않는다.

## 판매 조건과 금액 계산

근거는 로컬 정책 문서 3.2절·5장이다. 금액·비율·보너스 개월은 이 저장소의 코드·테스트·문서·`.http`에 옮기지 않는다(테스트는 3%·11%·할증 12,345원·정가 111,111원 같은 정책과 무관한 더미 값).

- **판매 조건은 데이터다** — 할인 구간·보너스 개월·단기 할증·혜택 개월 범위·연간 무료 시안 변경·해지 통보 일수·해지월 이후 청구 개월을 `contract_pricing_policy`(+ `_plan_rule`, `_discount_tier`)에 적용 시작일 이력으로 둔다. **시드를 넣지 않는다.** 관리자 API는 iam `/api/v1/admin/contract/pricing-policies`(ADMIN_MASTER + MANAGE).
- **판 고르기** — 기준일에 적용 시작일이 기준일 이하인 가장 늦은 판을 쓴다(`ContractPricingPolicyService.findRuleEffectiveOn`). 없으면 409 `C0024`. 기준일은 체결일(KST)이다(정책 Q19).
- **적용된 판은 바꾸지 않는다** — 적용 시작일은 내일(KST) 이후만 받고(`C0022`), 오늘 이전 판은 지우지 못한다(`C0025`). 삭제는 판을 `FOR UPDATE`로 잠근 뒤에 오늘을 정한다. 바꾸려면 다음 판을 등록한다. 같은 적용 시작일은 409 `C0026`(동시 등록은 유니크 제약에서 같은 코드로 바꾼다).
- **`PricingRule`이 값 검증을 맡고 DB CHECK가 같은 범위를 막는다** — 납부 방식마다 한 번, 할인 구간은 최소 유상 정류장 수 1부터 오름차순, 할인율 0~100(소수 2자리), 금액은 원 단위. 단기 할증이 붙는 개월(1~상한)과 혜택 개월은 겹치지 않는다(`C0027`, 정책 리뷰 R4). 한쪽 범위를 바꾸면 V005 CHECK도 changelog로 바꾼다. 저장된 판이 검증을 통과하지 못하면(구간 구조처럼 CHECK가 못 막는 손상) 400이 아니라 500(`00130`)과 판 ID 로그로 끝난다.
- **저장 자릿수** — 금액·할인율은 소수 2자리로 저장하고, 등록 응답도 `PricingRule.normalized()`로 같은 자릿수로 돌려준다.
- **`ContractPriceCalculator.quote`** — 할인 구간은 "유상 정류장 수 이하인 가장 큰 구간", 할인·보너스 개월·무료 시안 변경은 계약 개월 수가 혜택 범위 안일 때만, 단기 할증은 상한 개월 이하일 때 정류장마다 붙는다. 할인은 정류장별 (정가 월액 + 할증)에 적용해 **원 미만을 버린 뒤**(정책 Q18) 청구 개월을 곱한다. 보너스 개월은 노출 개월에만 더한다. 전부 무상이면 400 `C0016`.
- **무상 줄** — 정가 월액만 남기고 할증·할인 후 월 금액·정가 합계·판매 합계는 0이다. 그래서 묶음 정가·판매 합계는 줄 합계와 같고, 무상 줄은 할인액에 들어가지 않는다. 할인 개수에서도 뺀다.
- 검증: 계산 규칙은 `ContractPriceCalculatorTest`·`PricingRuleTest`, 저장·적용 시작일·삭제·CHECK·동시 등록은 `ContractPricingPolicyPostgresIT`(위와 같은 `RESERVATION_IT_JDBC_URL`로 실행, 기본 비활성), API 오류 코드는 app의 `AdminContractPricingApiTest`.

## Database

- Schema: `reservation`
- ORM: Exposed DAO 패턴
- Migration: Liquibase (`src/main/resources/db/changelog/`)
- **V004는 개발 DB에서 한 번만 도는 테스트 예약·계약 정리다**(stop V005 정류장 중복 정리 뒤 정책 Q1). 예약 100건·계약 50건을 넘으면 멈춘다. 루트 master 순서(iam → stop → reservation) 때문에 멈춰도 iam V012(계약 오버라이드 삭제)와 stop V005는 이미 커밋돼 있다. 이 위험은 받아들였고(리뷰 R1), 그때는 수동으로 복구한다(지운 정류장 UUID는 `stop.stop_merge_map`).
- `TestDataCleanupPostgresIT`(기본 비활성)가 V004의 상한 멈춤과 비우기를 확인한다. `StopHoldPostgresIT`와 같은 `RESERVATION_IT_JDBC_URL`을 쓰고 테스트마다 DB(`reservation_cleanup_it*`)를 지우고 다시 만든다.
