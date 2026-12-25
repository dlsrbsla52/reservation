# AGENTS.md — settlement

`modules/settlement`는 판매자(직원 급여형·인센티브형, 대행사) 수수료의 월 정산을 맡는 도메인 라이브러리 모듈이다. 실행은 `modules/app`이 한다.
요율 원본(판매자 유형, 유형별 요율표, 할증 자치구, 대행사 요율, 계약별 오버라이드)은 iam이, 판매 목록·입금은 reservation이 갖는다.
iam의 조회 진입점은 `CommissionPolicyQueryService`다: `rateTablesOn`(유형별 요율표와 할증 자치구), `agencyRatesOn`, `sellerTypesOn`, `overrides`(CM-7 전 임시). 돌려주는 값은 `iam.sales.query`의 `*View`다.
지금 이 모듈에는 판매를 판매자·체결 월로 묶는 조립 함수와 요율 결정 순수 함수(`rate`)만 있다. 그 값을 읽는 포트와 app 어댑터는 CM-8, 정산 실행과 결과 저장(테이블)은 CM-9에서 추가할 예정이다.

Base package: `com.media.bus.settlement`

## Database

- **Schema:** `settlement` (`db/changelog/settlement/`, `logicalFilePath`는 `db/changelog/settlement/<파일명>.xml`). 루트 master에서 content 다음에 include한다.
- V001은 스키마만 만든다. 테이블은 월 정산 실행 작업(CM-9)에서 추가할 예정이다.
- 다른 모듈 스키마(`auth`·`reservation`)의 테이블을 조인하지 않는다. 필요한 값은 포트(CM-8에서 추가 예정)로 받는다.

## 구성

| 위치 | 역할 |
|---|---|
| `rate/MonthlySales` | 판매 원본(`SaleRecord`)을 판매자·체결 월(`SalesKey`)로 묶고 할증 자치구(`DistrictCode`)를 판정해 `SaleItem`을 만든다. 요율 함수에 넘길 `SaleItem`은 여기서만 만든다 |
| `rate/CommissionRate` | 수수료율(%) 값 타입. `of`가 범위 검사와 scale 맞추기를 한 번만 한다 |
| `rate/SalariedTierRanker` | 급여형 한 달 판매를 금액 오름차순으로 세워 하위 구간·기본·할증 요율을 정한다 |
| `rate/FlatRateApplier` | 인센티브형(할증 자치구 / 그 밖)과 대행사(고정 요율 하나)의 정류장별 요율 |
| `rate/CommissionRateResolver` | 계약 오버라이드 → 정책 요율 → 보류(`OnHold`) 순서. 기본 요율이 없다 |
| `rate/CommissionAmount` | 공급가 × 요율(%)을 원 단위로. 끝전 방식(`RoundingMode`)은 호출하는 쪽이 넘긴다 |
| `rate/CommissionRules.kt` | 요율표 값 `SalariedRule`·`IncentiveRule`·`AgencyRule`. 칸 이름은 iam `CommissionPolicyQueryService`가 돌려주는 요율표 `*View`와 맞춘다: `baseRate`, `premiumRate`, `lowTierCount`, `lowTierRate`, `premiumCountsTowardTier`, 대행사는 `rate` |
| `rate/AppliedRate` | 판매 한 건에 정한 정책 요율과 근거·순위, 무상 정류장의 0% 요율(`freeRate`) |
| `result/SettlementResult` | 결과 코드 `P` 접두사 |

## 규칙

