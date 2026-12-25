# iam 판매자·수수료 요율

> 읽을 때: `modules/iam`의 `sales/` 패키지, 요율 판·판매자 유형 기간, 그 감사 기록을 고칠 때. 규칙 요약은 `modules/iam/AGENTS.md`.

- 파트너(대행사)는 조직 데이터(`auth.sales_agency`)다. 로그인하는 직원 계정은 iam `AGENTS.md`의 "파트너 계정과 부킹"을 본다. 직원의 급여형·인센티브형은 권한과 따로 적용 기간 데이터(`auth.seller_type_period`)다.
- 판매자 유형 기간은 활성 관리자 회원에게만 넣는다. 겹침은 DB 제외 제약이 아니라 **회원 행을 `FOR UPDATE`로 잠근 뒤 서비스가 검사한다**(btree_gist가 reservation 스키마에 있고 iam changelog가 먼저 돈다). 새 기간은 마지막 기간의 시작일보다 뒤에서 시작해야 하고, 끝나지 않은 이전 기간은 새 시작일 전날로 끝난다(그 기간 ID를 새 기간의 `closed_period_id`에 남긴다).
- 잘못 넣은 기간은 **그 회원의 마지막 기간이고 시작일이 하한(아래) 이후일 때만** 취소한다(`DELETE .../seller/{memberId}/type/{periodId}`, 행 삭제). 같은 회원 행 잠금을 쓰고, 그 기간이 자동으로 끝냈던 이전 기간은 종료일을 다시 비운다. 감사는 `SELLER_TYPE_ADD`·`SELLER_TYPE_CANCEL`이다(아래 "감사 로그").
- 요율표(`commission_rate_table`)·할증 자치구(`commission_premium_district_version`)·대행사 요율(`sales_agency_rate`)은 **쌓기만 하는 판**이다. 고치거나 지우지 않는다. 기준일의 판은 시작일이 기준일 이하인 것 중 가장 늦은 것이고, 같은 시작일이면 **등록 순번(`revision`)이 큰 판**이다(정정용). 순번은 등록을 직렬화한 뒤(요율표는 유형별·할증 자치구는 하나의 `pg_advisory_xact_lock`, 대행사 요율은 대행사 행 `FOR UPDATE`) 같은 시작일의 최대값 + 1로 매기고, 유니크 제약이 뒷받침한다. 앱 시계(`created_at`)나 UUID 순서로 판정하지 않는다.
- 판매자 유형 기간·요율표·할증 자치구·대행사 요율의 시작일은 **이번 달 1일(한국 날짜) 이후**만 받는다(400 `A0040`). 그보다 앞서 시작한 판매자 유형 기간은 취소도 하지 않는다(409 `A0046`). 요율은 판매월이 끝난 뒤 정산 때 고정되므로, 막을 것은 정산한 달의 소급이지 이번 달 안의 늦은 입력이 아니다. 하한 계산은 `SalesCalendar.earliestEffectiveFrom()` 한 곳에 있고, 정산 모듈이 생기면 "마지막으로 확정한 달의 다음 달 1일"로 바꾼다.
- 대행사 요율 판은 `SalesAgencyRateService`, 요율표와 할증 자치구 판은 `CommissionRateService`가 맡는다. 등록 순번은 `nextRevisionOf` 한 곳에서 계산한다.
- 판매 구역 이름은 앞뒤 공백을 빼고 저장한다. 이름 변경은 그 구역 행만, 지역 넣기·빼기는 모든 구역 행을 ID 순으로 잠근다. 지역 겹침은 `RegionTree`가 부모 사슬로 판단한다.
- 대행사 이름 중복은 검사 뒤 저장 전에 다른 요청이 먼저 저장해도 409 `A0036`이다(저장 직후 flush해서 유니크 위반 `23505`를 바꾼다).
- H2 테스트는 `pg_advisory_xact_lock`을 아무 일도 하지 않는 함수로 대신한다(`SalesTestDatabase`, `BusAppContextTest`). 직렬화는 `SalesCommissionPostgresIT`로 확인한다.
- **판매자 목록**(`GET /api/v1/admin/sales/sellers`)은 판매자 유형을 넣을 수 있는 회원(활성 관리자, `SellerTypeService`의 기준과 같은 상수)을 관리자 회원 검색과 같은 칸·정렬로 읽고, 그 회원들의 기간을 한 번에 읽어 기준일 유형(`sellerTypesOn`과 같은 판정)·다음 기간·취소할 수 있는 기간(취소와 같은 판정 `cancelRejection`)을 붙인다. 유형 조건(`SALARIED`·`INCENTIVE`·`NONE`)은 페이지 전에 회원 조회 조건으로 건다. 회원 개인정보를 주므로 `MEMBER_SEARCH`로 조건 이름과 건수만 남긴다.
- **요율 묶음 등록**(`POST /api/v1/admin/commission/policy-versions`)은 같은 시작일의 인센티브형·급여형 요율표와 할증 자치구 판 중 하나 이상을 한 트랜잭션에 쌓는다(모두 저장 또는 모두 실패, 셋 다 없으면 400 `A0047`). 검증은 단건 등록과 같은 함수(`requireTierFields`·`normalizeDistricts`)와 같은 요청 칸 제약(`CommissionRateTableFields`)이고, 모두 검사한 뒤 **인센티브형 → 급여형 → 할증 자치구 순서로** 잠가 교착을 막는다. 감사는 만들어진 판마다 단건과 같은 형식(`*_CREATE` + `supersededId`)으로 남긴다.
- **할증 자치구 코드는 stop 지역 기준 데이터(법정동코드 시도 2자리·시군구 5자리)로 검증한다.** 단건·묶음 모두 `normalizeDistricts`에서 `RegionLookupPort.getRegionsByCodes`로 각 시군구가 있고 사용 중이며 상위가 함께 보낸 사용 중인 시도인지 확인하고, 아니면 400 `A0048`이다. 지금 정책(6.2·6.3, 강남·서초·송파)은 자치구 단위라 시도 전체 할증은 받지 않는다(`sigunguCode` 필수).
- 요율 값, 대행사 이름, 할증 자치구는 관리자가 넣는다. 코드·시드·테스트·`.http`에 실제 값을 넣지 않는다(테스트는 더미 요율).
- 기존 기본율 10%(`manager_commission`)와 `contract_commission_override`는 아직 남아 있다. 정리는 CM-7에서 한다.
- PostgreSQL 제약·행 잠금은 `SalesCommissionPostgresIT`로 확인한다(CI에서 돌고 로컬은 환경변수가 있을 때만). 일회용 서버만 가리킨다.

