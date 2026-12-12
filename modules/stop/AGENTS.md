# AGENTS.md — stop

<!-- 이 모듈 지침의 원본. CLAUDE.md는 @AGENTS.md로 가져오고 GEMINI.md는 심볼릭 링크다. -->

`modules/stop`은 버스 정류소 데이터를 관리하는 도메인 라이브러리 모듈이다. 실행은 `modules/app`이 한다. 다른 모듈(iam 관리자 기능, reservation)은 `app`의 어댑터를 거쳐 `StopService`·`StopPriceService`·`StopMapQueryService`·`StopRegisterService`·`RegionService`를 호출한다.
서울 열린데이터광장 공공 API 연동을 통한 일괄 등록과 수동 CRUD를 지원한다.

Base package: `com.media.bus.stop`

## Build

```bash
./gradlew :modules:stop:test
./gradlew :modules:app:bootRun --args='--spring.profiles.active=local'   # 실행은 app 모듈
./gradlew :modules:stop:test --tests "com.media.bus.stop.ClassName.methodName"
```

## Dependencies

- `modules/common` — 공통 인프라 (예외 처리, 응답 래핑, 입력 검증 `InputValidator`, Bulkhead)
- `modules/auth-contract` — `MemberPrincipal`, `MemberType`, `@Authorize`

## Database

- **Schema:** `stop`
- **ORM:** Exposed DAO 패턴
- **Migration:** Liquibase (`src/main/resources/db/changelog/`)

## 정류장 키 (정책 문서 2장)

- **`stop_id`는 9자리 표준 정류소 ID만 담는다.** DB 제약 `ck_stop_stop_id_format`(`^[0-9]{9}$`)이 막는다. 모듈 간 참조는 지금처럼 `stop.stop.id`(UUID)로 한다.
- **`ars_no`는 정류장 번호(ARS, 5자리)다.** 표시·검색용이고 서울·경기 정류장이 같은 번호를 쓸 수 있어 유니크가 아니다. 수기 등록은 비울 수 있다. 예전 이름은 `node_id`였다(V006). `ars_no`와 변경 이력의 `old_ars_no`·`new_ars_no`는 5자리이거나 비어 있다(V006이 5자리가 아닌 값을 비웠다). `stop.ars_no`는 DB 제약 `ck_stop_ars_no_format`(V007, `ars_no IS NULL OR ars_no ~ '^[0-9]{5}$'`)이 막는다. 변경 이력 칸에는 CHECK가 없다.
- **`source`는 정류장 출처**(`StopSource`: `SEOUL_API`·`ROUTE_FILE`·`MANUAL`)이고 등록 주체 `registered_by_source`(`ChangeSource`)와 별개다. Exposed 프로퍼티 이름은 `Table.source`와 겹쳐 `stopSource`다.
- 형식 판별은 `support/StopIdentity`(9자리 → 표준 ID, 5자리 → ARS)를 쓴다. 수기 등록·조회에서 형식이 다르면 400 `S0018`(stopId)·`S0019`(arsNo)다.
- **수기 등록의 `arsNo` 정리는 `StopService.createOneStop` 한 곳에서 한다**(`StopIdentity.normalizeArsNo`): 비었거나 공백뿐이면 null, 앞뒤 공백은 뺀다. iam 등 호출자는 받은 값을 그대로 넘긴다. 요청 DTO(stop `SimpleStopCreateRequest`, iam `CreateSimpleStopRequest`)의 `stopId`·`arsNo`에는 길이·빈 값 제약을 두지 않는다. 형식 규칙의 원본은 `StopIdentity`이고, DTO에 제약을 두면 길이에 따라 오류 코드가 `00260`으로 갈린다. 두 경로의 결과가 같은지는 app `StopManualEntryPathTest`가 확인한다.
- **새 stop changelog는 정규식 리터럴 대신 stop master의 속성 `${stop.stopIdPattern}`·`${stop.arsNoPattern}`을 쓴다.** 값은 `StopIdentity` 패턴 앞뒤에 `^`·`$`를 붙인 것이다. `StopChangelogPatternTest`가 값의 일치와, changelog가 정의되지 않은 속성을 쓰지 않는지 확인한다(Liquibase는 모르는 `${...}`를 그대로 남긴다). 이미 적용된 V005·V006은 체크섬 때문에 리터럴을 그대로 둔다.
- 공공 API 적재(`StopBulkPersistService`)는 `STOPS_NO`가 9자리가 아닌 행을 건너뛰고 거부 건수로 센다. `NODE_ID`가 5자리가 아니면 `ars_no`를 비우고 경고를 남긴다. 모든 행이 거부되면 아무것도 저장하지 않고 500 `S0020`으로 끝난다(관리자 API에서는 500 `00100`). 거부 비율로 도중에 멈추고 적재 기록을 남기는 규칙은 아직 없다(정책 2.5.3, ST-4).
- `stop_merge_map`은 V005가 같은 정류장 두 줄(3월 ARS 방향·7월 9자리 방향)을 합친 기록(지운 UUID → 남긴 UUID)이다. reservation 등 다른 스키마의 옛 UUID 참조는 옮기지 않았다(정책 Q1 임시 기준: 테스트 예약·계약을 비움).
- **V005와 테스트 데이터 정리(iam V012, reservation V004)는 개발 DB에서 한 번만 도는 정리다.** 루트 master 순서(iam → stop → reservation) 때문에 reservation V004가 행 수 상한에 걸려 멈춰도 iam V012(계약 오버라이드 삭제)와 V005는 이미 커밋돼 있다. 이 위험은 받아들였고(리뷰 R1), 그때는 `stop_merge_map`을 보고 수동으로 복구한다.
- `stop_update_history.stop_id`는 `stop.stop.id`를 가리키는 UUID다(V006 전에는 VARCHAR에 ARS가 들어 있었다).

