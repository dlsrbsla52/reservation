#!/bin/bash
# 컴파일·lint·테스트 게이트
#   baseline: SessionStart에서 세션 시작 커밋과 그때의 작업 트리 상태를 기록한다.
#   record: PostToolUse(Edit|Write)에서 바뀐 Kotlin·Gradle·lint 설정 파일 경로를 세션별로 기록한다.
#   check : Stop에서 기록된 파일과, 세션 시작 뒤 git 기준으로 바뀐 파일(셸·다른 도구로 고친 것 포함)이 속한 모듈만 컴파일·테스트하고 busLint(루트 build.gradle.kts의 lint 묶음)를 돌린다. 실패하면 decision:block으로 오류를 돌려줘
#           Claude가 고치고 다시 마치게 한다. 공유 모듈(common, auth-contract), 루트 빌드 스크립트, lint 설정이
#           바뀌면 전체 모듈을 검사한다. 검사 도구 목록은 busLint가 정하므로 도구를 늘려도 이 파일은 그대로 둔다.
#           테스트는 바뀐 모듈 것만 돈다. 도메인 모듈만 바뀌면 app 테스트(아키텍처·어댑터)는 돌지 않으므로 CI와 수동 검증이 맡는다.
#           바뀌지 않은 모듈의 테스트 결과는 Gradle 빌드 캐시에서 가져온다.
# Claude Code(.claude/settings.json)와 Codex(.codex/hooks.json)가 같이 쓴다. 입력 형식 차이는 아래에서 흡수한다.
#   Claude: tool_input.file_path / Codex: apply_patch의 tool_input.command(패치 텍스트) 안 "*** Update File: <경로>"
# 끄기: CLAUDE_SKIP_COMPILE_GATE=1 로 에이전트를 시작하거나 /hooks에서 비활성화한다.
set -u
mode="${1:-}"
input="$(cat)"
[ "${CLAUDE_SKIP_COMPILE_GATE:-0}" = "1" ] && exit 0

cwd="$(printf '%s' "$input" | jq -r '.cwd // empty')"
[ -n "$cwd" ] || cwd="$(pwd)"
project_dir="${CLAUDE_PROJECT_DIR:-$(git -C "$cwd" rev-parse --show-toplevel 2>/dev/null || printf '%s' "$cwd")}"
session_id="$(printf '%s' "$input" | jq -r '.session_id // "nosession"')"