```bash
docker run -d --rm --name iam-it-pg -e POSTGRES_PASSWORD=it -p 25503:5432 postgres:18.3
IAM_IT_JDBC_URL=jdbc:postgresql://localhost:25503/postgres ./gradlew :modules:iam:test --tests "*SalesCommissionPostgresIT"
docker stop iam-it-pg
```

## 감사 형식

관리자 데이터의 감사 형식은 대상 성격에 따라 정한다. target은 그 행(엔티티·판·기간) 자신의 id이고, detail의 id 키는 `id`다. 같은 종류의 값 맵은 Facade의 헬퍼 하나(`agencyValues`·`periodValues`·`rateTableValues` 등)로 만든다.

| 대상 | action | 기록 | detail |
|---|---|---|---|
| 고칠 수 있는 엔티티(대행사) | `*_CREATE`·`*_CHANGE` | `CREATE`는 `adminAction`, `CHANGE`는 `adminChange` | 값 맵, 전후 값(같은 키) |
| 쌓기만 하는 판(요율표·할증 자치구·대행사 요율·판매 조건) | `*_CREATE`, 시작 전 판 삭제는 `*_DELETE` | `adminAction` | 새 판 값 전체 + `supersededId`(그 시작일에 적용되던 이전 판 id, 없으면 null). 판매 조건은 아직 `supersededId`가 없다 |
| 기간(판매자 유형) | `SELLER_TYPE_ADD`·`SELLER_TYPE_CANCEL` | `adminAction` | ADD: 새 기간 값 + `closedPeriodId`·`closedPeriodTo`(자동으로 끝낸 이전 기간과 그 종료일), CANCEL: 취소한 기간 값 + `reopenedPeriodId`·`reopenedPeriodTo`(다시 연 이전 기간과 비운 종료일). 해당이 없으면 null |
| 판매 구역 | `SALES_ZONE_CREATE`·`SALES_ZONE_CHANGE`·`SALES_ZONE_DISTRICT_ADD`·`SALES_ZONE_DISTRICT_END` | `CHANGE`만 `adminChange`, 나머지는 `adminAction`. target은 구역 ID | CHANGE: `name`, END: `districtId`·`regionCode`·`previousEffectiveFrom`·`previousEffectiveTo`·`effectiveTo`(새 마지막 적용일)·`removed` |
| 정류장 단가 | `STOP_PRICE_CREATE`·`STOP_PRICE_CHANGE`·`STOP_PRICE_DELETE` | `adminAction`, target은 정류장 ID | 등록은 새 단가, 삭제는 이전 단가(`unitPrice`), 수정은 `before`·`after`의 `unitPrice` |
| 정류장 등록 | `STOP_CREATE`·`STOP_BULK_REGISTER` | `adminAction`, target ID 없음 | 단건은 `standardStopId`, 일괄은 건수 |
| 등급표 줄 | `STOP_GRADE_ROWS_APPEND` | `adminAction`, target은 등급표 ID | 건수(`receivedCount`·`rowCount`) |
| 온라인 문의 처리 상태 | `INQUIRY_STATUS_CHANGE` | `adminAction`, target은 문의 ID | `before`·`after`의 `status`, `memoChanged`(메모가 실제로 달라졌는지) |
| 공지·FAQ·포트폴리오 | `*_CREATE`·`*_CHANGE`·`*_DELETE`, 순서 변경은 `*_REORDER` | `adminAction`, target은 항목 ID(순서 변경은 없음) | 없음. 순서 변경만 건수(`count`) |