검증: V005·V006은 PostgreSQL 정규식·`DO` 블록을 쓰므로 `StopKeyNormalizationPostgresIT`(기본 비활성)가 일회용 PostgreSQL에 V001~V004만 적용하고 짝·고아·한쪽 단가·변경 이력·두 칸이 같은 수기 줄·예전 JPA FK 픽스처를 넣은 뒤 나머지 changelog를 적용해 확인한다. 사전 검사 (1)~(4)와 사후 검사에서 멈추는 경우, V006 롤백도 확인한다. V005 사전 검사는 처음 걸린 검사 번호와 건수를 실패 메시지에 담는다. V007은 5자리가 아닌 `ars_no` INSERT가 CHECK로 실패하는지, 위반 행이 있으면 사전 검사가 건수를 담아 멈추고 아무것도 바꾸지 않는지, 롤백을 확인한다. 롤백은 지정한 changeSet부터 마지막 것까지 되돌리므로(`rollbackThrough`) changelog를 더해도 개수를 고치지 않는다. 새 changeSet에는 롤백 블록을 둔다. 테스트마다 DB(`stop_key_it*`)를 지우고 다시 만든다.

```bash
docker run -d --rm --name stop-it-pg -e POSTGRES_PASSWORD=it -p 25501:5432 postgres:18.3
STOP_IT_JDBC_URL=jdbc:postgresql://localhost:25501/postgres \
  ./gradlew :modules:stop:test --tests "*StopKeyNormalizationPostgresIT"
docker stop stop-it-pg
```

접속 계정은 `STOP_IT_DB_USER` / `STOP_IT_DB_PASSWORD`로 바꾼다(기본 postgres / it). DB를 지우고 만들므로 개발·운영 DB를 가리키지 않는다.

## 지역 기준 데이터 (`region/` 패키지, V008)

