---
name: add-changelog
description: Liquibase changelog로 스키마를 바꾸는 순서(테이블·칸·제약·시드 추가). "테이블 추가", "칸 추가", "changelog 추가", "마이그레이션", Exposed Table을 바꿀 때 사용.
---

# 스키마 변경 (Liquibase changelog)

DDL을 `psql` 등으로 직접 실행하지 않는다(`ddl-guard.sh`가 막는다). 운영 DB는 아직 없지만 이미 적용된 파일은 체크섬 때문에 고치지 않고 새 changeSet을 더한다.

## 순서

1. **번호** — `modules/<module>/src/main/resources/db/changelog/<module>/`에서 마지막 번호 다음을 쓴다. 파일 이름 형식은 그 모듈의 기존 파일을 따른다(stop `V008_region.xml`, iam `V014__create_...xml`). 같은 번호를 쓰는 브랜치가 있으면 머지 순서대로 다시 매긴다.
2. **파일** — 머리말의 `logicalFilePath`를 모듈 경로로 준다.
   ```xml
   <databaseChangeLog logicalFilePath="db/changelog/<module>/<파일명>.xml" ...>
     <changeSet id="V009-1" author="bus">
       <comment>무엇을 왜</comment>
       <createTable schemaName="<schema>" tableName="..." remarks="...">
   ```
   - 스키마를 항상 적는다: iam은 `auth`·`audit`, 나머지는 모듈 이름과 같다.
   - 테이블과 칸에 `remarks`를 단다. 제약·인덱스에 이름을 준다(`pk_`, `ck_`, `idx_`).
   - 새 changeSet에는 `<rollback>`을 둔다.
   - 다른 모듈 스키마로 FK를 걸지 않는다.
   - stop은 정규식 리터럴 대신 master의 속성(`${stop.stopIdPattern}` 등)을 쓴다.
   - 본보기: `modules/stop/.../db/changelog/stop/V008_region.xml`
3. **master** — 그 모듈의 `db.changelog-master.xml`에 한 줄 설명 주석과 `<include>`를 더한다. 새 모듈이면 `modules/app/.../db/changelog/db.changelog-master.xml`에도 넣는다.
4. **Exposed** — Table object(스키마 명시, `"stop.region"`)와 Entity class를 맞춘다. Entity는 companion의 `create`로만 만든다.
5. **H2 테스트** — app의 H2 테스트는 `SchemaUtils.create(...)`로 테이블을 만든다. 테이블이나 칸을 바꿨으면 그 목록과 직접 보내는 요청 본문을 같이 고친다(`grep -rn "SchemaUtils.create" modules/*/src/test`).

## 검증

```bash
./gradlew :modules:<module>:test :modules:app:test
```

- PostgreSQL 전용 문법(정규식 CHECK, `DO` 블록, 시드)은 H2로 확인되지 않는다. `*PostgresIT`(기본 비활성)를 일회용 PostgreSQL로 돌린다. 환경변수와 주의점은 `docs/agents/one-time-cleanup-migrations.md`. 개발 DB를 가리키지 않는다(테스트가 DB를 지우고 만든다).
- 로컬 DB 적용은 `run-app` 스킬로 앱을 띄워 확인한다.
- 칸·제약의 의미가 규칙이면 모듈 `AGENTS.md`에 적는다.
