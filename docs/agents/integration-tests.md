# 실제 서버를 쓰는 테스트 (`*IT`)

> 읽을 때: `*PostgresIT`·`*RedisIT`를 돌리거나 새로 만들 때, `.github/workflows/ci.yml`의 테스트 환경을 고칠 때.

행 잠금, 부분 유니크 인덱스, 제외 제약, Liquibase changelog처럼 H2로 확인할 수 없는 동작은 실제 PostgreSQL 18.3·Valkey 8.1.6에서 확인한다. CI는 PR과 main push마다 모두 돌린다. 로컬에서는 환경변수가 없으면 건너뛴다(테스트 KDoc의 "기본 비활성"이 이 뜻이다).

## 로컬에서 모두 돌리기

```bash
docker run -d --rm --name bus-it-pg -e POSTGRES_PASSWORD=it -p 25433:5432 postgres:18.3
docker run -d --rm --name bus-it-valkey -p 26379:6379 valkey/valkey:8.1.6
export COMMON_IT_JDBC_URL=jdbc:postgresql://localhost:25433/postgres
export IAM_IT_JDBC_URL=$COMMON_IT_JDBC_URL STOP_IT_JDBC_URL=$COMMON_IT_JDBC_URL
export CONTENT_IT_JDBC_URL=$COMMON_IT_JDBC_URL RESERVATION_IT_JDBC_URL=$COMMON_IT_JDBC_URL
export RESERVATION_IT_REDIS_PORT=26379
./gradlew check
bash .github/scripts/check-skipped-tests.sh   # CI와 같은 건너뜀 검사
docker stop bus-it-pg bus-it-valkey
```

한 모듈만 볼 때는 그 접두사의 변수만 주고 `./gradlew :modules:<module>:test --tests "*PostgresIT"`를 돌린다.

| 환경변수 | 켜는 테스트 | CI |
|---|---|---|
| `COMMON_IT_JDBC_URL` | `common`의 테스트 DB 도우미 | 켬 |
| `IAM_IT_JDBC_URL`·`STOP_IT_JDBC_URL`·`CONTENT_IT_JDBC_URL` | 그 모듈의 `*PostgresIT` | 켬 |
| `RESERVATION_IT_JDBC_URL` | `reservation`과 `app`의 `*PostgresIT` | 켬 |
| `RESERVATION_IT_REDIS_PORT` | `StopHoldGateRedisIT`, `StopHoldRedisPostgresIT`(PostgreSQL도 필요) | 켬 |
| `CAMPAIGN_STORAGE_IT_ENDPOINT` | `CampaignStorageRustFsIT`(S3 호환 저장소) | 끔 |
| `GRADE_TABLE_RAW_TSV` | `GradeTableRegionMatchTest`(저장소에 없는 원본 파일) | 끔 |
| `SEOUL_API_LIVE_TEST` | `SeoulBusApiClientTest`(실제 외부 API) | 끔 |

- PostgreSQL 계정은 `{접두사}_IT_DB_USER`·`{접두사}_IT_DB_PASSWORD`로 바꾼다(기본 postgres / it). JDBC URL에는 비밀번호를 넣지 않는다. URL은 가려지지 않고 Gradle 실행 기록에 남는다.
- **일회용 서버만 가리킨다.** 테스트마다 이름에 임의 값을 붙인 DB를 새로 만들고 끝나면 지운다. JVM이 강제로 종료되면 DB가 남는다. Valkey IT는 가리킨 서버의 0번 DB에 키를 쓴다.
- `LoginSessionValkeyTest`·`AuthRateLimitTest`는 환경변수 없이 Testcontainers로 Valkey를 띄운다. Docker가 필요하다.

## 새로 만들 때

1. DB는 `PostgresTestDatabase.create(접두사, 이름, changelog)`(`common`의 testFixtures)로 만든다. 스프링 컨텍스트가 필요한 `app` 테스트는 `PostgresContextInitializer`를 쓴다. 고정된 이름의 DB나 환경변수가 가리키는 DB를 직접 쓰지 않는다. 모듈 테스트가 동시에 돈다.
2. 파일 이름을 `*IT.kt`로 끝낸다. `check-skipped-tests.sh`가 이 이름으로 찾아, CI에서 한 건도 돌지 않았으면 실패시킨다.
3. 새 접두사를 쓰면 루트 `build.gradle.kts`의 `serverTestEnvironment`(테스트 작업의 입력)와 `ci.yml`·`coverage.yml`의 `env`에 더한다. 입력에 없으면 변수만 바꿔 다시 돌릴 때 `UP-TO-DATE`로 넘어간다.

## 장치

- **건너뜀 검사** — `.github/scripts/check-skipped-tests.sh`가 CI의 마지막 `check` 작업에서, 나눠 돌린 묶음의 결과를 모두 모아 돈다. 묶음이나 모듈이 빠져도 여기서 잡힌다. 허용 목록(위 표에서 "끔"인 셋) 밖에서 건너뛴 테스트가 하나라도 있으면 실패한다. `*IT`가 아닌 테스트도 결과 파일에 건너뜀으로 남으면 잡는다.
- **빌드 캐시** — 서버를 쓰는 변수가 켜져 있으면 테스트 결과를 빌드 캐시에 넣거나 꺼내지 않는다. 그래서 CI는 매번 모든 모듈의 테스트를 다시 돌린다. 서버 버전이 작업의 입력이 아니기 때문이다. 이름에 `PASSWORD`·`SECRET`·`KEY`가 든 변수는 값 대신 설정 여부만 입력에 넣는다.
- **changelog 전체 검증** — `app`의 `ChangelogSchemaPostgresIT`가 빈 DB에 루트 master를 적용하고 main의 모든 Exposed Table(클래스패스에서 찾는다)과 칸 이름·null 허용을 대조한다. Table 없이 changelog에만 두는 표는 그 테스트의 예외 목록에 이유와 함께 적는다.
