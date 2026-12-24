# AGENTS.md — campaign

`modules/campaign`은 계약 뒤의 광고 운영(송출리포트·게첨 일정·소재)을 맡는 도메인 라이브러리 모듈이다. 실행은 `modules/app`이 한다.
지금은 DB·API가 없다. 송출리포트 키트 설정 변환기와 비공개 객체 저장소만 있다. 보고 프로필·내려받기 API·보고 일정·소재 업로드는 다음 작업에서 붙는다.

Base package: `com.media.bus.campaign`

## 의존

- `modules/common`(저장소 `ObjectStorage`, 예외·결과 코드), `modules/auth-contract`만 쓴다.
- 다른 도메인 모듈(iam·stop·reservation·content)에 의존하지 않는다(`ModuleBoundaryTest`). 계약 묶음·정류장 값이 필요하면 이 모듈에 포트(`CampaignContractPort`, `CampaignStopPort`)를 두고 `app` 어댑터가 구현한다. 관리자 API는 iam `/api/v1/admin/campaign/**` → iam 포트 → app 어댑터로 이 모듈의 Service를 부른다.

## 구성

| 위치 | 역할 |
|---|---|
| `report/kit/ReportBundleSnapshot` | 키트 설정을 만들 입력. 계약 묶음(노출 기간, 청구 개월, 보너스 개월 — 기간 보너스와 협의로 준 무상 개월(정책 Q22)을 합친 값, 유료 정류장 할인 후 금액 합), 정류장(9자리 ID, ARS, 이름, DB 좌표, 무상 여부, 다른 정류장과 ARS 공유 여부), 보고 프로필(고객 이름·주소·병원 좌표·고객에게 보일 비고·생활인구 정류장) |
| `report/kit/KitConfigMapper` | 스냅샷 → `KitConfig`. 순수 함수(`object`)이고 DB·포트를 부르지 않는다 |
| `report/kit/KitConfig` | 저장소 밖 송출리포트 키트의 `설정/<고객>.json`과 칸 이름·형식이 같은 JSON |
| `storage/CampaignStorage` | 비공개 버킷 presigned PUT·GET, HEAD, 범위 GET, 커밋 후 삭제. S3 호출은 `common`의 `ObjectStorage`를 `private` 필드로 갖고 한다(밖으로 내보내면 접두사 검사를 비켜 간다). 클라이언트는 처음 쓸 때 만든다(설정이 없어도 기동한다) |
| `result/CampaignResult` | 결과 코드 `G` 접두사 |

## 키트 설정 규칙

키트는 정류장을 ARS로 묶고 `contract` 객체를 리포트 HTML에 통째로 넣는다. 변환기는 이 동작을 전제로 다음을 지킨다. 숫자 규칙(송출·노출·CPM)은 키트 것을 바꾸지 않는다.

