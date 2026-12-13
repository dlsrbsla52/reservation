---
name: add-port
description: 한 모듈이 다른 모듈의 기능을 부를 때 쓰는 포트·어댑터를 추가하는 순서. "모듈 간 호출", "포트 추가", "어댑터 추가", iam·reservation 등이 다른 모듈의 데이터를 읽거나 바꿔야 할 때 사용.
---

# 모듈 간 호출 추가 (포트 → 어댑터)

도메인 모듈끼리는 Gradle 의존이 없다(`ModuleBoundaryTest`). 소비 모듈이 포트를 정의하고 `app`이 구현한다. HTTP internal API는 만들지 않는다.

## 순서

1. **제공 모듈 진입점** — 부를 Service·Facade 메서드를 정한다. 없으면 만든다. 입력 검증은 여기에 둔다. Facade가 있으면 Facade를 부른다.
2. **포트** — 소비 모듈의 `port/`에 인터페이스 메서드와 DTO(`port/dto/...`)를 더한다. 제공 모듈의 타입을 import하지 않는다. enum은 문자열로, 메서드마다 한 줄 KDoc으로 없을 때·형식이 다를 때의 동작을 적는다.
   - 본보기: `modules/iam/.../port/StopAdminPort.kt`, `modules/reservation/.../reservation/port/StopLookupPort.kt`
3. **어댑터** — `modules/app/.../adapter/`의 해당 어댑터에 구현한다. 포트 하나에 어댑터는 하나다(`BusApplicationContextTest`).
   - 호출은 `callProvider { }`로 감싼다.
   - 소비자가 넘긴 문자열 코드는 `parseCode`/`parseOptionalCode`로 enum으로 바꾼다. `fromName`의 null을 필터로 그대로 넘기면 전체 조회가 된다.
   - DTO는 필드별로 명시해서 옮기고 enum은 `.name`으로 옮긴다.
   - Repository·Entity·Table을 받지 않고 `@Transactional`을 붙이지 않는다.
   - 본보기: `ReservationStopLookupAdapter.kt`(작은 것), `IamStopAdminAdapter.kt`(코드 변환 포함), `ProviderCalls.kt`
4. **어댑터 테스트** — `modules/app/src/test/.../adapter/*AdapterTest.kt`에 더한다. 제공 Service는 `mockk<...>()`로 만들고 필요한 호출만 스텁한다.
   - 필드가 빠지지 않고 옮겨지는지, 기본값이 있는 필드가 유지되는지
   - 잘못된 코드 문자열이 400(`CommonResult.VALIDATION_FAIL`)이 되는지
   - 제공 모듈의 4xx는 그대로, 5xx는 500 `00100`이 되는지
5. **소비 쪽 사용** — 소비 모듈의 Service·Facade에 포트를 생성자로 주입한다. 소비 모듈 테스트에서는 포트를 MockK나 익명 Stub으로 둔다.

## 주의

- 다른 모듈 스키마의 테이블을 조인하지 않는다. 여러 건이 필요하면 포트에 묶음 조회(`getXxxByIds`)를 두고 빈 입력은 어댑터에서 바로 빈 목록을 돌려준다.

## 검증

```bash
./gradlew ktlintFormat
./gradlew :modules:<소비 모듈>:test :modules:<제공 모듈>:test :modules:app:test :modules:app:bootJar
```
