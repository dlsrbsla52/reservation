# 한 번만 도는 정리 마이그레이션 (stop V005·V006, iam V012, reservation V004)

> 읽을 때: 이 changelog들이나 `stop_merge_map`을 다룰 때, 아래 PostgreSQL IT를 돌릴 때. 평소 기능 작업에는 필요 없다.

## stop

- `stop_merge_map`은 V005가 같은 정류장 두 줄(3월 ARS 방향·7월 9자리 방향)을 합친 기록(지운 UUID → 남긴 UUID)이다. reservation 등 다른 스키마의 옛 UUID 참조는 옮기지 않았다(정책 Q1 임시 기준: 테스트 예약·계약을 비움).
- **V005와 테스트 데이터 정리(iam V012, reservation V004)는 개발 DB에서 한 번만 도는 정리다.** 루트 master 순서(iam → stop → reservation) 때문에 reservation V004가 행 수 상한에 걸려 멈춰도 iam V012(계약 오버라이드 삭제)와 V005는 이미 커밋돼 있다. 이 위험은 받아들였고(리뷰 R1), 그때는 `stop_merge_map`을 보고 수동으로 복구한다.

검증: V005·V006은 PostgreSQL 정규식·`DO` 블록을 쓰므로 `StopKeyNormalizationPostgresIT`(기본 비활성)가 일회용 PostgreSQL에 V001~V004만 적용하고 짝·고아·한쪽 단가·변경 이력·두 칸이 같은 수기 줄·예전 JPA FK 픽스처를 넣은 뒤 나머지 changelog를 적용해 확인한다. 사전 검사 (1)~(4)와 사후 검사에서 멈추는 경우, V006 롤백도 확인한다. V005 사전 검사는 처음 걸린 검사 번호와 건수를 실패 메시지에 담는다. V007은 5자리가 아닌 `ars_no` INSERT가 CHECK로 실패하는지, 위반 행이 있으면 사전 검사가 건수를 담아 멈추고 아무것도 바꾸지 않는지, 롤백을 확인한다. 롤백은 지정한 changeSet부터 마지막 것까지 되돌리므로(`rollbackThrough`) changelog를 더해도 개수를 고치지 않는다. 새 changeSet에는 롤백 블록을 둔다. 테스트마다 DB(`stop_key_it*`)를 지우고 다시 만든다.

```bash
docker run -d --rm --name stop-it-pg -e POSTGRES_PASSWORD=it -p 25501:5432 postgres:18.3
STOP_IT_JDBC_URL=jdbc:postgresql://localhost:25501/postgres \
  ./gradlew :modules:stop:test --tests "*StopKeyNormalizationPostgresIT"
docker stop stop-it-pg
```

접속 계정은 `STOP_IT_DB_USER` / `STOP_IT_DB_PASSWORD`로 바꾼다(기본 postgres / it). DB를 지우고 만들므로 개발·운영 DB를 가리키지 않는다.

## iam

- V012는 개발 DB에서 한 번만 도는 테스트 계약 정산 비율 오버라이드 정리다. reservation V004보다 먼저 커밋되므로 V004가 상한에 걸려 멈추면 지운 오버라이드는 수동으로 복구한다(리뷰 R1). `CommissionOverrideCleanupPostgresIT`(기본 비활성)가 상한 멈춤과 정리를 일회용 PostgreSQL에서 확인한다. 테스트마다 DB(`iam_cleanup_it*`)를 지우고 다시 만든다.

```bash
docker run -d --rm --name iam-it-pg -e POSTGRES_PASSWORD=it -p 25434:5432 postgres:18.3
IAM_IT_JDBC_URL=jdbc:postgresql://localhost:25434/postgres \
  ./gradlew :modules:iam:test --tests "*CommissionOverrideCleanupPostgresIT"
docker stop iam-it-pg
```

## reservation

- **V004는 개발 DB에서 한 번만 도는 테스트 예약·계약 정리다**(stop V005 정류장 중복 정리 뒤 정책 Q1). 예약 100건·계약 50건을 넘으면 멈춘다. 루트 master 순서(iam → stop → reservation) 때문에 멈춰도 iam V012(계약 오버라이드 삭제)와 stop V005는 이미 커밋돼 있다. 이 위험은 받아들였고(리뷰 R1), 그때는 수동으로 복구한다(지운 정류장 UUID는 `stop.stop_merge_map`).
- `TestDataCleanupPostgresIT`(기본 비활성)가 V004의 상한 멈춤과 비우기를 확인한다. `StopHoldPostgresIT`와 같은 `RESERVATION_IT_JDBC_URL`을 쓰고 테스트마다 DB(`reservation_cleanup_it*`)를 지우고 다시 만든다.
