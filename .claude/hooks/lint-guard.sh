#!/bin/bash
# lint 가드: AI가 lint 규칙을 우회하는 변경을 사용자 승인 없이 남기지 못하게 한다.
#
# 보호 대상
#   - lint 설정: lint/**, .editorconfig, 루트 build.gradle.kts·settings.gradle.kts의 bus-lint 블록, gradle/gradle-daemon-jvm.properties
#   - 가드 자신: .claude/hooks/**, .claude/settings.json, .codex/hooks.json
#   - 예외 표시: `// 예외:` 주석과 @Suppress / @file:Suppress 를 새로 넣는 것
#
# 두 겹으로 막는다
#   1) 미리 막기(PreToolUse): 편집 도구와 셸 명령을 보고 사용자 확인(ask)을 받는다. 명령 문자열을 보는 것이라 놓칠 수 있다.
#   2) 상태 비교(Stop): 턴이 끝날 때 보호 대상의 실제 내용을 세션 시작 때와 비교한다. 어떤 방법으로 바꿨든 잡는다.
#      승인되지 않은 변경이 있으면 한 번 막고, 그래도 남으면 사용자에게 알린다.
#
# 모드 (첫 인자)
#   claude(기본)·codex : PreToolUse. Codex는 ask를 지원하지 않아 거절(deny)한다.
#   snapshot           : SessionStart. 세션 시작 상태를 기준으로 기록한다(없을 때만).
#   approved           : PostToolUse. 사용자가 확인(ask)을 승인한 변경을 기준에 반영한다.
#   verify             : Stop. 승인되지 않은 변경을 찾는다.
#   status             : 승인되지 않은 변경을 출력한다(읽기 전용).
#   accept             : 사용자 전용. 현재 상태를 승인된 것으로 기록한다. 프롬프트에서 `! .claude/hooks/lint-guard.sh accept`
#
# 근거: docs/agents/rules.md "AI 우회 방지"
set -u
mode="${1:-claude}"
script_dir="$(cd "$(dirname "$0")" && pwd)"

markers='//[[:space:]]*예외:|@(file:)?Suppress\('
guarded_keywords='bus-lint|busLint|forbiddenapis|detekt|spotless|ktlint'

case "$mode" in
  accept|status) input="{}" ;;
  *) input="$(cat)" ;;
esac

cwd="$(printf '%s' "$input" | jq -r '.cwd // empty' 2>/dev/null)"
[ -n "$cwd" ] || cwd="$(pwd)"
project_dir="${CLAUDE_PROJECT_DIR:-$(git -C "$script_dir" rev-parse --show-toplevel 2>/dev/null || printf '%s' "$cwd")}"
session="$(printf '%s' "$input" | jq -r '.session_id // "nosession"' 2>/dev/null)"
state_dir="$(git -C "$project_dir" rev-parse --absolute-git-dir 2>/dev/null || printf '%s/.git' "$project_dir")/bus-lint-guard"

# ── 상태 ────────────────────────────────────────────────────────────────

# 보호 대상 설정 파일을 "<해시>  <경로>" 한 줄씩 낸다.
config_listing() {
  cd "$project_dir" || return 0
  {
    find lint -type f -not -path '*/build/*' -not -path '*/.gradle/*' -not -path '*/.kotlin/*' 2>/dev/null
    find .claude/hooks -type f 2>/dev/null
    for f in .editorconfig .claude/settings.json .codex/hooks.json gradle/gradle-daemon-jvm.properties; do
      [ -f "$f" ] && printf '%s\n' "$f"
    done
  } | LC_ALL=C sort | while IFS= read -r f; do
    printf '%s  %s\n' "$(shasum < "$f" | cut -d' ' -f1)" "$f"
  done
  for f in build.gradle.kts settings.gradle.kts; do
    [ -f "$f" ] || continue
    printf '%s  %s (bus-lint 블록)\n' \
      "$(awk '/>>> bus-lint/{on=1} on{print} /<<< bus-lint/{on=0}' "$f" | shasum | cut -d' ' -f1)" "$f"
  done
}

