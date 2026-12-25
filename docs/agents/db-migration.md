# 블루그린 DB 마이그레이션 규칙

changelog나 Exposed Table·enum을 바꾸기 전에 읽는다. 배포 방식은 `docs/infra/docker-compose-deployment.md`에 있다.

## 변경별 배포 횟수

블루그린에서는 새 버전이 뜨면서 Liquibase로 스키마를 바꾸는 동안 **옛 버전이 그 스키마로 요청을 받는다.** 롤백한 뒤에도 옛 버전이 새 스키마에서 돈다. 그래서 changelog는 직전 버전 앱과 호환돼야 한다. 중간에 실패하면 앞 changeset은 커밋된 채 남으므로 **changeset 하나하나**가 호환돼야 한다.

| 변경 | 배포 | 방법 |
|---|---|---|
| 테이블·nullable 컬럼 추가 | 한 번 | 그대로 |
| NOT NULL 컬럼 추가 + 고정 기본값 | 한 번 | changelog에 `defaultValue*`(DB 기본값). Exposed `.default()`는 DB에 기본값을 만들지 않아 옛 버전 INSERT가 실패한다. 상수나 `now()` 같은 non-volatile만(volatile이면 테이블 재작성) |
| 기존 컬럼 NOT NULL (기본값 없는 새 컬럼 포함) | 두 번 | ① nullable로 추가, Table도 `.nullable()`, 새 코드는 항상 값을 쓴다, 기존 행을 채운다 ② 남은 행을 채우고 NOT NULL(예시 B), Table을 non-null로 |
| 컬럼 삭제 | 두 번 | ① Table에서 뺀다 + NOT NULL이면 같은 배포의 changelog에서 `dropNotNullConstraint`(예시 C) ② 삭제. Exposed는 Table에 선언된 컬럼을 모두 조회하고, INSERT에는 Table이 아는 컬럼만 넣는다 |
| 이름·타입 변경 | 세 번(롤백 일관성까지면 네 번) | ① 새 컬럼(nullable) 추가, 양쪽 쓰기, 옛 컬럼 읽기, 기존 행 복사 ② 새 컬럼 읽기·쓰기, Table에서 옛 컬럼 제거, 옛 컬럼 DROP NOT NULL ③ 옛 컬럼 삭제. `varchar(n)` 늘리기·`text` 전환은 한 번 |
| enum 값 추가 (`enumerationByName`) | 두 번 | ① 상수만 추가(옛 버전이 읽을 수 있게), CHECK·부분 인덱스 조건이 있으면 넓힌다 ② 그 값을 쓰기 시작. 한 번에 하면 롤백 뒤에도 그 행 때문에 옛 버전이 계속 500을 낸다 |
| 기존 테이블 인덱스·UNIQUE·FK | 한 번 | 예시 D. FK·CHECK는 `NOT VALID` 뒤 다른 changeset에서 `VALIDATE` |
| 대량 데이터 이관 | — | 기동과 마이그레이션이 120초(`HEALTH_TIMEOUT`) 안에 끝나야 배포가 성공한다. 넘으면 나누거나 `HEALTH_TIMEOUT=600 scripts/deploy.sh <태그>` |
| 새 모듈 스키마 | — | 배포 전에 `CREATE SCHEMA … AUTHORIZATION bus_owner`, `GRANT USAGE … TO bus_app`, `ALTER DEFAULT PRIVILEGES`를 관리자로 먼저 실행한다. 안 하면 green이 healthy가 된 뒤에야 그 모듈 요청이 권한 오류로 실패한다 |

**공통:** 적용된 changeset은 고치지 않는다(롤백한 옛 버전이 checksum 검사에서 실패할 수 있다). 잠금 대기 상한(3초)은 compose의 `SPRING_LIQUIBASE_URL`로 마이그레이션 연결에만 걸려 있다. 파일 안의 `SET lock_timeout`을 별도 changeset으로 두면 재시도 때 적용되지 않으니 쓰지 않는다.

**시간 경계:** 120초 안에 끝나면 성공. 120~160초 사이에 끝나면 잠금은 풀리지만 스키마는 바뀐 채 배포가 실패한다(롤백은 거부된다). 160초(120 + 종료 대기 40)를 넘기면 강제 종료되어 잠금이 남는다.

**예시 B. 기존 컬럼에 NOT NULL (②배포. changeset 하나가 트랜잭션 하나)**

```xml
<changeSet id="V0xx-1" author="bus"><sql>UPDATE s.t SET col = '<값>' WHERE col IS NULL</sql></changeSet>
<!-- PG18: 짧은 잠금, 검사 없음 -->
<changeSet id="V0xx-2" author="bus"><sql>ALTER TABLE s.t ADD CONSTRAINT nn_t_col NOT NULL col NOT VALID</sql></changeSet>
<!-- 다른 트랜잭션에서 검사. SHARE UPDATE EXCLUSIVE 라 읽기·쓰기를 막지 않는다 -->
<changeSet id="V0xx-3" author="bus"><sql>ALTER TABLE s.t VALIDATE CONSTRAINT nn_t_col</sql></changeSet>
```

