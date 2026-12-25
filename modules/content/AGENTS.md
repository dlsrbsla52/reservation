# AGENTS.md — content

`modules/content`는 홈페이지 콘텐츠(포트폴리오·공지사항·FAQ·온라인 문의)와 그 이미지 저장을 맡는 도메인 라이브러리 모듈이다. 실행은 `modules/app`이 한다.
공개 화면은 이 모듈의 컨트롤러(`/api/v1/content/**`)를 직접 부르고, 관리자 화면은 iam admin API(`/api/v1/admin/content/**`) → `ContentAdminPort` → app `IamContentAdminAdapter`를 거쳐 이 모듈의 Service를 부른다.

Base package: `com.media.bus.content`

## Database

- **Schema:** `content` (`db/changelog/content/`, `logicalFilePath`는 `db/changelog/content/<파일명>.xml`)
- 테이블: `portfolio`, `notice`, `notice_image`(FK `notice_id` → `notice`, ON DELETE CASCADE), `faq`, `inquiry`
- 이미지 키 유니크(V002): `portfolio.image_key`, `portfolio.thumbnail_key`, `notice_image.image_key`에 칸마다 유니크 인덱스가 있다. 중복이 남아 있으면 마이그레이션이 그 칸 이름을 알리며 멈춘다
- Exposed 테이블에도 외래키를 `reference(...)`로 선언한다. 선언하지 않으면 Exposed가 INSERT 순서를 몰라 자식 행을 먼저 넣어 FK 오류가 난다(테스트 H2에도 FK가 생겨야 이 문제를 잡는다)

## 구성

| 위치 | 역할 |
|---|---|
| `controller/Content*Controller` | 공개 API. 조회 5개와 문의 등록 1개가 `ApiPathPolicy.PUBLIC_ENDPOINTS`에 있다. 경로 변수 대신 `/detail?id=` 쿼리를 쓴다(공개 경로는 정확 일치) |
| `service/*Service` | 공개용(`getPublic*`, `readPublic`)과 관리자용 메서드. 진입점에서 `InputValidator.validate`를 호출한다 |
| `service/PortfolioWriter`·`NoticeWriter` | 포트폴리오·공지 쓰기(등록·수정·삭제·순서 변경) **트랜잭션 경계**. Service가 외부 호출(S3 HEAD)을 끝낸 뒤 부른다. FAQ·문의는 Service가 트랜잭션을 연다(문의 접수만 Repository) |
| `scheduler/InquiryPurgeScheduler` | 처리 완료 문의의 보관 기간 파기(기본 매일 03:30 KST, `purge-cron`) |
| `service/ContentImageService` | 업로드 URL 발급(용도·형식·크기 검증, 키 생성)과 등록 전 키 형식·업로드 여부 확인 |
| `storage/ContentStorage` | S3 호환 저장소(운영 S3 이미지 버킷) presigned PUT, HEAD, 커밋 후 삭제. S3 호출은 `common`의 `ObjectStorage`를 `private` 필드로 갖고 한다. 클라이언트는 처음 쓸 때 만든다(설정이 없어도 기동한다) |
| `guard/InquiryRateLimiter` | 공개 문의 IP별 호출 제한(`common`의 `RedisRateLimiter`, 기본 10분 5회). 설정값은 1회·1초 이상이어야 기동한다. 공용 제한기에서 0은 "제한 없음"이라, 설정 실수로 제한이 사라지지 않게 막는다 |
| `result/ContentResult` | 결과 코드 `W` 접두사 |

## 규칙

