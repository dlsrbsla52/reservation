# AWS CloudFront 기반 첫 운영 배포

2026-12-09 기준. 두 저장소는 첫 배포를 준비 중이다. 이 문서를 신규 운영 배포 기준으로 삼고, 기존 Cloudflare Pages·Tunnel·R2 및 Lightsail 조합은 이전 검토안으로 분류한다.

## 현재 저장소 상태

| 대상 | 확인 결과 | AWS 배포 시 작업 |
| --- | --- | --- |
| 백엔드 `reservation` | 루트 `docker-compose.yml`은 Caddy, ARM64 앱(블루그린), PostgreSQL, Valkey를 단일 호스트에서 실행한다. 호스트에는 Caddy의 8080(CloudFront용)과 80·443(`mbus.co.kr` → `www` 이동용)만 열고 Actuator는 컨테이너 루프백 8081에서 확인한다. | 맥에서 `scripts/build-and-push.sh`로 ECR에 올리고 서버에서 `scripts/deploy.sh`로 배포한다. 절차는 `docs/infra/docker-compose-deployment.md`에 있다. 로컬 개발은 `docker-compose-local.yml`을 쓴다. |
| 프론트 `mbus` | Next.js 정적 내보내기와 상세 경로 3개 전환을 적용했다. | 첫 배포에서는 로컬에서 `out/`을 빌드해 S3에 배포한다. 관리자 화면은 `www`의 `/manager`를 사용한다. |
| 레거시 URL | 프론트 `public/_redirects`에 Cloudflare Pages용 301 규칙이 있다. | CloudFront Function으로 옮긴다. 개별 매핑, 마지막 와일드카드, 기존 쿼리 문자열 제거 동작을 검증한다. |
| 배포 자동화 | 두 체크아웃에서 GitLab CI 설정 파일을 확인하지 못했다. 기존 ECR 계획은 `docs/infra/container-image-deployment-plan.md`에 있다. | 첫 배포는 로컬 빌드와 수동 업로드로 진행한다. 동일 절차를 이후 GitLab에 자동화할 수 있다. |

기존 Cloudflare 작업 목록은 양쪽의 `docs/feature/hosting-setup.md`와 백엔드 `docs/infra/mbus-production-readiness.md`에서 확인할 수 있다.

## AWS 구성 제안

| 공개 주소 | 요청 경로 | 설정 |
| --- | --- | --- |
| `mbus.co.kr` | 가비아 포워딩 → `www.mbus.co.kr` | DNS는 가비아에서 관리한다(Route 53을 쓰지 않는다). 기존 DNS의 메일 레코드를 보존한다. |
| `www.mbus.co.kr` | CloudFront → 비공개 S3 REST 원본 | `out/`을 배포한다. CloudFront Function으로 페이지 요청을 `/경로/index.html`에 매핑하고 확장자가 있는 정적 파일 경로는 그대로 전달한다. |
| `api.mbus.co.kr` | CloudFront(VPC 원본, HTTP) → EC2 Caddy(8080) → Spring Boot 컨테이너 | API 캐시를 끄고 필요한 메서드, Authorization, Cookie, Origin, 프리플라이트 헤더와 쿼리 문자열 전달을 검증한다. 응답의 Set-Cookie 전달도 확인한다. |
| `img.mbus.co.kr` | CloudFront → 비공개 S3 REST 원본 | OAC로 공개 승인된 이미지의 조회를 허용한다. 브라우저의 서명 URL PUT은 S3로 직접 보내고 S3 CORS에서 허용한다. |