# 예외 표시를 "<경로>: <그 줄>" 한 줄씩 낸다(줄 번호는 뺀다. 줄이 옮겨져도 같은 표시로 본다).
marker_listing() {
  cd "$project_dir" || return 0
  grep -rE --include='*.kt' --include='*.kts' "$markers" modules 2>/dev/null \
    | sed -E 's/^([^:]+):[[:space:]]*/\1: /' | LC_ALL=C sort -u
}

snapshot_if_absent() {
  [ -f "$state_dir/$session.config" ] && return 0
  mkdir -p "$state_dir"
  config_listing > "$state_dir/$session.config"
  marker_listing > "$state_dir/$session.markers"
}

record_current_as() {
  mkdir -p "$state_dir"
  config_listing > "$state_dir/$1.config"
  marker_listing > "$state_dir/$1.markers"
}

# 승인되지 않은 변경을 한 줄씩 낸다. 기준은 세션 시작 상태와 사용자가 accept 한 상태다.
unapproved() {
  local current_config current_markers base="$state_dir/$session" accepted="$state_dir/accepted"
  current_config="$(config_listing)"
  current_markers="$(marker_listing)"
  if [ "$current_config" != "$(cat "$base.config" 2>/dev/null)" ] \
    && [ "$current_config" != "$(cat "$accepted.config" 2>/dev/null)" ]; then
    LC_ALL=C comm -13 <(LC_ALL=C sort "$base.config" 2>/dev/null) <(printf '%s\n' "$current_config" | LC_ALL=C sort) \
      | sed -E 's/^[0-9a-f]+  /lint 설정 변경: /'
    LC_ALL=C comm -23 <(cut -d' ' -f3- "$base.config" 2>/dev/null | LC_ALL=C sort) \
                      <(printf '%s\n' "$current_config" | cut -d' ' -f3- | LC_ALL=C sort) \
      | sed 's/^/lint 설정 삭제: /'
  fi
  LC_ALL=C comm -13 <(cat "$base.markers" "$accepted.markers" 2>/dev/null | LC_ALL=C sort -u) \
                    <(printf '%s\n' "$current_markers" | LC_ALL=C sort -u) \
    | grep -v '^$' | sed 's/^/예외 주석·@Suppress 추가: /'
}

# 같은 도구 호출을 PreToolUse와 PostToolUse에서 알아보는 키
call_key() { printf '%s' "$input" | jq -cS '.tool_input // {}' | shasum | cut -d' ' -f1; }

# ── 상태 모드 ────────────────────────────────────────────────────────────

case "$mode" in
  accept)
    record_current_as accepted
    echo "lint 가드: 현재 lint 설정과 예외 표시를 승인된 상태로 기록했다."
    exit 0
    ;;
  status)
    # 세션 ID를 모르므로 사용자가 accept 한 상태만 기준으로 본다.
    session="accepted"
    [ -f "$state_dir/accepted.config" ] || { echo "lint 가드: 기록된 기준이 없다."; exit 0; }
    changes="$(unapproved)"
    [ -n "$changes" ] && printf '%s\n' "$changes" || echo "lint 가드: accept 한 뒤로 바뀐 것이 없다."
    exit 0
    ;;
  snapshot)
    snapshot_if_absent
    exit 0
    ;;
  approved)
    pending="$state_dir/$session.pending/$(call_key)"
    [ -f "$pending" ] || exit 0
    was_clean="$(cat "$pending")"
    rm -f "$pending"
    # 사용자에게 실제로 물어보는 권한 모드에서만 승인으로 본다. auto·bypass 등은 사람이 확인한 것이 아니므로 verify에 맡긴다.
    permission_mode="$(printf '%s' "$input" | jq -r '.permission_mode // "default"')"
    case "$permission_mode" in
      default|acceptEdits|plan) [ "$was_clean" = "clean" ] && record_current_as "$session" ;;
    esac
    exit 0
    ;;
  verify)
    snapshot_if_absent
    changes="$(unapproved)"
    blocked="$state_dir/$session.blocked"
    if [ -z "$changes" ]; then
      rm -f "$blocked"
      exit 0
    fi
    # 같은 변경으로는 한 번만 막는다(무한 반복 방지). 그 뒤에는 사용자에게 알리기만 한다.
    signature="$(printf '%s' "$changes" | shasum | cut -d' ' -f1)"
    already="$(cat "$blocked" 2>/dev/null)"
    printf '%s\n' "$signature" > "$blocked"
    if [ "$signature" = "$already" ] || [ "$(printf '%s' "$input" | jq -r '.stop_hook_active // false')" = "true" ]; then
      jq -n --arg m "lint 가드: 승인되지 않은 lint 설정·예외 표시 변경이 남아 있습니다. 내용을 확인하고 받아들이려면 프롬프트에서 \`! .claude/hooks/lint-guard.sh accept\` 를 실행하세요.