- `stop.region`은 시도·시군구 기준 테이블이다. 코드는 행정안전부 **법정동코드의 앞 2자리(시도)·앞 5자리(시군구: 시·군·자치구)**다(서울 `11`, 서울 종로구 `11110`). 일반구(수원시 장안구 등)는 넣지 않는다. 칸은 `code`·`name`(시군구는 시도 이름을 뺀 이름)·`level`(`SIDO`·`SIGUNGU`)·`parent_code`(시군구 → 시도)·`active`.
- 제약: `ck_region_code_level`(시도는 2자리·상위 없음, 시군구는 5자리·상위 = 코드 앞 2자리), `fk_region_parent`, `uq_region_parent_name`. 정규식은 stop master 속성 `${stop.sidoCodePattern}`·`${stop.sigunguCodePattern}`이고 원본은 `RegionCodes`다(`StopChangelogPatternTest`).
- 시드: `db/changelog/stop/data/V008_region.csv`(V008-2 `loadData`). 출처는 행정표준코드관리시스템(code.go.kr) **법정동코드 전체자료, 2026-11-25 생성 파일(2026-12-12 내려받음)**이고, 폐지여부가 `존재`인 행만 넣었다. 시도 16, 시군구 230(제주시·서귀포시 포함, 일반구 39 제외). 세종특별자치시는 자료에 시도 행이 없어 시군구 행 `36110`의 이름으로 시도 `36`을 둔다. 이 자료 기준으로 광주광역시(29)·전라남도(46)는 폐지됐고 전남광주통합특별시(12)가 있다.
- 시드 CSV는 `docs/feature/stop/build_region_seed.py`로 만든다. 원본 자료는 저장소에 넣지 않는다. **행정구역이 바뀌면 V008을 고치지 않고 새 changeSet으로 행을 더하거나 `active`를 false로 바꾼다.**
- 조회는 `RegionService`다: `findAll(level, parentCode)`(사용 중만, 코드순), `find(code)`(404 `S0021`), `findByCodes(codes)`(사용 안 함 포함, 할증 자치구 검증용), `resolve(sidoName, sigunguName)`(이름 → 코드, 등급표 가져오기용). 형식이 다른 코드·`parentCode`는 400 `S0022`.
- **이름 표기 차이(서울시·서울특별시, 강원도·강원특별자치도 등)를 맞추는 규칙은 `region/support/RegionNames` 한 곳에 둔다.** 시도 이름만 오면(등급표의 "경기도") 시도 코드를, 시군구 이름이 오면 그 시도의 시군구 코드를 준다.
- 다른 모듈은 포트로 읽는다: iam `StopAdminPort.getRegions`·`getRegionsByCodes` → app `IamStopAdminAdapter`.
- 검증: `RegionSeedTest`(시드 건수·형식·서울 25개 이름), `RegionServiceTest`(H2), `GradeTableRegionMatchTest`(등급표 원본이 있을 때만, `GRADE_TABLE_RAW_TSV`), `RegionSeedPostgresIT`(V008 적용·CHECK·FK, 테스트 DB `stop_region_it`를 지우고 다시 만든다).

```bash
GRADE_TABLE_RAW_TSV="$HOME/Documents/GitHub/미디어버스/송출리포트_키트/기준자료/등급표_RAW.tsv" \
  ./gradlew :modules:stop:test --tests "*GradeTableRegionMatchTest"
STOP_IT_JDBC_URL=jdbc:postgresql://localhost:25501/postgres ./gradlew :modules:stop:test --tests "*RegionSeedPostgresIT"
```

## 주요 클래스

### Entity & Enum (Exposed DAO)

- **`StopEntity`** / **`StopTable`** — 정류소 엔티티. 정적 팩토리 메서드로 생성
  - `StopEntity.createFromRequest(request, registeredById)` — 수동 등록 팩토리. `registeredBySource = USER`, `stopSource = MANUAL`
  - `StopEntity.createFromPublicApi(row)` — 공공 API 팩토리. `registeredBySource = SYSTEM`, `stopSource = SEOUL_API`.
    좌표 검증은 호출 전에 `StopBulkPersistService`가 수행한다(불량 행은 예외 대신 건너뜀)
  - `stop.applyUpdate(row, changeSource)` — 필드 변경 감지 후 `StopUpdateHistoryEntity` 반환. 변경 없으면 null
- **`StopUpdateHistoryEntity`** / **`StopUpdateHistoryTable`** — 정류소 변경 이력
- **`StopType`** — 정류소 유형 enum. `BaseEnum` 구현. companion object에 `byDisplayName` 캐시로 O(1) 역방향 조회
- **`ChangeSource`** — 변경 주체. `USER` | `SYSTEM`
- **`StopSource`** — 정류장 출처. `SEOUL_API` | `ROUTE_FILE` | `MANUAL`

| StopType Enum | displayName |
|------|-------------|
| `VILLAGE_BUS` | 마을버스 |
| `ROADSIDE_ALL_DAY` | 가로변전일 |
| `ROADSIDE_TIMED` | 가로변시간 |
| `CENTER_LANE` | 중앙차로 |
| `GENERAL_LANE` | 일반차로 |
| `HANGANG_DOCK` | 한강선착장 |

### Client