- **공개 조회 API를 새로 만들면 컨트롤러에 `@Bulkhead(name = "publicContent")`를 붙인다.** 로그인 없이 부를 수 있어, 몰리면 DB 자리를 모두 차지해 예약까지 429가 된다(`PublicContentLoadTest`). 서비스에 붙이면 DB 자리를 먼저 잡은 뒤라 소용없다. IP별 호출 제한을 쓰지 않는 이유는 `TRUSTED_PROXIES`가 틀리면 홈페이지 전체가 막히고, 공개 조회는 Valkey가 멈춰도 동작해야 하기 때문이다
- **이미지 키는 서버가 만든다.** 등록·수정 요청의 키는 `ContentImageService.keyPattern`(용도 접두사 + UUID)과 맞아야 하고, HEAD로 실제 업로드를 확인한다. 모든 키의 형식을 먼저 보고 하나라도 틀리면 HEAD를 보내지 않는다. 클라이언트가 임의 키를 넣지 못하게 한다
- **저장소 삭제는 커밋 뒤에 한다.** 교체·삭제된 이미지는 `ContentStorage.deleteAfterCommit`으로 넘긴다. 커밋 뒤 가상 스레드로 넘겨 DB 커넥션을 붙잡지 않고, 롤백이면 지우지 않는다. 실패(예외, `DeleteObjects` 응답의 `errors()`)는 로그만 남긴다(고아 객체는 허용, 깨진 이미지는 막는다)
- **지우기 직전에 그 키를 쓰는 글이 있는지 다시 확인한다**(`ContentImageRepository.findInUse`). 쓰는 글이 있으면 그 키를 지우지 않고, 확인에 실패하면 아무것도 지우지 않고 경고를 남긴다. 확인은 커밋 뒤 콜백이 아니라 콜백이 시작한 가상 스레드에서 한다. 바깥 트랜잭션은 이 스레드를 기다리지 않으므로 교착이 없고, 확인이 DB 자리를 따로 하나 얻는다. 자리가 없으면 확인 실패로 보고 지우지 않는다. 확인을 콜백 안으로 옮기지 않는다
- **교체 판정은 키 집합 차로 한다.** 포트폴리오 수정은 `{이전 원본, 이전 썸네일} - {새 원본, 새 썸네일}`만 삭제 대상이고, 새로 확인할 키는 `{새 키} - {이전 키}`다. 원본·썸네일을 맞바꾸거나 한 키를 두 칸에 써도 쓰는 객체를 지우지 않는다
- **이미지 키 소유권:** 다른 행(포트폴리오 원본·썸네일, 공지 이미지)이 이미 쓰는 키를 등록·수정에 쓰면 409(`W0019`)로 거절한다. 한 객체를 두 행이 공유하면 한쪽 삭제가 다른 쪽 이미지를 깰 수 있기 때문이다(삭제 직전 확인이 있어도 아직 커밋되지 않은 행은 보지 못한다). 동시 요청은 칸별 유니크가 막고 위반을 `W0019`로 바꾼다. 사전 검사(`ContentImageRepository.isInUse`)도 지우지 않는다. 한 행의 원본을 다른 행의 썸네일로 쓰는 경우는 칸별 유니크로 막지 못한다. 공지 이미지 행은 키 순서로 넣는다(요청 순서대로 넣으면 같은 이미지 여러 장을 반대 순서로 저장하는 요청끼리 교착이 나 500이 된다)
- **겹친 수정:** 수정은 행을 잠그고, 업로드 확인을 생략한 이전 이미지가 아직 그 행에 있는지 다시 본다. 그 사이 다른 요청이 뺐으면 409(`W0021`)다(이미 지워진 이미지를 가리키지 않게). 이미지가 그대로면 성공하고, 행이 지워졌으면 404다. 남은 틈: 다른 행에서 막 빠진 키를 재사용하는 요청이 업로드 확인을 통과하고 아직 커밋하지 않았으면, 삭제 직전 확인에 보이지 않아 그 객체가 지워질 수 있다(화면은 늘 새 키를 쓴다)
- **순서 변경**은 전체 행을 잠그고 한다. 겹치면 나중 요청의 순서가 온전히 남는다
- **트랜잭션 안에서 외부 호출을 하지 않는다.** 전역 벌크헤드(`@Transactional`·`@Repository` 감쌈, 퍼밋 19개)를 오래 점유하기 때문이다. 문의 호출 제한(Redis)과 이미지 업로드 확인(S3 HEAD)은 트랜잭션 시작 전에 끝내고, Service(트랜잭션 없음) → Writer·Repository(`@Transactional`)로 저장한다. 같은 클래스 안 호출은 프록시를 타지 않으므로 Writer를 따로 둔다
- **같은 `legacyIdx` 동시 등록:** 사전 조회 뒤 저장이 유니크 위반이나 `W0019`로 실패하면 먼저 저장된 항목을 다시 조회해 돌려준다(500이 되지 않는다). 그 밖의 실패는 다시 조회하지 않고 원래 예외를 그대로 던진다
- **문의 권한:** 목록·상세는 `READ`, 상태 변경·삭제는 `WRITE`(iam `AdminInquiryController`)
- **문의 처리 메모 의미:** 상태 변경 요청의 `memo`가 null이면 기존 메모 유지, 빈 문자열이면 지움, 그 외는 trim해 저장한다. "상담 완료"는 `PUT .../{id}/status`의 `DONE`이다
- **문의 처리자·처리 시각:** 상태가 바뀔 때만 달라진다. `DONE`이 되면 그때의 관리자와 시각, `RECEIVED`로 되돌리면 둘 다 비운다. 메모만 고치면 그대로라 파기 시점도 밀리지 않는다
- **문의 삭제·파기:** `DELETE /api/v1/admin/content/inquiry/{id}`(WRITE)는 `ContentAdminPort.deleteInquiry` → `InquiryService.delete`. `DONE`으로 바뀐 시각부터 `content.inquiry.retention`(기본 90d, 1일 미만이면 기동 실패)이 지난 문의는 `InquiryPurgeScheduler`가 한 번의 DELETE로 지우고 건수만 로그에 남긴다(개인정보 값은 남기지 않는다). `content.inquiry.purge-enabled=false`로 끈다(`application-openapi.yml`, 앱 컨텍스트 테스트)
- **프록시 뒤 클라이언트 IP:** 호출 제한이 `request.remoteAddr`를 쓴다. 운영은 Caddy가 방문자 IP 하나만 넘기고 `TRUSTED_PROXIES`가 Caddy 고정 IP 하나를 믿어 방문자별로 제한된다(기본값은 루프백만 믿는다)
- **접근 로그:** `common`의 `AccessLoggingFilter`는 공개 문의·관리자 문의 경로의 요청·응답 본문을 기록하지 않는다
- **공개 응답에는 객체 키 대신 공개 URL**(`public-base-url` + 키)을 준다. DB에는 키만 저장한다
- **이관 멱등성:** `legacyIdx`가 같은 포트폴리오·공지는 새로 만들지 않고 기존 항목을 돌려준다(이관 스크립트 재실행 대비). `register`가 `Registered.created`로 새로 만들었는지 알리고, iam은 false면 등록 감사를 남기지 않는다
- **요청 DTO의 생략 가능한 Boolean은 nullable로 둔다.** 이 프로젝트의 Jackson 설정은 Kotlin 기본값을 역직렬화에 쓰지 않아, `Boolean = true` 같은 필드를 JSON에서 빼면 400(본문 해석 불가)이 된다. 기본값은 어댑터·서비스에서 채운다
- 정렬: 모든 목록의 마지막 기준은 `id DESC`다(같은 값일 때 순서 고정). 포트폴리오는 `sort_order` 큰 값이 먼저(새 항목이 맨 앞), FAQ는 작은 값이 먼저(새 항목이 맨 뒤). 순서 변경은 전체 ID 목록을 받아야 한다