- 정산 비율은 `commission_rate_history`에만 남기고 CM-7에서 정한다. 비율이 같으면(`10`과 `10.00`도 같다) 이력과 수정 시각을 그대로 둔다. 계약별 비율은 담당자와 저장한 관리자까지 같을 때만 그렇다. 행을 잠그고 읽어 이력의 이전 비율이 이어지고, 계약별 비율의 첫 등록이 겹치면 늦은 쪽은 409 `A0070`이다.
- 단가 수정, 문의 상태, 공지·FAQ·포트폴리오 수정은 전후 값이 같아도 기록한다. 그래서 `adminChange`를 쓰지 않는다. 문의 내용·연락처·메모 원문과 글의 제목·본문은 남기지 않는다.
- 정류장 일괄 등록은 페이지마다 따로 커밋한다. 도중에 실패하면 앞 페이지는 저장된 채 남지만 `STOP_BULK_REGISTER`는 남지 않는다(끝까지 성공했을 때만 남긴다).
- 단가와 문의의 이전 값은 바꾸기 직전에 포트로 따로 읽는다. 같은 대상을 동시에 바꾸면 이전 값이 실제 순서와 다를 수 있다.
- 서비스는 감사에 쓸 전후 값을 `sales.dto.Change<T>(before, after)`로 돌려준다(판은 before가 대신한 이전 판). 판매자 유형은 `SellerTypePeriodChange(period, linked)`다.
