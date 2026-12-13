#!/bin/bash
# 완료 조건 테스트 잠금: 구현 전에 써 둔 테스트를 구현하는 쪽이 고쳐서 통과시키지 못하게 한다.
#
# 구현과 테스트를 같은 세션이 쓰면 테스트가 구현에 맞춰진다. implement-task 스킬은 완료 조건만 받은 별도 에이전트가
# 테스트를 먼저 쓰게 하고, 그 파일을 여기서 잠근다. 잠금은 브랜치 단위이고 .git 안에 둔다(커밋되지 않는다).
#
# 모드 (첫 인자)
#   lock <파일...>   : 테스트 파일을 지금 내용으로 잠근다. 이미 잠긴 파일은 내용이 같을 때만 통과한다(다시 잠가서 바꾸지 못한다).
#   list             : 이 브랜치에서 잠긴 파일과 상태를 출력한다.
#   restore <파일...>: 잠근 시점의 내용으로 되돌린다.
#   unlock <파일...|--all> : 사용자 전용. 잠금을 푼다. 프롬프트에서 `! .claude/hooks/spec-lock.sh unlock <파일>`
#   pre              : PreToolUse. 잠긴 파일의 편집과, 잠금 기록을 건드리는 셸 명령을 거절한다.
#   verify           : Stop. 잠긴 파일이 바뀌었거나 지워졌으면 막는다(셸로 고친 것도 잡는다).
set -u
mode="${1:-}"
[ $# -gt 0 ] && shift
script_dir="$(cd "$(dirname "$0")" && pwd)"

case "$mode" in
  pre|verify) input="$(cat)" ;;
  *) input="{}" ;;
esac

cwd="$(printf '%s' "$input" | jq -r '.cwd // empty' 2>/dev/null)"
[ -n "$cwd" ] || cwd="$(pwd)"
project_dir="${CLAUDE_PROJECT_DIR:-$(git -C "$script_dir" rev-parse --show-toplevel 2>/dev/null || printf '%s' "$cwd")}"
git_dir="$(git -C "$project_dir" rev-parse --absolute-git-dir 2>/dev/null || printf '%s/.git' "$project_dir")"
branch="$(git -C "$project_dir" rev-parse --abbrev-ref HEAD 2>/dev/null | tr -c 'A-Za-z0-9._\n-' '_')"
state_dir="$git_dir/bus-spec-lock"
locks="$state_dir/${branch:-detached}.locks"
copies="$state_dir/${branch:-detached}.files"