- 칸: `customer`, `address`, `hospital_latlng`, `stops[].ars/name/latlng/service/stop_id`, `contract.start/end/months/bonus_months/monthly_fee/total/note`, `lifepop_stops`. `stop_id`(9자리)·`months`·`bonus_months`는 지금 키트가 읽지 않는다(키트 템플릿 정리 뒤 쓴다).
- **`contract`에는 위 칸만 넣는다.** 고객에게 그대로 보이므로 판매자·할인율·내부 메모를 넣지 않는다. `note`는 보고 프로필의 "고객에게 보일 비고"만 쓰고, 비면 키를 뺀다.
- **월 광고비가 없으면 `monthly_fee`·`total` 키를 뺀다.** 키트가 CPM 장을 뺀다. 금액을 지어내지 않는다. 있으면 `total` = 유료 정류장 할인 후 금액 합(VAT 별도), `monthly_fee` = `total` ÷ (청구 + 보너스 개월), 원 미만 버림. 금액이 0이거나 월 광고비가 0원이 되면 두 키를 함께 뺀다.
- **정류장이 모두 무상인데 금액이 0보다 크면 거절한다**(`G0017`). 금액이 없거나 0이면 받는다.
- **`bonusMonths`에는 협의로 준 무상 개월(정책 Q22)도 넣는다.** 무상 개월은 보너스 개월처럼 청구 없이 노출만 늘리므로 월 광고비의 나눗수(보너스 포함 노출 개월)에 들어가야 한다. 묶음의 기간 보너스만 넘기면 `monthly_fee`가 크게 나온다. 스냅샷을 채우는 어댑터(RP-2)가 두 값을 합쳐 넘긴다.
- **고객 이름·주소·비고·정류장 이름에 `<`·`>`·`"`가 있으면 거절한다**(`G0013`). 키트가 이 값들을 이스케이프 없이 `<script>` 안 JSON, `innerHTML`, 큰따옴표 속성(`aria-label`)에 넣기 때문이다. 키트 템플릿이 이스케이프하게 되면(RP-3·RP-10) 이 검사를 다시 본다.
- 날짜는 `yyyyMMdd`(Asia/Seoul). `end`는 노출 마지막 날이다. 계약의 `contract_end_date`는 끝을 포함하지 않으므로(`[)`) 1나노초 앞 날짜를 쓴다.
- 좌표는 `[위도, 경도]`다. DB는 `x_crd`=경도, `y_crd`=위도라 순서를 뒤집는다. 좌표는 항상 채운다(키트가 ARS로 좌표를 찾는 경로를 타지 않게). 국내 범위(위도 33~39, 경도 124~132)를 벗어나면 거절한다(뒤바뀐 좌표·0 좌표 차단). 병원 좌표는 `G0016`, 정류장 좌표는 `G0005`이고 경계값은 받는다.
- 무상 정류장만 `service: true`를 넣고 유상 정류장에는 키를 넣지 않는다.
- **같은 ARS를 쓰는 다른 정류장이 있으면 거절한다**(`G0004`, 409). 묶음 안 중복과 묶음 밖 정류장(`arsSharedWithOtherStop`) 모두다. 키트가 ARS당 첫 정류장만 남겨 다른 정류장의 운행횟수·설치 노선이 섞이기 때문이다.
- `stop_id`는 9자리 숫자, ARS는 5자리 숫자만 받는다. ARS가 null이어도 `G0003`이다. `lifepop_stops`는 9자리 ID로 받아 ARS로 바꾸고, 묶음에 없는 정류장이면 거절한다. 비면 키를 뺀다(키트 기본값: 유료 정류장 전부).
- **거절 로그(WARN)에는 정류장 ID와 칸 이름만 남긴다**(기간 거절은 노출 기간과 개월 수도). 고객 이름·주소·비고·정류장 이름의 값과 병원 좌표값은 남기지 않는다.
- 테스트·예시에는 합성 값만 쓴다. 실제 고객(병원) 이름·주소·금액·정류장을 코드와 픽스처에 넣지 않는다.

## 저장소 규칙

- **비공개 버킷이다.** 공개 URL·CloudFront를 두지 않는다. 내려받기·보기는 presigned GET이고 만료는 설정과 상관없이 5분 이하다(`campaign.storage.download-expiry`가 0 이하이거나 5분을 넘으면 5분으로 바꾸고 기동할 때 WARN을 남긴다). 파일 이름을 주면 `Content-Disposition: attachment`로 내려받게 한다.
- 키는 서버가 만든다. 접두사는 `raw/`, `normalized/`, `jobs/`, `reports/`, `results/`, `creative/`로 나눠 운영 IAM을 접두사별로 준다(`docs/ci-cd/S3 버킷과 이미지 저장 경로.md`). 역할에는 객체 권한과 함께 `s3:ListBucket`(접두사 조건)이 있어야 없는 객체가 403이 아니라 404(→ `head`·`readRange`가 null)다.
- **presigned PUT은 `CampaignStorage.UPLOAD_KEY_PREFIXES`(`creative/`) 아래 키만 받는다**(`..`·`//` 포함 거절, 500/`G0014`). 크기는 1바이트~`campaign.storage.max-upload-bytes`(저장소 쪽 상한)만 받는다(400/`G0015`). 소재 규격(형식·크기·픽셀)은 소재 서비스가 따로 검사한다.
- **업로드 URL은 한 번만 쓸 수 있다.** `If-None-Match: *`를 서명에 넣어 같은 키에 객체가 있으면 저장소가 412로 거절한다. 브라우저는 응답 `headers`를 모두 보내고, 버킷 CORS가 `Content-Type`과 `If-None-Match`를 허용해야 한다. 객체를 지운 뒤 만료 전이면 다시 올릴 수 있다.
- presigned URL 서명 기간은 1초~7일로 맞춘 뒤 역할 임시 자격 증명의 만료 앞까지로 줄인다(`ObjectStorageClientFactory.signatureDuration`). 응답의 `expiresAt`이 실제 만료와 같다.
- `readRange`는 버킷이 없으면 500/`G0011`이다. `head`는 404에 본문이 없어 버킷 이름이 틀려도 null이다.
- 업로드한 파일의 형식은 범위 GET(최대 1MB)으로 앞부분만 읽어 확인한다. 전체를 메모리에 올리지 않는다.
- 저장소 삭제는 커밋 뒤에 한다(`deleteAfterCommit`, 롤백이면 지우지 않음, 실패·설정 없음은 로그만). 1,000개씩 나눠 보내고 한 묶음이 실패해도 나머지를 보낸다. 다른 `afterCommit` 콜백 안에서 부르면 실행되지 않으므로 부르지 않는다. 트랜잭션 안에서 저장소를 부르지 않는다.
- 설정이 없으면(주소·버킷이 비었거나 키를 하나만 채움, 로컬에서 키가 빔) 저장소를 쓰는 요청만 500/`G0010`이다.

