# 프론트엔드 개발자 온보딩 가이드

> 본 문서는 **프론트엔드 개발자**가 본 예약 시스템 백엔드와 통신할 때 필요한 최소한의 정보를 한 곳에 모아둔 가이드입니다.
> API 명세는 **Swagger UI(OpenAPI 3.0)** 를 단일 진실의 원천(Single Source of Truth) 으로 사용합니다.
> 본 문서가 잘못된 경우 항상 **Swagger UI > 코드 > 본 문서** 순으로 신뢰하십시오.

---

## 1. 프로젝트 한눈에 보기

본 프로젝트는 **버스 정류소 광고 예약 시스템**입니다.
Spring Boot 4.1 + Kotlin 2.3.20 기반의 **모듈러 모놀리스**로, 애플리케이션 하나(`app`, 포트 8080)가 다음 도메인 모듈을 함께 실행합니다.
(2026-11 이전에는 gateway + 서비스 3개로 나뉜 MSA였습니다. **URL·요청·응답 형식은 그대로**입니다.)

| 모듈 | 역할 |
|------|------|
| **app** | 실행 모듈. 로그인 세션 확인, 경로 허용 목록, CORS |
| **iam** | 회원가입 · 로그인 · 회원/관리자 관리 |
| **stop** | 버스 정류소 데이터 CRUD (서울 열린데이터광장 연동) |
| **reservation** | 정류소 광고 계약 + 예약 핵심 비즈니스 |
| **common / auth-contract** | 공유 라이브러리 모듈 |

추가 인프라:

| 컴포넌트 | 포트 | 용도 |
|----------|------|------|
| PostgreSQL 18.3 | 15433 | 주 DB (모듈별 schema: `auth` / `audit` / `stop` / `reservation`) |
| Valkey 8.1.6 (Redis 호환) | 6379 | 로그인 세션 / 캐시 / 분산 락 |

> 💡 **프론트엔드 입장에서 알아둘 핵심 한 줄**
> 클라이언트는 **8080** 하나만 호출합니다. 예전 서비스 포트(8181/8182/8183)는 더 이상 없습니다.

---

## 2. Base URL & 환경별 진입점

| 환경 | Base URL |
|------|----------|
| 로컬 개발 | `http://localhost:8080` |
| 스테이징 / 운영 | 별도 공유 (AWS 환경, HTTPS 필수) |

모든 API의 prefix는 `/api/v1/`입니다. 앱은 아래 prefix만 받고, 그 밖의 경로는 **404**입니다.

| 경로 패턴 | 담당 모듈 |
|-----------|-------------|
| `/api/v1/auth/**` | iam |
| `/api/v1/admin/**` | iam (관리자 사이트 로그인만 통과, 아니면 403) |
| `/api/v1/member/**` | iam |
| `/api/v1/stop/**` | stop |
| `/api/v1/reservation/**` | reservation |
| `/api/v1/contract/**` | reservation |

