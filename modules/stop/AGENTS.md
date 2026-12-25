# AGENTS.md — stop

<!-- 이 모듈 지침의 원본. CLAUDE.md는 @AGENTS.md로 가져오고 GEMINI.md는 심볼릭 링크다. -->

`modules/stop`은 버스 정류소 데이터를 관리하는 도메인 라이브러리 모듈이다. 실행은 `modules/app`이 한다. 다른 모듈(iam 관리자 기능, reservation)은 `app`의 어댑터를 거쳐 `StopService`·`StopPriceService`·`StopMapQueryService`·`StopRegisterService`·`RegionService`를 호출한다.
서울 열린데이터광장 공공 API 연동을 통한 일괄 등록과 수동 CRUD를 지원한다.

Base package: `com.media.bus.stop`

## 정류장 키 (정책 문서 2장)

- **`stop_id`는 9자리 표준 정류소 ID만 담는다.** DB 제약 `ck_stop_stop_id_format`(`^[0-9]{9}$`)이 막는다. 모듈 간 참조는 지금처럼 `stop.stop.id`(UUID)로 한다.
- **`ars_no`는 정류장 번호(ARS, 5자리)다.** 표시·검색용이고 서울·경기 정류장이 같은 번호를 쓸 수 있어 유니크가 아니다. 수기 등록은 비울 수 있다. 예전 이름은 `node_id`였다(V006). `ars_no`와 변경 이력의 `old_ars_no`·`new_ars_no`는 5자리이거나 비어 있다(V006이 5자리가 아닌 값을 비웠다). `stop.ars_no`는 DB 제약 `ck_stop_ars_no_format`(V007, `ars_no IS NULL OR ars_no ~ '^[0-9]{5}$'`)이 막는다. 변경 이력 칸에는 CHECK가 없다.
- **`source`는 정류장 출처**(`StopSource`: `SEOUL_API`·`ROUTE_FILE`·`MANUAL`)이고 등록 주체 `registered_by_source`(`ChangeSource`)와 별개다. Exposed 프로퍼티 이름은 `Table.source`와 겹쳐 `stopSource`다.
- 형식 판별은 `support/StopIdentity`(9자리 → 표준 ID, 5자리 → ARS)를 쓴다. 수기 등록·조회에서 형식이 다르면 400 `S0018`(stopId)·`S0019`(arsNo)다.
- **수기 등록의 `arsNo` 정리는 `StopService.createOneStop` 한 곳에서 한다**(`StopIdentity.normalizeArsNo`): 비었거나 공백뿐이면 null, 앞뒤 공백은 뺀다. iam 등 호출자는 받은 값을 그대로 넘긴다. 요청 DTO(stop `SimpleStopCreateRequest`, iam `CreateSimpleStopRequest`)의 `stopId`·`arsNo`에는 길이·빈 값 제약을 두지 않는다. 형식 규칙의 원본은 `StopIdentity`이고, DTO에 제약을 두면 길이에 따라 오류 코드가 `00260`으로 갈린다. 두 경로의 결과가 같은지는 app `StopManualEntryPathTest`가 확인한다.
- **새 stop changelog는 정규식 리터럴 대신 stop master의 속성 `${stop.stopIdPattern}`·`${stop.arsNoPattern}`을 쓴다.** 값은 `StopIdentity` 패턴 앞뒤에 `^`·`$`를 붙인 것이다. `StopChangelogPatternTest`가 값의 일치와, changelog가 정의되지 않은 속성을 쓰지 않는지 확인한다(Liquibase는 모르는 `${...}`를 그대로 남긴다). 이미 적용된 V005·V006은 체크섬 때문에 리터럴을 그대로 둔다.
- **공공 API 행의 형식 검사는 `support/PublicApiStopClassifier` 한 곳에서 한 번만 한다.** `STOPS_NO`가 9자리가 아니거나, 좌표가 불량이거나, 모르는 유형이거나, 이름이 50자를 넘거나, 한 페이지에서 앞의 정상 행과 `STOPS_NO`가 같은 행은 그 행만 거부하고 `failedCount`로 센다. 이미 저장된 같은 정류소는 지우거나 바꾸지 않는다. `NODE_ID`가 5자리가 아니면 거부하지 않고 `ars_no`를 비운다. 엔티티와 변경 이력은 검사를 통과한 `PublicApiStop`만 받는다.
- `stop_update_history.stop_id`는 `stop.stop.id`를 가리키는 UUID다(V006 전에는 VARCHAR에 ARS가 들어 있었다).

