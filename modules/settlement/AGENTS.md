# AGENTS.md — settlement

`modules/settlement`는 판매자(직원 급여형·인센티브형, 대행사) 수수료의 월 정산을 맡는 도메인 라이브러리 모듈이다. 실행은 `modules/app`이 한다.
요율 원본(판매자 유형, 유형별 요율표, 대행사 요율, 계약별 오버라이드)은 iam이, 판매 목록·입금은 reservation이 갖는다(iam 요율표는 CM-6에서 추가 예정).
지금 이 모듈에는 요율 결정 순수 함수(`rate`)만 있다. 그 값을 읽는 포트와 app 어댑터는 CM-8, 정산 실행과 결과 저장(테이블)은 CM-9에서 추가할 예정이다.

Base package: `com.media.bus.settlement`

## Build

```bash
./gradlew :modules:settlement:test
./gradlew :modules:settlement:busLint
```

## Database

- **Schema:** `settlement` (`db/changelog/settlement/`, `logicalFilePath`는 `db/changelog/settlement/<파일명>.xml`). 루트 master에서 content 다음에 include한다.
- V001은 스키마만 만든다. 테이블은 월 정산 실행 작업(CM-9)에서 추가할 예정이다.
- 다른 모듈 스키마(`auth`·`reservation`)의 테이블을 조인하지 않는다. 필요한 값은 포트(CM-8에서 추가 예정)로 받는다.

## 구성

| 위치 | 역할 |
|---|---|
| `rate/SalariedTierRanker` | 급여형 한 달 판매를 금액 오름차순으로 세워 하위 구간·기본·할증 요율을 정한다 |
| `rate/FlatRateApplier` | 인센티브형(할증 자치구 / 그 밖)과 대행사(고정 요율 하나)의 정류장별 요율 |
| `rate/CommissionRateResolver` | 계약 오버라이드 → 정책 요율 → 보류(`OnHold`) 순서. 기본 요율이 없다 |
| `rate/CommissionAmount` | 공급가 × 요율(%)을 원 단위로. 끝전 방식(`RoundingMode`)은 호출하는 쪽이 넘긴다 |
| `rate/SalariedRule`·`IncentiveRule`·`AgencyRule` | 요율표 값. 칸 이름은 iam 요율표(CM-6에서 추가 예정)와 맞춘다: `sellerType`, `baseRate`, `premiumRate`, `lowTierCount`, `lowTierRate`, `premiumCountsTowardTier`, 대행사는 `rate` |
| `result/SettlementResult` | 결과 코드 `P` 접두사 |

## 규칙

- **요율·구간 경계를 main 코드 상수로 두지 않는다.** 모두 요율표 데이터(iam, 적용 시작일 버전)에서 받는다. 요율은 0~100 퍼센트 값(`BigDecimal`)이고 범위를 벗어나면 `ServiceException(SettlementResult.INVALID_COMMISSION_RATE)`이다.
- **결과 요율의 scale:** `AppliedRate.rate`와 `RateResolution.Resolved.rate`는 반올림 없이 소수 둘째 자리 이상(iam 요율 칸 `DECIMAL(5,2)`과 같은 자릿수)으로 맞춰 돌려준다. 그래서 입력이 `5`든 `5.00`이든 결과 객체를 `==`로 비교해도 된다. 테스트에서 기대 객체를 직접 만들 때는 `BigDecimal("1.00")`처럼 소수 둘째 자리로 쓰고, 요율 값만 볼 때는 `compareTo`(`isEqualByComparingTo`)로 비교한다.
- **급여형 순위:** 할인 후 정류장별 **월** 금액 오름차순 → 체결 시각 → 계약 ID 순. 낮은 `lowTierCount`개에 `lowTierRate`, 나머지에 `baseRate`를 준다. 근거는 정책 문서 6.3, 11장 Q5·Q26.
  - 금액은 `compareTo`로 비교한다(`11000`과 `11000.00`은 동점).
  - 체결 시각은 순간으로 비교한다(`OffsetDateTime.timeLineOrder`). 오프셋만 다른 같은 순간(`09:00+09:00`과 `00:00Z`)은 동점이다.
  - 계약 ID는 문자열(소문자 16진수)로 비교한다. JDK `UUID.compareTo`는 부호 있는 비교라 PostgreSQL `uuid` 정렬과 다르다.
  - 할증 자치구는 늘 `premiumRate`다. `premiumCountsTowardTier=false`면 순위·개수에서 빠지고(`rank=null`), `true`면 순위 자리를 차지해 하위 구간 개수를 쓴다.
  - 무상 정류장은 0%이고 순위·개수에서 빠진다.
  - 같은 계약이 두 번 들어오면 순위가 입력 순서에 따라 달라지므로 거절한다(`P0004`).
  - 결과 순서: 순위에 든 판매(순위 순) → 순위 밖 할증 자치구 → 무상 정류장. 입력 순서와 관계없이 같다.
- **요율 결정 순서:** 오버라이드가 있으면 0%라도 그 값을 쓴다. 정책 요율이 없으면 이유(`HoldReason`)와 함께 보류하고 기본값으로 지급하지 않는다(정책 문서 6.5).
- **끝전:** 원 미만 처리는 인자로 받는다. 지금 임시 기준(정책 문서 11장 Q18)은 버림(`RoundingMode.DOWN`)이다.
- **커밋되는 코드·테스트·문서에 정책 문서의 숫자(단가, 할인율, 요율, 구간 경계, 예시 표 금액)를 옮기지 않는다.** 예시를 그대로 쓰면 단가·할인율·요율이 역산된다. 테스트는 정책과 무관한 더미 금액·요율만 쓴다(2026-12-12 리뷰 R5).

## 테스트

| 테스트 | 고정하는 것 |
|---|---|
| `SalariedTierRankerTest` | 더미 판매 표의 순위·요율과 수수료 합계, 판매 수·하위 구간 개수 경계, 동점(체결 시각 → 계약 ID, 오프셋만 다른 같은 순간, 부호 없는 ID 순서), scale만 다른 금액·요율, 할증 자치구 제외·포함, 무상 정류장, 입력 순서 무관, 중복 계약·음수 금액·요율 범위·음수 구간 개수 거절 |
| `CommissionRateResolverTest` | 오버라이드 우선, 정책 요율 없으면 보류, 0% 오버라이드, 요율 범위, 결과 요율 scale |
| `FlatRateApplierTest` | 인센티브형 할증·기본, 대행사 고정, 무상 0%, 결과 요율 scale, 중복 계약·요율 범위 거절 |
| `CommissionAmountTest` | 끝전 방식 인자, 원 단위 scale |