Liquibase `addNotNullConstraint validate="false"`는 Oracle 전용이라 PostgreSQL에서는 `<sql>`을 쓴다.

**예시 C. 컬럼 삭제**

```xml
<!-- 배포 ①: Table 에서 legacy_col 을 뺀 코드와 함께 -->
<changeSet id="V0xx-1" author="bus">
  <dropNotNullConstraint schemaName="s" tableName="t" columnName="legacy_col" columnDataType="VARCHAR(20)"/>
</changeSet>
<!-- 배포 ②: 다음 배포 -->
<changeSet id="V0yy-1" author="bus"><dropColumn schemaName="s" tableName="t" columnName="legacy_col"/></changeSet>
```

**예시 D. 큰 테이블 인덱스**

```xml
<changeSet id="V0xx-1" author="bus" runInTransaction="false">
  <!-- 앞선 실패로 남은 INVALID 인덱스 정리. CREATE INDEX IF NOT EXISTS 는 INVALID 인덱스를 건너뛰므로 쓰지 않는다 -->
  <sql>DROP INDEX CONCURRENTLY IF EXISTS s.idx_t_col</sql>
  <sql>CREATE INDEX CONCURRENTLY idx_t_col ON s.t (col)</sql>
</changeSet>
```

- **DB 백업(`pg_dump`)이나 오래 걸리는 조회와 겹치지 않는 시간에 배포한다.** `CONCURRENTLY`는 먼저 시작한 트랜잭션이 끝나기를 기다린다. 다른 테이블만 읽는 트랜잭션도 기다리게 할 수 있고, 3초(`lock_timeout`)를 넘기면 새 버전이 기동하지 못해 배포가 실패한다. 배포 전에 오래 열린 트랜잭션을 확인한다: `SELECT pid, now()-xact_start AS 경과, left(query,80) FROM pg_stat_activity WHERE xact_start < now() - interval '3 seconds';`
- **실패하면 겹친 작업이 끝난 뒤 같은 태그로 다시 배포한다.** 직전 버전이 계속 응답하고, 이미 적용된 changeset은 건너뛰며, 실패한 changeset은 `DROP INDEX CONCURRENTLY IF EXISTS`부터 다시 실행해 INVALID 인덱스를 정리한다. 앞 changeset이 이미 적용됐으면 `--rollback`은 거부된다.

**저장소의 예:** `iam/V004`는 한 파일에서 컬럼 추가 → 이관 → NOT NULL → 옛 컬럼(`role_name`) 삭제를 한다. 블루그린이었다면 겹치는 동안 옛 버전이 실패하고 롤백도 못 한다(이미 적용된 이력이라 지금 걸린 위험은 아니다).

## Liquibase 잠금이 남았을 때

`deploy.sh`가 "Liquibase 잠금 때문에 멈췄다"로 실패하면:

1. **잠금을 쥔 쪽 확인.** `lockedby` 앞 12자가 컨테이너 ID다. `docker ps -a --no-trunc`로 그 컨테이너가 실행 중인지 본다. 실행 중이면 마이그레이션이 진행 중이니 기다린다.
   ```bash
   scripts/dc exec database psql -U postgres -d bus -c "SELECT locked, lockgranted, lockedby FROM public.databasechangeloglock"
   ```
2. **DB 안에 아직 도는 마이그레이션 세션이 없는지 확인.** 강제 종료된 쪽의 문장이 남아 있을 수 있다. 남아 있으면 끝나기를 기다린다(끝나면 PostgreSQL이 그 트랜잭션을 롤백한다).
   ```sql
   SELECT pid, client_addr, state, now()-query_start AS 경과, left(query,80)
     FROM pg_stat_activity WHERE datname = current_database() AND client_addr = '<lockedby 의 IP>';
   ```
3. **어디까지 적용됐는지 기록.** `SELECT id, filename, dateexecuted FROM public.databasechangelog ORDER BY orderexecuted DESC LIMIT 10;`
4. **그때 푼다.** `UPDATE public.databasechangeloglock SET locked = false, lockgranted = NULL, lockedby = NULL WHERE id = 1;`
5. **같은 태그로 다시 배포한다.** 남은 changeset만 적용된다.

1이나 2를 건너뛰고 풀면 마이그레이션 두 개가 동시에 돌 수 있다. 잠금이 남는 경우는 마이그레이션 중 강제 종료(stop 뒤 40초)나 기동 중 힙 부족뿐이다(Spring은 SIGTERM을 받아도 기동이 끝날 때까지 기다린다).