## 지역 기준 데이터 (`region/` 패키지)

`stop.region`은 법정동코드 기준 시도(2자리)·시군구(5자리) 테이블이다. 칸·제약·시드 출처·조회 메서드·검증은 `docs/agents/stop-region.md`.

- 시드 CSV는 `docs/feature/stop/build_region_seed.py`로 만든다. 원본 자료는 저장소에 넣지 않는다. **행정구역이 바뀌면 V008을 고치지 않고 새 changeSet으로 행을 더하거나 `active`를 false로 바꾼다.**
- **이름 표기 차이(서울시·서울특별시, 강원도·강원특별자치도 등)를 맞추는 규칙은 `region/support/RegionNames` 한 곳에 둔다.** 시도 이름만 오면(등급표의 "경기도") 시도 코드를, 시군구 이름이 오면 그 시도의 시군구 코드를 준다.
- 다른 모듈은 포트로 읽는다: iam `RegionLookupPort.getRegions`·`getRegionsByCodes` → app `IamRegionLookupAdapter`.

## 관리 대상 정류장, 등급표, 등급별 단가 (`grade/` 패키지)

- **적용 중인 등급표에 있는 정류장만 예약과 부킹을 받는다**(없으면 `R0015`). 등급표를 적용하기 전에는 모든 정류장이 부킹 불가다.
- 등급표는 올린 뒤 적용해야 바뀐다. 적용 중인 등급표는 하나이고, 두 관리자가 동시에 적용하면 늦은 쪽은 `S0025`다.
- 등급별 월 단가는 적용 시작일을 가진 줄로 쌓는다. 오늘 이후 시작 줄만 지울 수 있다. 정류장별 단가(`stop_price`)가 있으면 그것이 먼저다.
- **부킹 확정에 쓰는 단가 규칙은 `StopConfirmQueryService` 한 곳에만 둔다.** 정류장별 단가는 등급이 없는 정류장에도 쓴다. 정류장별 단가가 없으면 지금 등급의 기준일 단가를 쓰고, 그것도 없으면 단가와 출처가 비어 있다. app `IamBookingStopLookupAdapter`는 칸만 옮긴다. 부킹 목록과 상세에 붙일 정류장 값은 같은 서비스의 `findBookingStops`가 단가 없이 한 번에 읽는다.
- 등급 관련 Table에는 DAO Entity가 없는 것이 있다. 등급표 전체를 묶음으로 쓰고 읽는 자료라 DSL로만 다룬다.
- 올린 정류장 이름은 줄바꿈을 없애고 앞뒤 공백(전각 포함)을 뺀다. 이미 저장된 이름은 바꾸지 않는다.
- 정류장별 단가와 등급별 단가의 금액 규칙은 `support/WholeWon`이다(0보다 큰 정수 원, 13자리까지, `.00`은 받는다). 실제 등급 목록·정류장 이름·단가를 코드·테스트·문서에 넣지 않는다.

## 좌표 (`support/Coordinate.kt`)

`stop.stop`의 `x_crd` / `y_crd`는 **`NUMERIC(10, 7)`** (약 1.1cm 해상도)이며,
`(y_crd, x_crd)` 복합 인덱스 `idx_stop_coord`로 bbox 범위 조회를 지원한다.

