#!/bin/bash
# 위험 명령 가드: 대상을 넓게 잡아 되돌리기 어려운 Bash 명령을 막는다.
#
#   - pkill·killall     : 이름으로 찾아 종료해 다른 프로그램까지 끈다(2026-12-25에 IDE와 Docker가 꺼졌다).
#   - rm -f·-r·-rf      : 확인 없이, 또는 폴더째 지운다.
#
# 명령 자리에 있을 때만 막는다. `docker rm -f`, `git rm`, `grep pkill`은 해당하지 않는다.
# 명령 문자열만 보므로 스크립트 파일 안에서 실행하는 것은 잡지 못한다.
input="$(cat)"
cmd="$(printf '%s' "$input" | jq -r '.tool_input.command // empty | if type == "array" then join(" ") else . end')"

# 명령이 시작되는 자리: 줄 처음, 구분자 뒤, 다른 명령을 실행해 주는 명령 뒤
start='(^|[;&|({`!]|(^|[[:space:]])(then|do|else|sudo|command|exec|nohup|time|env|xargs|-exec|-execdir|-c)([[:space:]]+-[^[:space:]]+)*[[:space:]])'
lead="${start}[[:space:]]*[\"']?([A-Za-z_][A-Za-z0-9_]*=[^[:space:]]*[[:space:]]+)*\\\\?(/usr/bin/|/bin/)?"
end="([[:space:];&|)\"'\`]|\$)"

deny() {
  jq -n --arg r "위험 명령 가드: $1" \
    '{hookSpecificOutput: {hookEventName: "PreToolUse", permissionDecision: "deny", permissionDecisionReason: $r}}'
  exit 0
}

if printf '%s\n' "$cmd" | grep -qE "${lead}(pkill|killall)${end}"; then
  deny "pkill·killall은 다른 프로그램까지 종료할 수 있어 쓰지 않는다. 직접 시작해 PID를 아는 프로세스만 kill <PID>로 멈춰라. 다른 방법으로 우회하지 말고, 꼭 필요하면 사용자에게 요청하라."
fi
if printf '%s\n' "$cmd" | grep -qE "${lead}rm[[:space:]]([^;&|]*[[:space:]])?(-[A-Za-z]*[frR][A-Za-z]*|--force|--recursive)${end}"; then
  deny "rm의 -f·-r은 쓰지 않는다. 파일은 경로를 하나씩 적어 옵션 없이 rm으로 지우고, 폴더는 trash <경로>로 휴지통에 옮겨라. 다른 방법으로 우회하지 말고, 꼭 필요하면 사용자에게 요청하라."
fi
exit 0