## Configuration

```yaml
# modules/app/src/main/resources/application.yml (값은 루트 .env 의 CONTENT_STORAGE_*)
content.storage: endpoint, presign-endpoint, region, bucket, access-key, secret-key, public-base-url, path-style, upload-expiry(10m), max-upload-bytes(10MB)
content.storage 타임아웃: api-call-timeout(5s), api-call-attempt-timeout(2s). spring.data.redis.timeout·connect-timeout 500ms
content.inquiry: rate-limit(5), rate-window(10m), retention(90d, 최소 1d), purge-enabled(true), purge-cron(0 30 3 * * *, KST. yml에는 없고 코드 기본값)
```

- 운영: AWS S3 이미지 버킷(공개 접근 차단, CloudFront OAC로 `img.mbus.co.kr`에서 공개). region 기본값은 `ap-northeast-2`(R2 시절 `auto`로 S3에 서명하면 거절된다). `access-key`·`secret-key`를 둘 다 비우면 SDK 기본 자격 증명 체인(EC2 역할)을 쓴다. 둘 중 하나만 채우면 설정이 없는 것으로 본다(`W0016`). 역할에는 객체 권한과 함께 `s3:ListBucket`(접두사 조건)을 줘야 없는 이미지가 403·500이 아니라 404·`W0008`이 된다. presigned PUT 서명 기간은 역할 자격 증명의 만료 앞까지로 줄인다(`ObjectStorageClientFactory.signatureDuration`). 버킷 CORS에 사이트 origin의 PUT 허용. 버킷·경로는 `docs/ci-cd/S3 버킷과 이미지 저장 경로.md`
- 보고서·소재 같은 비공개 파일은 이 버킷에 두지 않는다. 이미지 버킷은 CloudFront로 통째로 공개된다(비공개 저장소는 `campaign`)
- **로컬 확인용: RustFS**(`docker-compose-local.yml`의 `rustfs`·`rustfs-init`). 운영에는 배포되지 않는다. `application-local.yml`이 `localhost:9000`, path-style, 로컬 전용 더미 키를 쓴다. 운영 `CONTENT_STORAGE_*`는 읽지 않고 `LOCAL_CONTENT_STORAGE_*`만 읽는다(운영 저장소 오접속 방지). `allow-default-credentials: false`라 키를 빈 값으로 주면 `W0016`이다(개발자의 실제 AWS 키로 서명하지 않음)
- `presign-endpoint`: 서버가 접속하는 주소와 브라우저가 업로드할 주소가 다를 때(로컬 compose의 app 컨테이너: `rustfs:9000` / `localhost:9000`)만 지정한다

