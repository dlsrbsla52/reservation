---
name: add-api
description: 새 HTTP API(엔드포인트)를 이 저장소 규칙에 맞게 추가하는 순서. "API 추가", "엔드포인트 추가", "관리자 API 만들어줘", 새 Controller·핸들러를 만들 때 사용.
---

# 새 API 추가

먼저 대상 모듈의 `AGENTS.md`를 읽는다. 본보기는 지역 조회 한 줄기다.

| 층 | 본보기 |
|---|---|
| 서비스(제공 모듈) | `modules/stop/.../region/service/RegionService.kt` |
| 결과 코드 | `modules/stop/.../result/StopResult.kt` |
| 포트(소비 모듈) | `modules/iam/.../port/StopAdminPort.kt` |
| 어댑터 | `modules/app/.../adapter/IamStopAdminAdapter.kt` |
| 관리자 Facade·Controller | `modules/iam/.../admin/facade/AdminRegionFacade.kt`, `admin/controller/AdminRegionController.kt` |
| 테스트 | `modules/stop/src/test/.../region/RegionServiceTest.kt`, `modules/app/src/test/.../adapter/IamStopAdminAdapterTest.kt` |

## 1. 어디에 둘지 정한다

- **관리자 화면이 쓰는 기능**은 경로가 `/api/v1/admin/**`이고 Controller는 `iam`의 `admin/controller`에 둔다. 다른 모듈의 기능이면 iam 포트 → app 어댑터로 넘긴다(`add-port` 스킬). 도메인 모듈에 관리자용 공개 API를 따로 만들지 않는다.
- **사용자·공개 기능**은 그 도메인 모듈의 Controller에 둔다.
- 새 URL prefix면 `ApiPathPolicy.ROUTED_PREFIXES`에, 로그인 없이 부르는 API면 `PUBLIC_ENDPOINTS`에 `"METHOD /정확한/경로"`로 넣는다. 빠뜨리면 404나 401이다.

## 2. 안쪽부터 만든다

1. **결과 코드** — 실패 경우마다 모듈 Result enum에 코드를 더한다(마지막 번호 다음, 접두사: stop `S`, content `W`, settlement `P`, campaign `G`, 나머지는 각 enum 확인). 4xx는 `BusinessException(XxxResult.Y)`, 5xx는 `ServiceException(XxxResult.Y)`.
2. **Service** — 입력 검증을 여기(공개 진입점)에 둔다. `@Transactional`은 public 함수에, 조회는 `readOnly = true`. 응답은 Entity가 아니라 DTO로 돌려준다.
3. **DTO** — 요청 DTO의 생략 가능한 Boolean·List는 nullable로 둔다(`RequestBodyDeserializationTest`). 대문자로 시작하는 약어 프로퍼티(`xCrd`)는 `@get:JsonProperty`로 이름을 고정한다.
4. **Controller** — `ApiResponse<T>`를 돌려준다. `@Authorize`(관리자 핸들러는 필수), `@Operation`, 회원 정보는 `@CurrentMember MemberPrincipal`. try-catch를 쓰지 않는다.

## 3. 테스트

- Service 테스트: MockK(`relaxed` 금지), 메서드 이름은 백틱 한국어 문장, `@DisplayName`은 클래스에만. 정상 한 건과 결과 코드별 실패를 확인한다.
- 포트를 건드렸으면 `*AdapterTest`에 필드 변환과 오류 변환을 더한다.
- 인가·경로가 걸린 API는 app의 `WebSurfaceArchitectureTest`·`BusApplicationContextTest`가 같이 확인한다.

## 4. 마무리

```bash
./gradlew ktlintFormat
./gradlew :modules:<바꾼 모듈>:test :modules:app:test :modules:app:bootJar
```

- `HTTP/<module>/*.http`에 요청 예제를 추가한다(비밀번호는 `{{password}}`).
- 실제 응답은 `run-app` 스킬로 확인한다.
- 모듈 `AGENTS.md`에 적을 규칙이 생겼으면 그 파일에, 배경과 영향 범위는 작업 보고에 쓴다.
