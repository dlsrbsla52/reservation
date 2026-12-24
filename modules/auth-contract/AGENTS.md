# AGENTS.md — auth-contract

<!-- 이 모듈 지침의 원본. CLAUDE.md는 @AGENTS.md로 가져오고 GEMINI.md는 심볼릭 링크다. -->

`modules/auth-contract`는 인증 계약을 정의하는 공유 라이브러리 모듈이다.
다른 모듈(app, iam, stop, reservation, settlement, campaign)이 이 모듈에 의존하여 인증된 회원 정보와 인가 규칙을 공유한다.
로그인 세션을 만들고 확인하는 일은 여기 두지 않는다(`iam`의 `LoginSessionService`, `app`의 인증 필터).

## 주요 클래스

- **`MemberPrincipal`** — 인증된 회원 정보 data class (`id`, `memberType`, `emailVerified`, `permissions`, `site`, `passwordChangeRequired`, `passwordRevision`). `passwordRevision`은 비밀번호가 바뀔 때마다 새로 만들며, 세션 값이 DB와 다르면 로그인을 끊는다. 아이디·이메일은 세션 저장소에 남기지 않으려고 담지 않는다. 필요하면 `id`로 DB에서 조회한다
- **`LoginSite`** — 로그인한 사이트(`USER`·`ADMIN`)와 `X-Site` 헤더 값. 관리자·파트너 계정 ⇔ 관리자 사이트 규칙은 `accepts(memberType)`
- **`MemberType`** — 회원 유형 enum (`MEMBER`, `BUSINESS`, `ADMIN_USER`, `ADMIN_MASTER`, `ADMIN_DEVELOPER`, `PARTNER`). `PARTNER`는 관리자 사이트에 로그인하지만 관리자가 아니다(`isAdmin`은 false)
- **`MemberPrincipal.TRUSTED_HEADERS`** — 예전 gateway 신뢰 헤더 6개. 지금은 `app` 인증 필터가 모든 요청에서 **제거하는 목록**으로만 쓴다
- **`AuthorizeHandlerInterceptor`** — `@Authorize` 어노테이션 기반 카테고리/권한 검증. 관리자 전용 규칙은 URL과 무관하게 관리자 사이트 로그인을 요구한다(`requiresAdminSite`). 메서드와 클래스 중 어느 규칙을 적용할지는 `effectiveAuthorize`가 정하고, `app` 아키텍처 테스트도 같은 함수를 쓴다
- **`CurrentMemberArgumentResolver`** — `@CurrentMember` 어노테이션으로 컨트롤러 파라미터에 `MemberPrincipal` 주입

## 검증

```bash
./gradlew :modules:auth-contract:test
./gradlew :modules:auth-contract:build
```