저비용 초기 구성은 EC2 한 대에서 API, PostgreSQL, Valkey를 실행한다. Caddy의 8080은 CloudFront VPC 원본 보안 그룹에서만 접근하게 한다. 80·443은 인터넷에 열되 `mbus.co.kr`을 `https://www.mbus.co.kr`로 넘기기만 한다. 앱 컨테이너의 8080과 8081은 호스트에 공개하지 않는다. CloudFront 커스텀 도메인 인증서는 ACM `us-east-1`에 발급한다. [CloudFront 인증서 요구사항](https://docs.aws.amazon.com/AmazonCloudFront/latest/DeveloperGuide/cnames-and-https-requirements.html) · [S3 OAC](https://docs.aws.amazon.com/AmazonCloudFront/latest/DeveloperGuide/private-content-restricting-access-to-s3.html)

## 애플리케이션 설정

- 프론트 빌드에 `NEXT_PUBLIC_API_BASE_URL=https://api.mbus.co.kr`을 주입한다. 백엔드 `COOKIE_SECURE=true`와 `CORS_ALLOWED_ORIGIN=https://www.mbus.co.kr`을 맞춘다. 별도 관리자 도메인을 도입하면 `CORS_ADMIN_ALLOWED_ORIGIN`과 프론트 호스트 설정을 함께 검증한다.
- `TRUSTED_PROXIES`는 compose가 Caddy의 고정 IP로 정한다. 서버마다 다른 `CADDY_TRUSTED_PROXIES`만 `deploy/server.env`에 넣는다. 실제 클라이언트 IP와 임의 전달 헤더 처리를 시험한다. Docker 헬스 체크는 루프백 8081의 Actuator를 사용한다.
## 이미지 제공과 업로드

- 로고와 서비스 소개 사진 등 프론트 `public/images/` 파일은 `out/images/`에 포함된다. 프론트 배포와 함께 웹용 S3 버킷에 올라가며 `www.mbus.co.kr/images/…`에서 제공한다.
- 관리자 업로드 이미지는 별도의 비공개 S3 버킷에 보관한다. Spring Boot가 S3 PUT 서명 URL을 발급하면 브라우저가 S3에 직접 업로드한다. S3 CORS에는 운영 프론트 origin과 PUT에 필요한 헤더를 허용한다. 조회는 `img.mbus.co.kr`의 CloudFront OAC로 제공한다. [S3 서명 URL 업로드](https://docs.aws.amazon.com/AmazonS3/latest/userguide/PresignedUrlUploadObject.html)
- 운영 설정에는 실제 S3 리전과 엔드포인트(`https://s3.ap-northeast-2.amazonaws.com`), 버킷, `CONTENT_STORAGE_PUBLIC_BASE_URL=https://img.mbus.co.kr`을 사용한다. `CONTENT_STORAGE_ACCESS_KEY`·`SECRET_KEY`를 둘 다 비우면 SDK 기본 자격 증명 체인으로 EC2 역할을 쓴다. 역할에는 이미지 버킷의 `portfolio/*`·`notice/*`에 `s3:PutObject`·`s3:GetObject`(HEAD)·`s3:DeleteObject`를, 버킷 ARN에 같은 접두사로 조건을 건 `s3:ListBucket`을 준다. `s3:ListBucket`이 없으면 S3가 없는 객체에 404 대신 403을 줘서 "업로드하지 않은 이미지"가 400이 아니라 500이 된다. 정책 예시와 첫 배포 확인 절차는 [S3 버킷과 이미지 저장 경로](S3%20버킷과%20이미지%20저장%20경로.md#역할-권한-iam)에 있다. 로컬 개발은 RustFS를 사용한다.
- 보고서·소재는 CloudFront에 연결하지 않는 별도 비공개 버킷에 둔다([S3 버킷과 이미지 저장 경로](S3%20버킷과%20이미지%20저장%20경로.md)). 앱은 presigned URL(내려받기 5분 이하)로만 내보낸다. 앱 역할에는 `creative/*`·`reports/*`·`results/*`·`jobs/*` 접두사별 객체 권한과 같은 접두사 조건의 `s3:ListBucket`을, 수집 배치의 작업 역할에는 `raw/*`·`normalized/*`·`reports/*`·`results/*`·`jobs/*` 객체 권한(삭제 없음)과 같은 조건의 `s3:ListBucket`을 준다. 버킷은 버전 관리와 함께 이전 버전 삭제 수명 주기(`creative/`·`jobs/`는 7일)를 둔다.
- 가져올 로컬 업로드가 있다면 S3에 동일한 객체 키로 복사하고, 메타데이터가 참조하는 키로 CloudFront 조회가 가능한지 확인한다. 공개 이미지 버킷에는 공개가 승인된 콘텐츠만 둔다.

## 운영 데이터와 비밀값

- 운영 DB로 Aurora PostgreSQL을 채택하면 Compose의 로컬 DB 주소를 클러스터 엔드포인트로 바꾸고, 선택한 엔진 버전에서 Liquibase와 PostgreSQL 확장 호환성, TLS 인증서 검증, 백업 복원을 확인한다. Valkey 운영 방식은 컨테이너 또는 ElastiCache 중 별도로 결정한다.
- 운영 값은 앱이 시작할 때 Secrets Manager의 비밀 `bus/prod`에서 직접 읽는다(`application-prod.yml`).

### DB 계정

앱을 처음 띄우기 전, 빈 운영 DB에서 [`create-db-accounts.sql`](../infra/create-db-accounts.sql)을 한 번 실행한다. 단일 서버에서는 `scripts/deploy.sh --init`이 대신 실행한다. 테이블을 만드는 계정(`bus_owner`)과 앱이 쓰는 계정(`bus_app`)을 나눠, 앱이 뚫려도 테이블을 지우거나 감사 로그를 고치지 못하게 한다. 앱이 먼저 떠서 스키마가 생긴 DB에는 쓸 수 없다.

### 이미지

`scripts/build-and-push.sh`가 캐시 없이 빌드하고, 취약점(HIGH·CRITICAL)이 0건일 때만 커밋 해시 태그로 ECR에 올린다. ECR 태그는 바꿀 수 없어 보안 패치를 반영하려면 새 커밋이 필요하다.

### 운영 값 준비

1. Secrets Manager에 `bus/prod`를 만들고 아래 값을 JSON으로 넣는다. 로컬 값을 재사용하지 않는다.
2. EC2 역할에 이 비밀만 읽는 권한(`secretsmanager:GetSecretValue`)을 준다. 컨테이너 안에서 역할을 쓰려면 인스턴스 메타데이터의 홉 제한(`http-put-response-hop-limit`)이 2여야 한다.
3. 앱은 compose의 `SPRING_PROFILES_ACTIVE=prod`로 이 비밀을 읽는다. 값을 바꾸면 `scripts/deploy.sh <지금 태그>`로 다시 띄워야 적용된다.

| 이름 | 필수 | 내용 |
| --- | --- | --- |
| `DB_HOST`, `DB_PORT`, `DB_NAME` | | 단일 서버에서는 `docker-compose.yml`이 정하므로 넣지 않는다. Aurora로 옮길 때 넣는다 |
| `DB_USERNAME`, `DB_PASSWORD` | O | 앱 계정 `bus_app` |
| `DB_OWNER_USERNAME`, `DB_OWNER_PASSWORD` | O | 테이블을 만드는 계정 `bus_owner`. 시작할 때 Liquibase만 쓴다 |
| `REDIS_PASSWORD` | O | Valkey 비밀번호. 주소(`REDIS_HOST`, `REDIS_PORT`)는 `docker-compose.yml`이 정한다 |
| `CORS_ALLOWED_ORIGIN` | O | `https://www.mbus.co.kr` |
| `SEOUL_API_KEY`, `CONTENT_STORAGE_*` | | 정류소 일괄 등록, 이미지 저장소. 저장소 키를 비우면 EC2 역할을 쓴다 |
| `CAMPAIGN_STORAGE_ENDPOINT`, `CAMPAIGN_STORAGE_REGION`, `CAMPAIGN_STORAGE_BUCKET` | | 보고서·소재 비공개 버킷. `CAMPAIGN_STORAGE_ACCESS_KEY`·`SECRET_KEY`는 넣지 않는다(EC2 역할) |
| `iam.rate-limit.login-ip.count` 등 | | 호출 한도를 급히 풀 때만 `"0"` |

환경변수가 Secrets Manager보다 우선한다. 같은 이름을 컨테이너 환경변수로 주면 그 값이 쓰인다. 그래서 `docker-compose.yml`에는 비밀값을 적지 않는다.

CloudFront를 거치면 리버스 프록시에는 방문자 대신 CloudFront 서버의 IP가 보인다. Caddy가 실제 방문자 IP로 `X-Forwarded-For`를 새로 써서 앱에 넘긴다(`deploy/caddy/Caddyfile`). 첫 배포 뒤 로그의 `ip=`가 방문자 IP인지 확인한다.

## 첫 배포와 출시 검증

1. 배포할 커밋을 기록하고 로컬에서 빌드한다. 백엔드는 `./gradlew clean build`와 `./gradlew :modules:app:bootJar`를 검증하고 ARM64 이미지를 빌드한다. 프론트는 `npm ci`, `npm run check`, 운영 공개 변수를 사용한 `npm run build`를 실행한다.
2. 배포 담당자는 권한이 부여된 AWS 프로필로 백엔드 ARM64 이미지를 커밋 SHA 태그와 함께 ECR에 올리고 프론트 `out/`을 웹용 S3에 업로드한다. 프론트 해시 자산을 먼저 올리고 HTML과 라우팅 데이터를 갱신한다. 이전 배포로 복귀할 수 있도록 이미지 다이제스트와 프론트 산출물을 보관한다. GitLab 자동화 시 AWS OIDC 단기 권한을 사용한다. [GitLab AWS OIDC](https://docs.gitlab.com/ci/cloud_services/aws/)
3. 운영 공개 전에 로그인·토큰 갱신, 예약, 상세 경로 직접 진입과 새로고침, 이미지 업로드·조회, 레거시 301, API 응답 캐시 정책과 원본 우회 차단을 시험한다.
4. CloudFront의 뷰어 TLS 정책에서 PQC를 지원하는 정책을 선택하고, 지원 브라우저가 실제 API 도메인에서 ML-KEM 하이브리드 키 교환을 협상했는지 확인한다. 필요 시 `CloudFront-Viewer-TLS-Details`를 원본에서 수집한다. 이 값은 브라우저→CloudFront 구간을 나타낸다. CloudFront→EC2 원본은 별도로 검증한다. [CloudFront PQC TLS 정책](https://aws.amazon.com/about-aws/whats-new/2025/09/amazon-cloudfront-TLS-policy-post-quantum-support/) · [뷰어 TLS 세부 헤더](https://aws.amazon.com/about-aws/whats-new/2026/10/cloudfront-viewer-isp-post-quantum-visbility/)
5. 운영 배포 전 이전 이미지 다이제스트, 인프라 설정 버전, DB 복원 절차를 확보한다. 최초 배포 시에는 도메인 변경 전 DNS 레코드를 보관한다. Liquibase 변경과 앱 이미지의 호환성을 확인한 뒤 롤백 가능 범위를 정한다.