- **`SeoulBusApiClient`** — 서울 열린데이터광장 `busStopLocationXyInfo` API 클라이언트. 접속 설정은 `SeoulApiProperties`(`seoul.api.key`·`seoul.api.base-url`)로 받는다
  - Base URL: `http://openapi.seoul.go.kr:8088`
  - Page size: 1000
  - API key: `${seoul.api.key}` (환경변수 `SEOUL_API_KEY`)
  - `fetchTotalCount()` → 전체 건수 조회
  - `fetchStops(start, end)` → 범위 조회 (1-based)
- **`StopRegisterService.registerAllFromPublicApi()`는 Redis 락(`stop:bulk-register:lock`, TTL 30분)으로 동시에 하나만 실행**한다. 실행 중이면 409. Redis 라이브러리는 auth-contract가 노출하고, 접속 설정은 `modules/app`의 `application.yml` `spring.data.redis`에 있다

### 검색

- **`StopSearchCriteria`** — sealed interface로 검색 조건을 타입 안전하게 표현. `when` 완전성 검사 활용
  - `ByPk`(UUID 여러 개), `ByStopId`(9자리 표준 ID, 단건), `ByArsNo`(5자리 정류장 번호, 여러 건), `ByStopName`(이름 전방 일치, 최대 100건). `of()`는 pk → stopId → arsNo → stopName 순으로 고른다
  - 목록 `keyword`는 이름·표준 ID·정류장 번호 부분 일치

### 좌표 (`support/Coordinate.kt`)

`stop.stop`의 `x_crd` / `y_crd`는 **`NUMERIC(10, 7)`** (약 1.1cm 해상도)이며,
`(y_crd, x_crd)` 복합 인덱스 `idx_stop_coord`로 bbox 범위 조회를 지원한다.

- 문자열 ↔ `BigDecimal` 변환은 **반드시 `Coordinate`를 경유**한다 (범위 검증 + scale 7 정규화)
- 좌표 비교는 `Coordinate.isSame`을 쓴다. `BigDecimal.equals`는 scale까지 비교하므로
  (`37.0 != 37.0000000`) 그냥 쓰면 공공 API 재동기화마다 변경 없는 정류소를 변경으로 오탐지한다
- `parseXxx`는 실패 시 400 예외(수기 등록 경로), `parseOrNullXxx`는 null 반환(일괄 적재 경로)

### 지도 (`map/` 패키지)

지도 연동 전용 **읽기 전용 슬라이스**. 별도 모듈이 아니라 패키지로 격리했다
(배경 → `docs/feature/stop/Map-coordinate.md` 3.4장).

| 클래스 | 역할 |
|--------|------|
| `StopMapController` | `GET /api/v1/stop/map/bounds` |
| `StopBoundsCriteria` | 파라미터 검증 값 객체. `limit` 기본 1,000 / 최대 2,000 |
| `StopMapRepository` | 4개 컬럼만 projection. 잘림 판정용으로 `limit + 1`건 조회 |
| `StopMapQueryService` | 잘림 판정 → `truncated` 플래그 변환 |
| `StopMarkerResponse` | 마커 경량 DTO. 필드명은 `lat`(위도) / `lng`(경도) |

`StopService` / `StopRepository`와 섞지 말 것 — 커맨드 경로는 정합성이, 지도 경로는
응답 속도와 페이로드 크기가 우선이라 요구가 정반대다. 지도 응답에 단가는 붙이지 않는다.

### 응답 직렬화 주의

`xCrd` 같은 프로퍼티는 게터가 `getXCrd()`라서 Jackson 기본 네이밍이 **`xcrd`로 직렬화**한다.
`BusStopResponse`는 `@get:JsonProperty("xCrd")`로 이름을 고정했고
`BusStopResponseSerializationTest`가 회귀를 막는다. 새 DTO에 대문자 시작 약어를 쓸 때 같은 함정에 주의할 것.

## Configuration

```yaml
# 주요 설정 (modules/app/src/main/resources/application.yml — 설정 파일은 app 에만 둔다)
spring.threads.virtual.enabled: true

# 서울 공공 API
seoul.api.key: ${SEOUL_API_KEY}
seoul.api.base-url: http://openapi.seoul.go.kr:8088

# Bulkhead
hig.bulkhead.database-name: orderDatabase
resilience4j.bulkhead.instances.orderDatabase:
  maxConcurrentCalls: 19
  maxWaitDuration: 200ms
```
