# stop 지역 기준 데이터

> 읽을 때: `modules/stop`의 `region/` 패키지, V008 changelog, 시드 CSV를 고칠 때. 규칙 요약은 `modules/stop/AGENTS.md`.

- `stop.region`은 시도·시군구 기준 테이블이다. 코드는 행정안전부 **법정동코드의 앞 2자리(시도)·앞 5자리(시군구: 시·군·자치구)**다(서울 `11`, 서울 종로구 `11110`). 일반구(수원시 장안구 등)는 넣지 않는다. 칸은 `code`·`name`(시군구는 시도 이름을 뺀 이름)·`level`(`SIDO`·`SIGUNGU`)·`parent_code`(시군구 → 시도)·`active`.
- 제약: `ck_region_code_level`(시도는 2자리·상위 없음, 시군구는 5자리·상위 = 코드 앞 2자리), `fk_region_parent`, `uq_region_parent_name`. 정규식은 stop master 속성 `${stop.sidoCodePattern}`·`${stop.sigunguCodePattern}`이고 원본은 `RegionCodes`다(`StopChangelogPatternTest`).
- 시드: `db/changelog/stop/data/V008_region.csv`(V008-2 `loadData`). 출처는 행정표준코드관리시스템(code.go.kr) **법정동코드 전체자료, 2026-11-25 생성 파일(2026-12-12 내려받음)**이고, 폐지여부가 `존재`인 행만 넣었다. 시도 16, 시군구 230(제주시·서귀포시 포함, 일반구 39 제외). 세종특별자치시는 자료에 시도 행이 없어 시군구 행 `36110`의 이름으로 시도 `36`을 둔다. 이 자료 기준으로 광주광역시(29)·전라남도(46)는 폐지됐고 전남광주통합특별시(12)가 있다.
- 조회는 `RegionService`다: `findAll(level, parentCode)`(사용 중만, 코드순), `find(code)`(404 `S0021`), `findByCodes(codes)`(사용 안 함 포함, 할증 자치구 검증용), `resolve(sidoName, sigunguName)`(이름 → 코드, 등급표 가져오기용). 형식이 다른 코드·`parentCode`는 400 `S0022`.

## 검증

- 검증: `RegionSeedTest`(시드 건수·형식·서울 25개 이름), `RegionServiceTest`(H2), `GradeTableRegionMatchTest`(등급표 원본이 있을 때만, `GRADE_TABLE_RAW_TSV`), `RegionSeedPostgresIT`(V008 적용·CHECK·FK, 테스트 DB `stop_region_it`를 지우고 다시 만든다).

```bash
GRADE_TABLE_RAW_TSV="$HOME/Documents/GitHub/미디어버스/송출리포트_키트/기준자료/등급표_RAW.tsv" \
  ./gradlew :modules:stop:test --tests "*GradeTableRegionMatchTest"
STOP_IT_JDBC_URL=jdbc:postgresql://localhost:25501/postgres ./gradlew :modules:stop:test --tests "*RegionSeedPostgresIT"
```