- 문자열 ↔ `BigDecimal` 변환은 **반드시 `Coordinate`를 경유**한다 (범위 검증 + scale 7 정규화)
- 앞뒤 공백을 뺀 길이가 100자를 넘으면 파싱 전에 거절한다. 수십만 자는 `BigDecimal` 파싱만으로 오래 걸린다
- 소수 자릿수(`scale`)가 50을 넘는 입력은 범위 비교·반올림 전에 거절한다. `1E-50000000` 같은 값은 범위를 통과한 뒤 `setScale`이 CPU를 10초 이상 쓴다
- 좌표 비교는 `Coordinate.isSame`을 쓴다. `BigDecimal.equals`는 scale까지 비교하므로
  (`37.0 != 37.0000000`) 그냥 쓰면 공공 API 재동기화마다 변경 없는 정류소를 변경으로 오탐지한다
- `parseXxx`는 실패 시 400 예외(수기 등록 경로), `parseOrNullXxx`는 null 반환(일괄 적재 경로)

## 지도 (`map/` 패키지)

지도 연동 전용 **읽기 전용 슬라이스**. 별도 모듈이 아니라 패키지로 격리했다
(배경 → `docs/feature/stop/Map-coordinate.md` 3.4장).

`StopService` / `StopRepository`와 섞지 말 것 — 커맨드 경로는 정합성이, 지도 경로는
응답 속도와 페이로드 크기가 우선이라 요구가 정반대다. 지도 응답에 단가는 붙이지 않는다.

## 응답 직렬화 주의

`xCrd` 같은 프로퍼티는 게터가 `getXCrd()`라서 Jackson 기본 네이밍이 **`xcrd`로 직렬화**한다.
`BusStopResponse`는 `@get:JsonProperty("xCrd")`로 이름을 고정했고
`BusStopResponseSerializationTest`가 회귀를 막는다. 새 DTO에 대문자 시작 약어를 쓸 때 같은 함정에 주의할 것.

## 일괄 등록

- **`StopRegisterService.registerAllFromPublicApi()`는 Redis 락(`stop:bulk-register:lock`, TTL 30분)으로 동시에 하나만 실행**한다. 실행 중이면 409. Redis 라이브러리는 auth-contract가 노출하고, 접속 설정은 `modules/app`의 `application.yml` `spring.data.redis`에 있다
- 적재가 끝난 뒤 락 해제가 실패하면 경고만 남긴다. 이때는 최대 30분 동안 다시 실행하면 409다
- 전체 수가 0이거나, 페이지가 비었거나, 마지막이 아닌 페이지가 모자라면 그 페이지를 저장하지 않고 409 `S0031`로 끝난다. 앞 페이지는 이미 커밋돼 있으므로 다시 실행한다. 관리자 화면이 다시 실행하라는 안내를 볼 수 있게 `BusinessException`으로 던진다(5xx는 어댑터가 `00100`으로 바꾼다). 마지막 페이지가 일부 모자란 것은 경고만 남긴다
- 마지막 페이지가 비었으면 전체 수를 다시 읽는다. 적재하는 동안 줄어 그 페이지가 필요 없어졌으면 성공으로 끝낸다
- 한 페이지가 유니크 위반으로 실패하면(적재 중에 같은 정류소를 수기로 등록한 경우 등) 그 페이지만 새 트랜잭션으로 한 번 더 실행한다. 또 실패하면 멈춘다
- 모든 행이 거부되면 500 `S0020`이다. 관리자 API에서는 500 `00100`이다
- 거부 비율로 도중에 멈추고 적재 기록을 남기는 규칙은 아직 없다(정책 2.5.3, ST-4)
- 공공 API 제한 시간은 `SeoulApiProperties`에 있다(연결 5초, 본문을 끝까지 받는 데 30초). `SeoulBusApiClientTest`는 `SEOUL_API_LIVE_TEST=true`와 `SEOUL_API_KEY` 환경변수를 함께 줄 때만 실제 API를 부른다

## 참조 문서

| 문서 | 읽을 때 | 경로 |
|---|---|---|
| 지역 기준 데이터 | `region/` 패키지나 V008 시드를 고칠 때 | `docs/agents/stop-region.md` |
| 한 번만 도는 정리 마이그레이션 | V005·V006·`stop_merge_map`을 다루거나 `StopKeyNormalizationPostgresIT`를 돌릴 때 | `docs/agents/one-time-cleanup-migrations.md` |