## 테스트

| 테스트 | 고정하는 것 |
|---|---|
| `*ServiceTest` (H2 + MockK 저장소) | 공개/관리자 목록 노출 규칙, 정렬(동률 `id DESC`), 검색, 이관 멱등성(동시 등록 충돌 포함), 이미지 검증·교체(맞바꾸기·같은 키)·삭제 대상·키 소유권, 조회수, 문의 동의·호출 제한·처리·메모 의미·삭제·파기 |
| `ContentImageServiceTest` | 키 형식, 형식·용량·용도 검증 |
| `ContentStorageTest` | presigned URL 서명 헤더(`content-type`·`content-length`), 커밋 후에만 삭제·롤백이면 삭제 안 함 |
| `ContentStorageErrorTest` | 가짜 S3 서버로 404·403·500·연결 실패·`DeleteObjects` 오류 응답 |
| `ContentStoragePropertiesTest` | 키를 비우면 기본 자격 증명 체인(로컬처럼 끄면 설정 없음), 공개 주소·한쪽 키만 있으면 설정 없음, region 기본값 |
| `InquiryPurgeSchedulerTest`·`InquiryPurgeSchedulerWiringTest` | 보관 기간 기준 시각, 예외 격리, 켰을 때 기본 cron으로 등록되고 끄면 등록되지 않음 |
| `InquiryRateLimiterTest`·`InquiryRateLimitSettingSpecTest` | IP 해시 키, 429, Redis 장애 변환, 0·1초 미만 설정이면 기동 실패 |
| `ImageKeyOwnershipSpecTest` | 유니크 위반 → `W0019`, 원본·썸네일 교차 사용, `legacyIdx` 재조회 조건, 겹친 수정 `W0021`·404 |
| `ContentImageVerificationSpecTest` | 형식 검사가 HEAD보다 먼저, 발급한 모든 형식의 키 통과 |
| `InquiryHandlingSpecTest`·`InquiryRetentionSettingSpecTest` | 처리자·처리 시각과 파기 기준, `retention` 최소 1일 |
| `FaqSortSpecTest` | FAQ 동률 `id DESC` |
| `ContentStorageExpirySpecTest` | 업로드 URL 만료 1초~7일 보정, `If-None-Match` 없음 |
| `ContentServiceGapTest` | 공지·FAQ 삭제, 숨긴 포트폴리오, 순서 변경 거절, 검색어 특수문자, 페이지 검증 |
| `ContentTransactionBoundaryTest` | 업로드 확인은 트랜잭션 밖, 삭제 요청은 안, 거절된 등록은 아무것도 남기지 않음(실제 Spring 프록시) |
| `ContentImageInUseSpecTest` | 지우기 직전에 다른 글이 쓰기 시작한 이미지는 남김, 쓰는 키 조회(숨긴 글 포함) |
| `RegisterCreatedSpecTest` | 새 등록과 기존 항목을 가르는 `created`(동시 등록 충돌 포함) |
| `InquiryPurgeStatusSpecTest` | 처리 시각이 남아 있어도 `RECEIVED` 문의는 파기하지 않음 |
| `ContentConcurrencyPostgresIT` | 동시 등록·수정·삭제·순서 변경 |
| `NoticeImageOrderPostgresIT` | 같은 이미지 여러 장을 반대 순서로 동시에 저장해도 교착 없이 `W0019` |
| `ImageKeyUniqueMigrationPostgresIT` | V002 인덱스, 중복이 있으면 멈춤, 정리 뒤 재실행 |
| app `IamContentAdminAdapterTest`·`IamContentAdminAdapterMappingTest` | DTO 필드 변환, 생략 Boolean 기본값, 4xx 전달 |
| app `RowLockSqlSpecTest` | 공지·포트폴리오 수정·삭제와 포트폴리오·FAQ 순서 변경, 정류장 단가 변경의 `FOR UPDATE` |

`*PostgresIT`는 CI에서 돌고 로컬은 환경변수가 있을 때만 돈다(`docs/agents/integration-tests.md`). DB를 만들고 지우므로 일회용 PostgreSQL만 가리킨다. 계정은 `CONTENT_IT_DB_USER`·`CONTENT_IT_DB_PASSWORD`로 바꾼다(기본 postgres / it).

```bash
docker run -d --rm --name content-it-pg -e POSTGRES_PASSWORD=it -p 25435:5432 postgres:18.3
CONTENT_IT_JDBC_URL=jdbc:postgresql://localhost:25435/postgres \
  ./gradlew :modules:content:test --tests "*PostgresIT"
docker stop content-it-pg
```