- **요율·구간 경계를 main 코드 상수로 두지 않는다.** 모두 요율표 데이터(iam, 적용 시작일 버전)에서 받는다. 요율은 0~100 퍼센트 값이고 범위를 벗어나면 `CommissionRate.of`가 `ServiceException(SettlementResult.INVALID_COMMISSION_RATE)`을 던진다.
- **요율은 `CommissionRate`로 주고받는다.** `BigDecimal` 변환은 포트와 테이블 경계에서만 한다. 만들 때 반올림 없이 소수 둘째 자리 이상(iam 요율 칸 `DECIMAL(5,2)`과 같은 자릿수)으로 맞추므로, 입력이 `5`든 `5.00`이든 요율·요율표·결과 객체를 `==`로 비교해도 된다. 테스트에서 `percent` 값만 볼 때는 `compareTo`(`isEqualByComparingTo`)로 비교한다.
- **판매 묶음:** 체결 월은 서울 시각(`SEOUL_ZONE`)으로 정한다. 순위와 하위 구간 개수는 묶음마다 따로 센다. 음수 금액(`P0003`)이나 중복 계약(`P0004`, 판매자·월이 달라도 중복)이 있으면 `MonthlySales`가 계약 ID만 `log.error`로 남기고 전체를 거절한다. 금액은 로그에 남기지 않는다. 순수 계산 함수와 값 타입에는 로거를 넣지 않는다.
- **급여형 순위:** 할인 후 정류장별 **월** 금액 오름차순 → 체결 시각 → 계약 ID 순. 낮은 `lowTierCount`개에 `lowTierRate`, 나머지에 `baseRate`를 준다. 근거는 정책 문서 6.3, 11장 Q5·Q26.
  - 금액은 `compareTo`로 비교한다(`11000`과 `11000.00`은 동점).
  - 체결 시각은 순간으로 비교한다(`OffsetDateTime.timeLineOrder`). 오프셋만 다른 같은 순간(`09:00+09:00`과 `00:00Z`)은 동점이다.
  - 계약 ID는 문자열(소문자 16진수)로 비교한다. JDK `UUID.compareTo`는 부호 있는 비교라 PostgreSQL `uuid` 정렬과 다르다.
  - 할증 자치구는 늘 `premiumRate`다. `premiumCountsTowardTier=false`면 순위·개수에서 빠지고(`rank=null`), `true`면 순위 자리를 차지해 하위 구간 개수를 쓴다.
  - 무상 정류장은 0%이고 순위·개수에서 빠진다.
  - 같은 계약이 두 번 들어오면 순위가 입력 순서에 따라 달라지므로 거절한다(`P0004`).
  - 결과 순서: 순위에 든 판매(순위 순) → 순위 밖 할증 자치구 → 무상 정류장. 묶음 안은 위 정렬 순서이고, 입력 순서와 관계없이 같다.
- **인센티브형·대행사 결과 순서:** 유상 판매 → 무상 정류장. 묶음 안은 급여형과 같은 정렬 순서다.
- **요율 결정 순서:** 오버라이드가 있으면 0%라도 그 값을 쓴다. 정책 요율이 없으면 이유(`HoldReason`)와 함께 보류하고 기본값으로 지급하지 않는다(정책 문서 6.5).
- **끝전:** 원 미만 처리는 인자로 받는다. 지금 임시 기준(정책 문서 11장 Q18)은 버림(`RoundingMode.DOWN`)이다.
- **커밋되는 코드·테스트·문서에 정책 문서의 숫자(단가, 할인율, 요율, 구간 경계, 예시 표 금액)를 옮기지 않는다.** 예시를 그대로 쓰면 단가·할인율·요율이 역산된다. 테스트는 정책과 무관한 더미 금액·요율만 쓴다(2026-12-12 리뷰 R5).

## CM-8에서 지킬 것

- 기존 판매분(`contract.origin = EXISTING_SALE`)은 정산에서 뺀다. 판매 목록 포트나 조회 조건에 계약 출처를 넣는다.
- 무상 정류장은 요율 결정(오버라이드)보다 먼저 뺀다. `CommissionRateResolver`는 무상 여부를 몰라서, 무상 계약에 0%가 아닌 오버라이드가 있으면 그 요율을 돌려준다.
- 할증 자치구 목록이 없거나 정류장 지역을 모를 때의 보류 방식은 CM-8에서 정한다. 그 전에 빈 집합이나 `false`로 채우지 않는다.

## 테스트

| 테스트 | 고정하는 것 |
|---|---|
| `SalariedTierRankerTest` | 더미 판매 표의 순위·요율과 수수료 합계, 판매 수·하위 구간 개수 경계, 동점(체결 시각 → 계약 ID, 오프셋만 다른 같은 순간, 부호 없는 ID 순서), scale만 다른 금액·요율, 할증 자치구 제외·포함, 무상 정류장, 입력 순서 무관, 순위 밖 할증·무상 묶음의 앞뒤와 묶음 안 순서, 중복 계약·음수 금액·요율 범위·음수 구간 개수 거절 |
| `CommissionRateResolverTest` | 오버라이드 우선, 정책 요율 없으면 보류, 0% 오버라이드, 요율 범위, 결과 요율 scale |
| `FlatRateApplierTest` | 인센티브형 할증·기본, 대행사 고정, 무상 0%와 무상 묶음 순서, 결과 요율 scale, 중복 계약·요율 범위 거절 |
| `CommissionAmountTest` | 끝전 방식 인자, 원 단위 scale, 소수 요율 금액 |
| `CommissionRateSpecTest` | 요율 범위와 scale, scale만 다른 요율표의 동등성, 소수 요율을 먼저 반올림하지 않음 |
| `MonthlySalesSpecTest` | 판매자·체결 월별 순위, 서울 시각 월 경계, 시도까지 보는 할증 판정, 값 그대로 옮김, 중복 계약·음수 금액 거절 |
| `MonthlySalesLogTest` | 거절할 때 문제 계약 ID만 오류 로그에 남고 금액은 남지 않음 |