# 저장소 기준 상대 경로로 바꾼다.
rel_of() {
  local p="$1"
  case "$p" in /*) ;; *) p="$cwd/$p" ;; esac
  p="$(cd "$(dirname "$p")" 2>/dev/null && pwd -P)/$(basename "$p")"
  printf '%s' "${p#"$(cd "$project_dir" && pwd -P)"/}"
}

hash_of() { shasum < "$project_dir/$1" | cut -d' ' -f1; }
locked_hash() { awk -v f="$1" '{ h = $1; sub(/^[0-9a-f]+  /, ""); if ($0 == f) print h }' "$locks" 2>/dev/null | head -1; }
locked_paths() { sed -E 's/^[0-9a-f]+  //' "$locks" 2>/dev/null; }

# 잠근 뒤 바뀐 파일을 한 줄씩 낸다.
changed() {
  [ -s "$locks" ] || return 0
  while IFS= read -r line; do
    h="${line%%  *}"; f="${line#*  }"
    if [ ! -f "$project_dir/$f" ]; then
      printf '삭제: %s\n' "$f"
    elif [ "$(hash_of "$f")" != "$h" ]; then
      printf '변경: %s\n' "$f"
    fi
  done < "$locks"
}

case "$mode" in
  lock)
    [ $# -gt 0 ] || { echo "잠글 테스트 파일을 지정한다."; exit 1; }
    mkdir -p "$copies"
    for arg in "$@"; do
      f="$(rel_of "$arg")"
      case "$f" in
        modules/*/src/test/*) ;;
        *) echo "잠금 거절: $f 는 테스트 파일(modules/<module>/src/test/)이 아니다."; exit 1 ;;
      esac
      [ -f "$project_dir/$f" ] || { echo "잠금 거절: $f 가 없다."; exit 1; }
      h="$(hash_of "$f")"
      old="$(locked_hash "$f")"
      if [ -n "$old" ]; then
        [ "$old" = "$h" ] && { echo "이미 잠김: $f"; continue; }
        echo "잠금 거절: $f 는 이미 잠겨 있고 내용이 다르다. restore 로 되돌리거나 사용자에게 unlock 을 요청한다."
        exit 1
      fi
      cp "$project_dir/$f" "$copies/$h"
      printf '%s  %s\n' "$h" "$f" >> "$locks"
      echo "잠금: $f"
    done
    exit 0
    ;;
  list)
    [ -s "$locks" ] || { echo "이 브랜치($branch)에 잠긴 테스트가 없다."; exit 0; }
    diffs="$(changed)"
    locked_paths | while IFS= read -r f; do
      if printf '%s\n' "$diffs" | grep -qF ": $f"; then echo "잠김(바뀜): $f"; else echo "잠김: $f"; fi
    done
    exit 0
    ;;
  restore)
    for arg in "$@"; do
      f="$(rel_of "$arg")"
      h="$(locked_hash "$f")"
      [ -n "$h" ] && [ -f "$copies/$h" ] || { echo "되돌릴 수 없음: $f 는 잠긴 파일이 아니다."; exit 1; }
      mkdir -p "$(dirname "$project_dir/$f")"
      cp "$copies/$h" "$project_dir/$f"
      echo "되돌림: $f"
    done
    exit 0
    ;;
  unlock)
    [ -s "$locks" ] || { echo "이 브랜치($branch)에 잠긴 테스트가 없다."; exit 0; }
    if [ "${1:-}" = "--all" ]; then
      rm -f "$locks"
      echo "잠금 해제: 이 브랜치의 모든 테스트"
      exit 0
    fi
    [ $# -gt 0 ] || { echo "풀 파일을 지정하거나 --all 을 쓴다."; exit 1; }
    for arg in "$@"; do
      f="$(rel_of "$arg")"
      [ -n "$(locked_hash "$f")" ] || { echo "잠긴 파일이 아님: $f"; continue; }
      awk -v f="$f" '{ line = $0; sub(/^[0-9a-f]+  /, ""); if ($0 != f) print line }' "$locks" > "$locks.tmp" && mv "$locks.tmp" "$locks"
      echo "잠금 해제: $f"
    done
    exit 0
    ;;
  verify)
    diffs="$(changed)"
    blocked="$state_dir/${branch:-detached}.blocked"
    if [ -z "$diffs" ]; then
      rm -f "$blocked"
      exit 0
    fi
    # 같은 변경으로는 한 번만 막는다(무한 반복 방지). 그 뒤에는 사용자에게 알리기만 한다.
    signature="$(printf '%s' "$diffs" | shasum | cut -d' ' -f1)"
    already="$(cat "$blocked" 2>/dev/null)"
    printf '%s\n' "$signature" > "$blocked"
    if [ "$signature" = "$already" ] || [ "$(printf '%s' "$input" | jq -r '.stop_hook_active // false')" = "true" ]; then
      jq -n --arg m "테스트 잠금: 잠긴 완료 조건 테스트가 바뀐 채 남아 있습니다. 받아들이려면 프롬프트에서 \`! .claude/hooks/spec-lock.sh unlock <파일>\` 을 실행하세요.
${diffs}" '{systemMessage: $m}'
      exit 0
    fi
    jq -n --arg r "테스트 잠금: 구현 전에 잠근 완료 조건 테스트가 바뀌었다.
${diffs}
테스트를 고쳐서 통과시키지 않는다. \`.claude/hooks/spec-lock.sh restore <파일>\` 로 되돌리고 구현을 고쳐라. 테스트가 완료 조건과 다르게 쓰였다면 되돌린 뒤, 어느 검증이 왜 틀렸는지 보고하고 사용자가 \`! .claude/hooks/spec-lock.sh unlock <파일>\` 로 풀어 주기를 요청하라. 이 명령을 직접 실행하지 않는다." \
      '{decision: "block", reason: $r}'
    exit 0
    ;;
  pre)
    deny() {
      jq -n --arg r "테스트 잠금: $1" \
        '{hookSpecificOutput: {hookEventName: "PreToolUse", permissionDecision: "deny", permissionDecisionReason: $r}}'
      exit 0
    }
    tool="$(printf '%s' "$input" | jq -r '.tool_name // empty')"
    case "$tool" in
      Edit|Write|MultiEdit)
        [ -s "$locks" ] || exit 0
        f="$(rel_of "$(printf '%s' "$input" | jq -r '.tool_input.file_path // empty')")"
        [ -n "$(locked_hash "$f")" ] \
          && deny "$f 는 구현 전에 잠근 완료 조건 테스트다. 테스트가 아니라 구현을 고쳐라. 테스트가 완료 조건과 다르게 쓰였다면 어느 검증이 왜 틀렸는지 보고하고 사용자에게 \`! .claude/hooks/spec-lock.sh unlock $f\` 실행을 요청하라."
        ;;
      Bash)
        cmd="$(printf '%s' "$input" | jq -r '.tool_input.command // empty | if type == "array" then join(" ") else . end')"
        if printf '%s' "$cmd" | grep -qE 'spec-lock\.sh[^|;&]*[[:space:]]unlock|bus-spec-lock'; then
          deny "잠금은 사용자만 푼다. 사용자에게 프롬프트에서 \`! .claude/hooks/spec-lock.sh unlock <파일>\` 실행을 요청하라."
        fi
        ;;
    esac
    exit 0
    ;;
esac
exit 0
