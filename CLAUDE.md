<!-- 지침 원본은 AGENTS.md(Codex·Antigravity 공유)다. 여기에는 Claude Code 전용 내용만 둔다. -->
@AGENTS.md

## Claude Code 전용

- 이 저장소의 `.claude/settings.json`에 검증 hook이 있다. hook을 우회하거나 끄지 않는다.
  - Kotlin·Gradle·lint 설정 파일을 고친 턴이 끝나면 Stop hook(`.claude/hooks/compile-gate.sh`)이 바뀐 모듈을 컴파일·테스트하고 `busLint`(forbiddenapis·ktlint)를 돌린다. 실패하면 오류와 실패한 테스트 이름이 전달되니 코드를 고치고 다시 마친다. 테스트를 지우거나 느슨하게 해서 통과시키지 않는다. `[bus:*]` 위반은 메시지의 대신 할 것과 참고 파일을 따른다.
  - lint 설정(`lint/**`·`.editorconfig`·bus-lint 블록)이나 hook 설정(`.claude/hooks/**`·`.claude/settings.json`)을 고치거나 `// 예외:` 주석·`@Suppress`를 넣으면 `.claude/hooks/lint-guard.sh`가 사용자 확인을 받는다. lint 위반을 이 방법으로 피하지 않는다.
  - 턴이 끝날 때 같은 스크립트가 보호 대상의 실제 내용을 세션 시작 때와 비교한다(셸로 고친 것도 잡는다). 승인되지 않은 변경이 있다고 막히면, 우회였다면 되돌리고, 사용자가 요청한 변경이면 무엇을 왜 바꿨는지 보고하고 사용자에게 `! .claude/hooks/lint-guard.sh accept` 실행을 요청한다. 이 명령을 직접 실행하지 않는다.
  - 구현 전에 잠근 완료 조건 테스트(`.claude/hooks/spec-lock.sh lock`)는 편집이 거절되고, 셸로 바꿔도 턴이 끝날 때 막힌다. 테스트를 고쳐 통과시키지 않고 구현을 고친다. 테스트가 틀렸으면 이유를 보고하고 사용자에게 `! .claude/hooks/spec-lock.sh unlock <파일>` 실행을 요청한다. 이 명령을 직접 실행하지 않는다.
  - `psql` 등으로 DDL을 직접 실행하면 PreToolUse hook(`.claude/hooks/ddl-guard.sh`)이 막는다. 스키마 변경은 Liquibase changelog로 한다.
  - `pkill`·`killall`과 `rm`의 `-f`·`-r`은 PreToolUse hook(`.claude/hooks/danger-guard.sh`)이 막는다. 프로세스는 직접 시작해 PID를 아는 것만 `kill <PID>`로 멈추고, 파일은 경로를 적어 `rm`으로, 폴더는 `trash`로 지운다.
- 컴파일 게이트를 일시적으로 꺼야 하면 사용자가 `CLAUDE_SKIP_COMPILE_GATE=1`로 Claude Code를 시작하거나 `/hooks`에서 비활성화한다.