- 로그인하지 않았으면 **401 `A0031`**, `X-Site` 헤더가 없으면 **403 `A0032`** 입니다([5. 인증 흐름](#5-인증-흐름-쿠키-세션)).
- `X-User-*` 헤더는 보내도 무시됩니다. 회원 정보는 로그인 세션에서만 읽습니다.

---

## 3. Swagger UI를 통한 API 개발 (가장 중요)

본 프로젝트는 **springdoc-openapi** 기반으로 **통합 Swagger UI 하나**를 제공합니다(로컬 `local` 프로필에서만 열림).
API 명세, 요청/응답 스키마, 시도(Try it out)는 **모두 Swagger UI에서 확인**하는 것을 표준 워크플로로 잡습니다.

### 3-1. Swagger UI 진입점

| 대상 | Swagger UI | OpenAPI JSON (스펙 다운로드) |
|--------|------------|-------------------------------|
| 전체 API | http://localhost:8080/swagger-ui.html | http://localhost:8080/api-docs |

- 운영(기본 프로필)에서는 Swagger UI와 `/api-docs`가 꺼져 있습니다(404).
- 빌드로 스펙 파일을 만들 수도 있습니다: `./gradlew generateAllOpenApiDocs` → `modules/app/build/docs/openapi/openapi.yaml`.
- **스키마 이름 변경(전환 시)**: 같은 이름의 DTO가 한 명세에 섞이지 않도록 다음 스키마 이름을 바꿨습니다. 생성 클라이언트를 쓰면 타입 이름을 갱신하세요.
  - 관리자 지도 API: `AdminStopBoundsResponse`, `AdminStopMarkerResponse` (`stopsType`은 문자열)
  - 공개 지도 API: `StopMapBoundsResponse`, `StopMapMarkerResponse` (`stopsType`은 enum)
  - 예약 상담 이력: `ReservationConsultationHistory`(공개), `AdminConsultationHistory`(관리자)

### 3-2. 프론트엔드 권장 워크플로

1. **명세 확인** — 통합 Swagger UI에서 엔드포인트 · Request/Response DTO · 에러 코드를 확인
2. **OpenAPI 스펙 다운로드** — `/api-docs` 엔드포인트에서 JSON을 받아 클라이언트 코드 자동 생성
   - 권장 도구: [openapi-typescript](https://github.com/drwpow/openapi-typescript), [orval](https://orval.dev/), [openapi-generator-cli](https://openapi-generator.tech/)
   - 예: `npx openapi-typescript http://localhost:8080/api-docs -o ./src/api/schema.ts`
3. **Mock & 시도** — Swagger UI의 `Try it out` 기능으로 실제 응답 확인 후 프론트엔드 구현 시작
4. **변경 감지** — 백엔드 PR 머지 후 `/api-docs` 스펙을 재생성하여 타입을 동기화 (CI에 자동화 권장)

### 3-3. Swagger UI에서 로그인하기

1. 우측 상단 **Authorize** 버튼을 눌러 `X-Site`에 `user`(관리자는 `admin`)를 넣습니다.
2. `POST /api/v1/auth/login`(관리자는 `/api/v1/auth/admin/login`)을 실행합니다. 세션 쿠키는 브라우저가 알아서 저장하고 보냅니다.

---

## 4. 공통 응답 포맷 (`ApiResponse<T>`)

모든 API 응답은 다음 래퍼로 직렬화됩니다. 프론트엔드는 응답 처리 시 항상 `code`로 분기하고 `data`를 본 페이로드로 추출하세요.

### 4-1. 성공 응답

```json
{
  "code": "00000",
  "message": "success",
  "data": { /* 실제 페이로드 */ }
}
```

### 4-2. 데이터 없는 성공 응답

```json
{
  "code": "00000",
  "message": "회원가입이 완료되었습니다. 이메일 인증을 진행해주세요.",
  "data": null
}
```

### 4-3. 페이지 응답 (`PageResult<T>`)

```json
{
  "code": "00000",
  "message": "success",
  "data": {
    "content": [ /* 항목 배열 */ ],
    "page": 0,
    "size": 20,
    "totalElements": 137,
    "totalPages": 7
  }
}
```

> 페이지네이션 파라미터는 **`?page=0&size=20`** 형식, `page`는 **0-base** 입니다.

### 4-4. 에러 응답

```json
{
  "code": "00301",
  "message": "이메일 또는 비밀번호가 일치하지 않습니다.",
  "data": null
}
```

- `code`는 **5자리 영숫자 문자열** (예: `00000` 성공, `00301` 인증 실패 등)
- HTTP 상태 코드는 예외 종류에 따라 `400`/`401`/`403`/`404`/`500`이 자동 매핑됩니다.
- 비즈니스 에러 코드는 모듈별로 영역이 분리되어 있으며, 정확한 매핑은 **Swagger 응답 예시 + 백엔드 `Result` enum** 을 참고하세요.

| 상태 코드 | 의미 | 프론트엔드 대응 가이드 |
|-----------|------|------------------------|
| 400 | `BusinessException` — 유효성/비즈니스 위반 | 사용자에게 `message` 노출 |
| 401 | 로그인 필요 또는 인증 실패 | **`code`가 `A0031`일 때만** 로그아웃 처리 후 로그인 페이지 이동. 비밀번호 불일치 등 다른 401은 `message` 노출 |
| 403 | 권한 없음 | 페이지 접근 차단 / 안내 모달 |
| 404 | 리소스 없음 | 404 화면 또는 토스트 |
| 500 | 서버 오류 | 사용자에게는 일반 메시지, 상세는 Sentry/로그 |
| 503 | 일시 장애(`00290`) | 로그아웃하지 말고 다시 시도 안내 |

---

## 5. 인증 흐름 (쿠키 세션)

### 5-1. 프론트엔드가 지킬 것

1. **모든 요청에 `withCredentials: true`** — 세션 쿠키가 오가려면 필요합니다.
2. **로그인이 필요한 모든 요청과 로그인 요청에 `X-Site: user` 또는 `X-Site: admin` 헤더** — 어느 로그인을 쓸지 정하고 CSRF도 막습니다. 없으면 403 `A0032`입니다.
3. **`code`가 `A0031`인 401일 때만 로그아웃 처리** — 비밀번호 불일치(401)나 서버 장애(503)로 로그아웃시키지 않습니다.

세션 ID는 **HttpOnly 쿠키**라 자바스크립트로 읽을 수 없습니다. 토큰을 저장하거나 갱신할 필요도 없습니다.

| 사이트 | 쿠키 (로컬은 `__Host-` 없음) | 안 쓰면 만료 | 최대 |
|------|------|------|------|
| 일반 (`X-Site: user`) | `__Host-mbus_session` | 7일 | 30일 |
| 관리자 (`X-Site: admin`) | `__Host-mbus_admin_session` | 30분 | 12시간 |

### 5-2. 인증 시퀀스

```
[로그인]
  Client → POST /api/v1/auth/login  { loginId, password }
           Headers: X-Site: user
  Server → 200 OK  { code: "00000" }
           Set-Cookie: __Host-mbus_session=...; HttpOnly; Secure; SameSite=Strict; Path=/

[로그인 여부 확인 — 화면을 처음 열 때]
  Client → GET /api/v1/member/me   (쿠키 자동 전송, X-Site: user)
  Server → 200 OK (로그인 상태) / 401 A0031 (로그인 안 함)

[로그아웃]
  Client → POST /api/v1/auth/logout   (X-Site: user)
  Server → 200 OK (쿠키 즉시 만료)
```

비밀번호를 바꾸면 **모든 기기가 로그아웃**되므로 다시 로그인하도록 안내합니다.

### 5-3. 도메인 주의사항

- 쿠키가 `SameSite=Strict`라 **화면과 API가 같은 상위 도메인**(`www.mbus.co.kr` / `api.mbus.co.kr`)에 있어야 합니다. `*.cloudfront.net`이나 `*.pages.dev` 주소로 열면 로그인되지 않습니다.
- 운영 환경에서는 `Secure` 쿠키라 **HTTPS에서만 동작**합니다.

### 5-4. axios 예시

```ts
import axios from "axios";

const api = axios.create({
  baseURL: "http://localhost:8080",
  withCredentials: true,
});

api.interceptors.request.use((config) => {
  config.headers.set("X-Site", "user"); // 관리자 화면은 "admin"
  return config;
});

api.interceptors.response.use(
  (res) => res,
  (error) => {
    if (error.response?.data?.code === "A0031") logout();
    return Promise.reject(error);
  },
);
```

---

## 6. 주요 API 카탈로그 (요약)

> 상세 명세는 **반드시 각 서비스의 Swagger UI**에서 확인하십시오. 본 표는 화면 설계용 개요입니다.

### 6-1. 인증 (iam, `/api/v1/auth`)

| Method | Path | 설명 |
|--------|------|------|
| POST | `/register` | 회원가입 (이메일 인증 메일 발송) |
| POST | `/login` | 로그인 → 세션 쿠키 (본문에는 값 없음) |
| GET  | `/verify-email?token=...` | 이메일 인증 |
| POST | `/verify` | 2차 본인 인증 (민감 작업 전) |
| POST | `/logout` | 현재 세션 로그아웃 |
| POST | `/password-reset/request` | 비밀번호 초기화 메일 요청 |
| POST | `/password-reset/verify` | 초기화 토큰 검증 |
| POST | `/password-reset/confirm` | 새 비밀번호로 변경 |
| POST | `/password/change` | 로그인 상태에서 비밀번호 변경 |
| POST | `/reactivate` | 비활성화 계정 재활성화 |
| GET  | `/sessions` | 내 활성 세션 목록 |
| DELETE | `/sessions/{sessionId}` | 특정 세션 강제 로그아웃 |
| DELETE | `/sessions` | 현재 세션 제외 모두 로그아웃 |

비밀번호를 여러 번 틀리거나 가입·재설정을 반복하면 `429 / A0033`을 반환한다. 로그인이 몰리면 `429 / 00270`을 반환한다.
둘 다 로그아웃시키지 말고 "잠시 후 다시 시도"로 안내한다. 로그인은 5분, 가입·재설정은 10분~1시간 뒤에 풀린다.

### 6-2. 회원 (iam, `/api/v1/member`)

| Method | Path | 설명 |
|--------|------|------|
| GET  | `/me` | 내 정보 조회 (로그인 필요) |
| POST | `/find/me` | 아이디 찾기 (로그인 불필요). 본문에 `memberName` + `phoneNumber` 또는 `email`. 응답은 `loginId`만 |
| POST | `/modify` | 내 정보 수정 |
| DELETE | `/withdraw` | 회원 탈퇴. 마지막 활성 최고 관리자는 `409 / A0067` |
| POST | `/deactivate` | 계정 비활성화. 마지막 활성 최고 관리자는 `409 / A0067` |

아이디 찾기는 `POST /api/v1/member/find/me`에 JSON 본문을 보낸다. 이전 GET 호출은 지원하지 않는다.
IP당 1분 5회, 전화번호·이메일 각각 10분 5회를 초과하면 `429 / A0022`를 반환한다.
ACTIVE·INACTIVE 회원만 조회하며, SUSPENDED·WITHDRAWN 회원은 회원 없음으로 응답한다.
발송 수단 도입 전까지는 로그인 아이디를 직접 반환하므로, 회원 존재 여부를 숨기는 처리는 후속 과제다.

### 6-3. 관리자 (iam, `/api/v1/admin`) — 관리자 사이트 로그인 필수

최고 관리자가 만든 관리자는 첫 로그인 뒤 비밀번호를 바꾸기 전까지 모든 API가 `403 / A0034`다. 이 코드를 받으면 비밀번호 변경 화면으로 보낸다.
비밀번호 변경(`POST /api/v1/auth/password/change`), 로그아웃, 내 정보(`GET /api/v1/member/me`)만 쓸 수 있고, 바꾸면 로그아웃되므로 다시 로그인한다.

단건 정류소 등록은 ADMIN 카테고리 + WRITE 권한을 요구한다(ADMIN_USER 포함).
정류소 조회·단가 관리·일괄 등록은 ADMIN_MASTER·ADMIN_DEVELOPER + MANAGE 권한을 요구한다.
회원 생성·조회·정지 등은 ADMIN_MASTER + MANAGE, 역할·권한 관리는 ADMIN_MASTER + MANAGE다.
메서드별 `@Authorize`가 최종 기준이며, 일반 사이트 로그인으로는 사용할 수 없다.
관리자·파트너 계정 생성, 회원·파트너 정지·해제와 강제 로그아웃, 역할 변경, 역할의 권한 할당·해제, 비밀번호 초기화, 파트너 임시 비밀번호 발급은 요청한 관리자가 그사이 정지됐으면 `403 / A0069`다.

| Method | Path | 설명 |
|--------|------|------|
| POST | `/members` | 회원 생성 |
| GET  | `/members` | 회원 목록 |
| GET  | `/members/search` | 회원 검색 |
| GET  | `/members/{memberId}` | 회원 상세 |
| PUT  | `/members/{memberId}/suspend` | 회원 정지. 최고 관리자도 다른 최고 관리자가 정지할 수 있다(본인 제외). 마지막 활성 최고 관리자는 `409 / A0067`. 이미 정지된 회원을 다시 정지하면 200이고 남은 세션만 끊는다 |
| POST | `/members/{memberId}/logout` | 회원을 모든 기기에서 로그아웃 |
| PUT  | `/members/{memberId}/unsuspend` | 정지 해제. 본인은 `400 / A0068` |
| GET  | `/members/{memberId}/status-history` | 상태 변경 이력 |
| GET/POST/PUT/DELETE | `/authorization/...` | 역할/권한 관리. 본인 역할 변경 `400 / A0065`, 최고 관리자 역할의 `MANAGE` 해제 `400 / A0066`, 마지막 활성 최고 관리자의 역할 변경 `409 / A0067` |
| POST | `/stop/simple` | 정류소 단건 등록 (수동, ADMIN + WRITE) |
| POST | `/stop/register/bulk` | 서울 열린데이터광장 일괄 동기화 |

### 6-4. 정류소 (stop, `/api/v1/stop`)

| Method | Path | 설명 |
|--------|------|------|
| GET  | `/api/v1/stop` | 정류소 목록 (검색/필터) |

정류소 `stopName`은 공백뿐인 값을 허용하지 않는 최대 200자 접두 검색이고 `%`·`_`·`\`는 문자 그대로 처리한다.
이름 조회가 100건을 넘으면 400을 반환한다. 이 경우 `stopName` 대신 `keyword`를 사용해 페이지 조회한다.
페이지 조회는 `page >= 0`, `size=1~100`, `keyword` 최대 200자를 허용한다.
`keyword`에서도 `%`·`_`·`\`는 문자 그대로 처리한다.

정류소 등록(단건·일괄)은 관리자 기능이라 관리자 사이트에서 `POST /api/v1/admin/stop/simple`, `POST /api/v1/admin/stop/register/bulk`로 호출한다(6-3). 예전 `/api/v1/stop/simple`, `/api/v1/stop/register/bulk`는 없어졌다.

### 6-5. 계약 (reservation, `/api/v1/contract`) — 회원 본인 계약 조회

계약 생성은 관리자 기능이므로 관리자 사이트에서 `POST /api/v1/admin/contract`(iam)로 호출한다.

| Method | Path | 설명 |
|--------|------|------|
| GET  | `/api/v1/contract/me?page=0&size=20` | 내 계약 목록 |
| GET  | `/api/v1/contract/{contractId}` | 계약 단건 상세 |

### 6-6. 예약 (reservation, `/api/v1/reservation`)

| Method | Path | 설명 |
|--------|------|------|
| POST | `/api/v1/reservation` | 예약 생성 |
| GET  | `/api/v1/reservation/me?page=0&size=20` | 내 예약 목록 |
| GET  | `/api/v1/reservation/{reservationId}` | 예약 상세 |
| DELETE | `/api/v1/reservation/{reservationId}` | 예약 취소 (PENDING 단계만 가능) |

---

## 7. 권한 모델

본 시스템은 두 축으로 권한을 표현합니다. 프론트엔드 라우팅 가드는 `GET /api/v1/member/me` 응답을 사용해 구현합니다. `find/me`는 아이디 찾기라 `loginId`만 돌려주므로 권한 판단에 쓸 수 없습니다.

| 항목 | 의미 | 예시 값 |
|--------|------|---------|
| `memberType` | 회원 카테고리 | `MEMBER`, `ADMIN`, `ADMIN_MASTER` 등 |
| `permissions` | 행위 권한 (쉼표 구분) | `READ,WRITE,MANAGE` |
| `emailVerified` | 이메일 인증 여부 | `true` / `false` |

> 화면의 권한 확인은 메뉴를 보이고 감추는 용도입니다. **실제 권한은 서버가 요청마다 다시 확인합니다.**

---

## 8. 로컬 백엔드 실행 방법 (프론트엔드 개발자용)

프론트엔드 개발자가 백엔드 환경을 직접 띄울 때 사용하는 최단 경로입니다.

### 8-1. 사전 준비

- Docker Desktop (또는 OrbStack)
- 포트 충돌 확인: `8080`, `18080`(디버그), `15433`, `6379`

### 8-2. 실행

```bash
# 1. 저장소 클론 후 디렉토리 이동
cd reservation

# 2. 전체 스택 기동 (로컬 모드)
docker compose -f docker-compose-local.yml up -d --build

# 3. 정상 기동 확인 — 컨테이너 healthcheck(Actuator 는 컨테이너 안 8081 에서만 열림)
docker compose -f docker-compose-local.yml ps

# 4. Swagger UI 접속
open http://localhost:8080/swagger-ui.html
```

### 8-3. 기존 DB 볼륨의 비밀번호 인증 실패

`FATAL: password authentication failed for user "postgres"`가 발생하면 `.env`의
`POSTGRES_PASSWORD`(Compose)와 `DB_PASSWORD`(IDE/bootRun)를 먼저 확인한다.
같은 DB를 사용하면 두 값이 같아야 한다.

두 값이 같아도 기존 볼륨의 DB 비밀번호는 다를 수 있다. `POSTGRES_PASSWORD`는 빈 데이터 디렉터리를
처음 초기화할 때만 적용되므로, `.env`를 바꾸거나 컨테이너를 재생성해도 기존 계정 비밀번호는 바뀌지 않는다.

데이터를 보존하면서 로컬 DB 비밀번호를 맞추려면 다음처럼 접속한다(기본 계정·DB 기준).

```bash
docker exec -it msa-postgres psql -U postgres -d default
```

psql에서 `\password postgres`를 실행하고 현재 `.env`에 지정한 비밀번호를 두 번 입력한 뒤
`\q`로 종료한다. 비밀번호를 명령행이나 SQL 문자열에 직접 쓰지 않는다.
이는 로컬 계정의 인증 정보 변경이며 스키마 마이그레이션은 아니다.

이후 IDE/bootRun을 다시 실행한다. 컨테이너 내부의 소켓·루프백 접속은 `trust` 규칙으로
비밀번호 검사를 생략할 수 있으므로, 내부 `SELECT 1` 성공만으로 호스트의 비밀번호 인증이 정상이라고 판단하지 않는다.

### 8-4. 요청·응답 로그 확인

`local` 프로필은 `AccessLoggingFilter`를 DEBUG로 설정하여 성공·실패 모두 `ACCESS` 로그에
`req=`(요청 본문)와 `res=`(응답 본문)를 기록한다. 같은 `[req:요청ID]`로 진입 로그·업무 로그·응답 로그를 연결한다.
GET 검색 조건은 URL 쿼리에서 확인하고, 본문이 없는 요청·응답에는 해당 항목이 붙지 않는다.
비밀번호·토큰은 마스킹하고 본문은 최대 2KB로 제한한다. 아이디 찾기 요청 본문과 파일 본문은 기록 대상에서 제외한다.

기본 프로필은 오류 본문을 기록하고, 성공 본문은 해당 로거가 DEBUG일 때 기록한다.
관리 포트의 로거 설정으로 재시작 없이 본문 로깅을 켜고 끌 수 있다.

```bash
curl -X POST http://127.0.0.1:8081/actuator/loggers/com.media.bus.common.logging.AccessLoggingFilter \
  -H 'Content-Type: application/json' -d '{"configuredLevel":"DEBUG"}'
# 본문 로깅을 끄려면 DEBUG 대신 INFO를 지정한다(오류 본문은 계속 기록).
```

### 8-5. 종료

```bash
docker-compose -f docker-compose-local.yml down
```

> 💡 `postgres_data` Volume이 매핑되어 있어 `down`만으로는 DB 데이터가 보존됩니다. 데이터까지 초기화하려면 `-v` 옵션을 추가하십시오.

---

## 9. 백엔드 ↔ 프론트엔드 협업 규칙

1. **API 변경은 PR + Swagger 갱신을 동반합니다.**
   백엔드 PR 머지 후 프론트엔드는 `/api-docs` 스펙을 재생성해 타입 동기화하세요.
2. **신규 API는 Swagger `@Operation` · `@Tag` 문서가 필수입니다.**
   누락된 명세가 발견되면 백엔드에 이슈로 알려주세요.
3. **에러 코드(`code`) 카탈로그가 필요합니다.**
   누락된 코드가 발견되면 백엔드와 함께 정의 후 본 문서에도 표를 보강합니다.
4. **민감 데이터 노출 금지.**
   로그인 정보는 HttpOnly 쿠키에만 있습니다. 비밀번호 등 민감한 값을 `localStorage`에 저장하지 않습니다.
5. **인증이 필요한 모든 요청은 `withCredentials: true`로.**
   빠뜨리면 세션 쿠키가 오가지 않아 로그인되지 않습니다.

---

## 10. 참고 문서

- 프로젝트 전체 README — [`/README.md`](../README.md)
- 모듈별 상세 — `modules/<module>/CLAUDE.md`
  - iam: [`modules/iam/CLAUDE.md`](../modules/iam/CLAUDE.md)
  - stop: [`modules/stop/CLAUDE.md`](../modules/stop/CLAUDE.md)
  - reservation: [`modules/reservation/CLAUDE.md`](../modules/reservation/CLAUDE.md)
  - app(실행 모듈·보안): [`modules/app/AGENTS.md`](../modules/app/AGENTS.md)
  - common: [`modules/common/CLAUDE.md`](../modules/common/CLAUDE.md)
- OpenAPI 스펙
  - 전체: http://localhost:8080/api-docs (local 프로필)