${changes}" '{systemMessage: $m}'
      exit 0
    fi
    jq -n --arg r "lint 가드: 사용자 승인 없이 lint 설정이나 예외 표시가 바뀌었다.
${changes}
lint 위반을 피하려고 바꾼 것이면 되돌리고 코드를 규칙에 맞게 고쳐라. 사용자가 요청한 변경이면 되돌리지 말고, 무엇을 왜 바꿨는지 보고하면서 사용자가 프롬프트에서 \`! .claude/hooks/lint-guard.sh accept\` 를 실행해 승인해 달라고 요청하라. 이 명령을 직접 실행하지 않는다." \
      '{decision: "block", reason: $r}'
    exit 0
    ;;
esac

# ── PreToolUse ──────────────────────────────────────────────────────────

agent="$mode"
tool="$(printf '%s' "$input" | jq -r '.tool_name // empty')"
snapshot_if_absent

deny() {
  jq -n --arg r "lint 가드: $1" \
    '{hookSpecificOutput: {hookEventName: "PreToolUse", permissionDecision: "deny", permissionDecisionReason: $r}}'
  exit 0
}

decide() {
  if [ "$agent" = "codex" ]; then
    deny "$1 사용자 승인이 필요한 변경이라 막았다. 직접 우회하지 말고, 꼭 필요하면 이유와 함께 사용자에게 요청하라. lint 위반이라면 코드를 규칙에 맞게 고쳐라."
  fi
  # 승인되면 PostToolUse(approved)가 이 변경을 기준에 반영한다. 이미 승인 안 된 변경이 있었다면 반영하지 않는다.
  mkdir -p "$state_dir/$session.pending"
  if [ -z "$(unapproved)" ]; then echo clean; else echo dirty; fi > "$state_dir/$session.pending/$(call_key)"
  jq -n --arg r "lint 가드: $1 규칙 위반을 고치려고 규칙·설정을 바꾸는 것이라면 거절하고, 코드를 규칙에 맞게 고치세요." \
    '{hookSpecificOutput: {hookEventName: "PreToolUse", permissionDecision: "ask", permissionDecisionReason: $r}}'
  exit 0
}

# 한 파일에 대한 변경(old·new 텍스트)을 검사한다.
check_change() {
  local path="$1" old="$2" new="$3" rel added
  rel="${path#"$project_dir"/}"
  case "$path" in
    "$state_dir"/*) deny "가드의 승인 기록($rel)은 사용자만 바꾼다." ;;
  esac
  case "$rel" in
    lint/*|.editorconfig|gradle/gradle-daemon-jvm.properties) decide "lint 설정 파일($rel)을 바꾸려 한다." ;;
    .claude/hooks/*|.claude/settings.json|.codex/hooks.json) decide "lint 가드·게이트 설정($rel)을 바꾸려 한다." ;;
  esac
  if { [ "$rel" = "build.gradle.kts" ] || [ "$rel" = "settings.gradle.kts" ]; } \
    && printf '%s\n%s' "$old" "$new" | grep -qE "$guarded_keywords"; then
    decide "루트 $rel 의 lint 설정(bus-lint 블록)을 바꾸려 한다."
  fi
  case "$rel" in
    *.kt|*.kts)
      added="$(comm -13 <(printf '%s\n' "$old" | grep -E "$markers" | sed -E 's/^[[:space:]]+//' | sort -u) \
                        <(printf '%s\n' "$new" | grep -E "$markers" | sed -E 's/^[[:space:]]+//' | sort -u))"
      [ -n "$added" ] && decide "$rel 에 예외 주석 또는 @Suppress를 새로 넣으려 한다:
$added
"
      ;;
  esac
}

abs() { case "$1" in /*) printf '%s' "$1" ;; *) printf '%s' "$cwd/$1" ;; esac; }

case "$tool" in
  Edit|Write|MultiEdit)
    f="$(printf '%s' "$input" | jq -r '.tool_input.file_path // empty')"
    new="$(printf '%s' "$input" | jq -r '[.tool_input.new_string, .tool_input.content, (.tool_input.edits // [] | map(.new_string) | join("\n"))] | map(select(. != null)) | join("\n")')"
    if [ "$tool" = "Write" ] && [ -f "$f" ]; then
      old="$(cat "$f")"
    else
      old="$(printf '%s' "$input" | jq -r '[.tool_input.old_string, (.tool_input.edits // [] | map(.old_string) | join("\n"))] | map(select(. != null)) | join("\n")')"
    fi
    check_change "$f" "$old" "$new"
    ;;
  apply_patch)
    # Codex 패치: 파일별로 '+' 줄을 새 내용, '-' 줄을 옛 내용으로 본다(문맥 줄은 양쪽에 같으니 제외해도 된다).
    patch="$(printf '%s' "$input" | jq -r '.tool_input.command // .tool_input.input // .tool_input.patch // empty | strings')"
    current="" old="" new=""
    flush() { [ -n "$current" ] && check_change "$(abs "$current")" "$old" "$new"; }
    while IFS= read -r line; do
      case "$line" in
        '*** Add File: '*|'*** Update File: '*|'*** Delete File: '*)
          flush; current="${line#*: }"; old=""; new="" ;;
        '*** Move to: '*) flush; current="${line#*: }"; old=""; new="" ;;
        '*** '*) ;;
        +*) new="$new${line#+}"$'\n' ;;
        -*) old="$old${line#-}"$'\n' ;;
      esac
    done <<< "$patch"
    flush
    ;;
  Bash)
    cmd="$(printf '%s' "$input" | jq -r '.tool_input.command // empty | if type == "array" then join(" ") else . end')"
    # 승인 기록을 직접 만들거나 지우는 명령은 누구도 대신할 수 없다.
    if printf '%s' "$cmd" | grep -qE 'lint-guard\.sh[^|;&]*[[:space:]]accept|bus-lint-guard'; then
      deny "승인 기록은 사용자만 바꾼다. 사용자에게 프롬프트에서 \`! .claude/hooks/lint-guard.sh accept\` 실행을 요청하라."
    fi
    # 보호 대상을 언급하면서 쓰기 수단이 있는 명령. 놓친 것은 Stop의 상태 비교(verify)가 잡는다.
    protected='lint/|\.editorconfig|forbidden-apis|\.claude/(hooks|settings)|\.codex/hooks|gradle-daemon-jvm'
    writers='sed -i|perl |python|ruby |node |>[^&]|tee |mv |rm |cp |ln |dd |truncate |install |patch |git (checkout|restore|apply|stash|reset)|apply_patch'
    if printf '%s' "$cmd" | grep -qE "$protected" && printf '%s' "$cmd" | grep -qE "$writers"; then
      decide "셸 명령으로 lint 설정 파일을 바꾸려 한다."
    fi
    ;;
esac
exit 0