## Configuration

```yaml
# modules/app/src/main/resources/application.yml (값은 루트 .env 또는 Secrets Manager bus/prod 의 CAMPAIGN_STORAGE_*)
campaign.storage: endpoint, presign-endpoint, region(ap-northeast-2), bucket, access-key, secret-key, path-style, allow-default-credentials(true, 로컬 false), upload-expiry(10m), max-upload-bytes(32MB), download-expiry(5m, 상한 5m), api-call-timeout(5s), api-call-attempt-timeout(2s)
```

- 운영: AWS S3 비공개 버킷. `access-key`·`secret-key`를 둘 다 비우면 SDK 기본 자격 증명 체인(EC2 역할)을 쓴다.
- 로컬: `docker-compose-local.yml`의 RustFS 비공개 버킷 `bus-campaign`(`rustfs-init`이 공개 정책을 지우고 공개 접근 차단을 켠다). `application-local.yml`은 운영 `CAMPAIGN_STORAGE_*`를 읽지 않고 `LOCAL_CAMPAIGN_STORAGE_*`만 읽는다(키를 안 주면 RustFS 접속 키 `LOCAL_CONTENT_STORAGE_*`를 같이 쓴다). 키를 빈 값으로 주면 미설정(`G0010`)이다(`allow-default-credentials: false`).

## 테스트

| 테스트 | 고정하는 것 |
|---|---|
| `KitConfigMapperTest` | 합성 예시(`src/test/resources/kit/synthetic-config.json`)와 키·구조·값 동일, 광고비 없으면 금액 키 없음, `contract` 허용 칸만, ARS 공유 거절, 위도·경도 순서, 무상 `service`, 서울 날짜·마지막 날, 형식 검증, HTML을 깨는 문자 거절. 숫자는 정책과 무관한 더미 |
| `KitConfigMapperSpecTest` | ARS null 거절, 병원·정류장 좌표의 경계값과 거절 코드 구분, 모두 무상인데 금액이 있으면 거절, 월 0원이면 금액 키 없음, 자정이 아닌 종료 시각의 마지막 날, 거절 로그에 정류장 ID·칸 이름만 있고 고객 값·병원 좌표값이 없음 |
| `CampaignStorageTest` | presigned GET 만료 5분 이하, 첨부 내려받기, presigned PUT 서명 헤더·업로드 접두사·크기 범위, 설정 없음(로컬 빈 키 포함) 거절, 범위 상한, 커밋 후 삭제 |
| `CampaignStorageErrorTest` | 가짜 S3 서버로 404·403·416·500·연결 실패·`DeleteObjects` 오류, 업로드 접두사 검사를 비켜 가는 공개 멤버가 없음 |
| `CampaignStorageSpecTest` | 범위 읽기의 버킷 없음 구분, 업로드 URL의 `If-None-Match` 서명, 업로드·내려받기 만료 보정과 경고, 제한 시간 초과 시 `G0011` |
| `CampaignStorageRustFsIT` | **실제 RustFS**(기본 비활성)로 익명 GET 403, presigned PUT·GET, 같은 업로드 URL 재사용 412(`If-None-Match`를 빼면 403), HEAD, 범위 GET, 없는 버킷 `G0011`, 삭제 |

`CampaignStorageRustFsIT`는 일회용 RustFS에 테스트 버킷을 만들고 끝나면 지운다. 공유 로컬 RustFS(`bus-rustfs-local`, 9000)를 가리키지 않는다.

```bash
docker run -d --rm --name campaign-it-s3 -p 29000:9000 \
  -e RUSTFS_ACCESS_KEY=it-access-key -e RUSTFS_SECRET_KEY=it-secret-key -e RUSTFS_ADDRESS=":9000" rustfs/rustfs:1.0.6
CAMPAIGN_STORAGE_IT_ENDPOINT=http://localhost:29000 ./gradlew :modules:campaign:test --tests "*CampaignStorageRustFsIT"
docker stop campaign-it-s3
```

접속 키는 `CAMPAIGN_STORAGE_IT_ACCESS_KEY` / `CAMPAIGN_STORAGE_IT_SECRET_KEY`로 바꾼다(기본 `it-access-key` / `it-secret-key`).