# 편집된 파일의 절대 경로를 한 줄씩 낸다(Claude Edit·Write, Codex apply_patch 모두).
edited_files() {
  printf '%s' "$input" | jq -r '.tool_input.file_path // .tool_response.filePath // empty'
  printf '%s' "$input" | jq -r '.tool_input.command // .tool_input.input // .tool_input.patch // empty | strings' \
    | sed -nE 's/^\*\*\* (Add File|Update File|Delete File|Move to): (.+)$/\2/p' \
    | while IFS= read -r p; do case "$p" in /*) printf '%s\n' "$p" ;; *) printf '%s\n' "$cwd/$p" ;; esac; done
}
state_dir="${TMPDIR:-/tmp}/claude-compile-gate"
mkdir -p "$state_dir"
touched="$state_dir/${session_id}.touched"
fails="$state_dir/${session_id}.fails"
base="$state_dir/${session_id}.base"
lastok="$state_dir/${session_id}.lastok"

# 세션 시작 커밋 뒤로 바뀐 검사 대상 파일(커밋한 것, 작업 트리, 새 파일)을 저장소 상대 경로로 낸다.
# Edit·Write 기록에 없는 변경(셸, MCP 편집 도구)도 여기서 잡힌다.
changed_since_base() {
  local from
  from="$(cat "$base" 2>/dev/null)"
  [ -n "$from" ] || from=HEAD
  {
    git -C "$project_dir" diff --name-only "$from" -- 2>/dev/null
    git -C "$project_dir" ls-files --others --exclude-standard 2>/dev/null
  } | grep -E '(\.kts?$|^lint/|^\.editorconfig$)' | grep -vE '(^|/)build/' | LC_ALL=C sort -u
}

# 위 파일들의 현재 내용 서명. 마지막으로 통과한 뒤 바뀐 것이 없으면 다시 검사하지 않는다.
signature() {
  changed_since_base | while IFS= read -r f; do
    if [ -f "$project_dir/$f" ]; then shasum "$project_dir/$f"; else printf 'deleted %s\n' "$f"; fi
  done | shasum | cut -d' ' -f1
}

# 실패한 테스트의 클래스·이름·메시지를 테스트 결과 XML에서 뽑는다(gradle -q 출력에는 테스트 이름이 없다).
failed_tests() {
  grep -lE '<(failure|error) ' "$project_dir"/modules/*/build/test-results/test/*.xml 2>/dev/null | head -10 | while IFS= read -r f; do
    awk '
      /<testcase /{ tc = $0 }
      /<(failure|error) /{
        n = ""; c = ""; m = ""
        if (match(tc, /name="[^"]*"/)) n = substr(tc, RSTART + 6, RLENGTH - 7)
        if (match(tc, /classname="[^"]*"/)) c = substr(tc, RSTART + 11, RLENGTH - 12)
        if (match($0, /message="[^"]*"/)) m = substr($0, RSTART + 9, RLENGTH - 10)
        print "테스트 실패: " c " > " n ": " substr(m, 1, 300)
      }' "$f"
  done | sed -e 's/&#10;/ /g' -e 's/&quot;/"/g' -e 's/&lt;/</g' -e 's/&gt;/>/g' -e 's/&amp;/\&/g' | head -20
}

case "$mode" in
  baseline)
    [ -f "$base" ] && exit 0
    git -C "$project_dir" rev-parse HEAD > "$base" 2>/dev/null
    signature > "$lastok"
    exit 0
    ;;
  record)
    edited_files | while IFS= read -r f; do
      case "$f" in
        "$project_dir"/*.kt|"$project_dir"/*.kts|"$project_dir"/lint/*|"$project_dir"/.editorconfig) printf '%s\n' "$f" >> "$touched" ;;
      esac
    done
    exit 0
    ;;
  check)
    sig="$(signature)"
    [ ! -s "$touched" ] && [ "$sig" = "$(cat "$lastok" 2>/dev/null)" ] && exit 0
    targets="$( { cat "$touched" 2>/dev/null; changed_since_base | sed "s#^#$project_dir/#"; } | sort -u)"
    if [ -z "$targets" ]; then
      printf '%s\n' "$sig" > "$lastok"
      exit 0
    fi
    tasks=""
    full=0
    while IFS= read -r f; do
      rel="${f#"$project_dir"/}"
      case "$rel" in
        modules/common/*|modules/auth-contract/*) full=1 ;;
        modules/*/*) m="${rel#modules/}"; tasks="$tasks :modules:${m%%/*}:test :modules:${m%%/*}:busLint" ;;
        *) full=1 ;;
      esac
    done <<< "$targets"
    [ "$full" = "1" ] && tasks="test busLint"
    tasks="$(printf '%s\n' $tasks | sort -u | tr '\n' ' ')"

    cd "$project_dir" || exit 0
    out="$(./gradlew $tasks -q --console=plain 2>&1)"
    if [ $? -eq 0 ]; then
      rm -f "$touched" "$fails"
      printf '%s\n' "$sig" > "$lastok"
      exit 0
    fi

    # 같은 게이트가 3번 연속 실패하면 더 막지 않고 사용자에게 넘긴다(무한 반복 방지)
    n=$(( $(cat "$fails" 2>/dev/null || echo 0) + 1 ))
    echo "$n" > "$fails"
    if [ "$n" -ge 3 ]; then
      rm -f "$fails"
      jq -n --arg m "컴파일·lint·테스트 게이트: ${tasks}검사가 3회 연속 실패해 더 막지 않습니다. 직접 확인해 주세요." '{systemMessage: $m}'
      exit 0
    fi
    errors="$(printf '%s\n' "$out" | grep -E '^e: |error:|What went wrong|^> |^Forbidden |^  in |^[^ ]+\.kts?:[0-9]+:[0-9]+: |\[bus:| FAILED$|^    [A-Za-z0-9_.$]+(Exception|Error)|^        at .*Test\.kt:[0-9]+' | head -60)"
    [ -z "$errors" ] && errors="$(printf '%s\n' "$out" | tail -40)"
    tests="$(failed_tests)"
    [ -n "$tests" ] && errors="${tests}
${errors}"
    jq -n --arg r "컴파일·lint·테스트 게이트 실패 (${tasks% }). 아래 오류를 고친 뒤 다시 마치세요. 테스트 실패는 테스트를 지우거나 느슨하게 하지 말고 원인을 고친다. [bus:*] 위반은 메시지의 '대신 할 것'과 참고 파일을 따르고, 규칙·설정 파일을 고쳐 통과시키지 않는다:
${errors}" '{decision: "block", reason: $r}'
    exit 0
    ;;
esac
exit 0
