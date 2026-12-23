#!/usr/bin/env bash
# 서버용 블루그린 배포 스크립트. 저장소 루트(docker-compose.yml 이 있는 곳)를 기준으로 동작한다.
#
#   scripts/deploy.sh --init <태그>   처음 한 번: DB·Valkey 를 띄우고 DB 계정(bus_owner·bus_app)을 만든 뒤 app-blue·caddy 를 띄운다
#   scripts/deploy.sh <태그>          배포: 쉬던 쪽에 새 버전을 띄우고 healthy 가 되면 트래픽을 넘긴다
#   scripts/deploy.sh --rollback      롤백: 쉬던 쪽에 남아 있는 직전 태그로 같은 절차를 밟는다(두 번 하면 원래 버전으로 돌아온다)
#   scripts/deploy.sh --status        지금 트래픽을 받는 쪽과 태그, 최근 이력을 보여 준다
#   scripts/dc <compose 인자>         그 밖의 docker compose 명령(logs, exec, ps …). 비밀값을 넘겨 주는 것만 다르다
#
# SSH 가 끊겨도 끝까지 돌도록 tmux 안에서 실행한다. 중간에 끊기거나 Ctrl-C 를 누르면 새 쪽을 내리고 태그를 되돌린다.
# sudo 없이 실행한다(ec2-user 를 docker 그룹에 넣는다). 섞어 쓰면 상태 파일 소유자가 섞여 기록 단계에서 실패한다.
#
# 이미지: ECR <계정>.dkr.ecr.<리전>.amazonaws.com/<ECR_REPOSITORY>:<태그> 를 받아 bus-app:<태그> 로 둔다(인스턴스 역할로 로그인).
# 비밀값: Secrets Manager <SECRET_ID> 에서 compose 가 쓰는 값(REDIS_PASSWORD)과 DB 계정 비밀번호만 꺼내 이 프로세스 환경으로 넘긴다.
#         파일에 쓰지 않는다. 앱은 prod 프로필로 같은 비밀을 직접 읽는다.
#
# 설정(deploy/server.env, 비밀 아님. 환경변수가 우선): CADDY_TRUSTED_PROXIES(필수), AWS_REGION, SECRET_ID, ECR_REPOSITORY,
#   HEALTH_TIMEOUT(새 버전이 healthy 가 되기를 기다리는 초, 기본 120), KEEP_IMAGES(서버에 남길 bus-app 이미지 수, 기본 3)
# 상태 파일(git 에 넣지 않는다. 이 스크립트가 고쳐 쓴다): deploy/state.env(BLUE_TAG·GREEN_TAG), deploy/caddy/upstream.caddy(트래픽을
#   받는 쪽), deploy/history.log(배포 이력), deploy/schema.last(마지막 성공 배포 직후의 Liquibase 이력 지문), deploy/pending(전환 중 표식)
set -Eeuo pipefail
cd "$(dirname "$0")/.."

SERVER_ENV=deploy/server.env
STATE=deploy/state.env
UPSTREAM=deploy/caddy/upstream.caddy
HISTORY=deploy/history.log
SCHEMA_MARK=deploy/schema.last
PENDING=deploy/pending
LOCK=/tmp/bus-deploy.lock
DB_ACCOUNTS_SQL=docs/infra/create-db-accounts.sql
PHASE=        # init | switching : 이 단계에서 끝나면(실패·Ctrl-C·SSH 끊김) on_exit 가 되돌린다
CUR= NEXT= VAR= OLD=

log() { printf '[deploy %s] %s\n' "$(date '+%F %T')" "$*"; }
die() { log "중단: $*"; exit 1; }

# KEY=VALUE 파일에서 값 하나를 읽는다. compose 의 해석에 맞춰 값 뒤 ' #주석', 앞뒤 공백, 감싼 따옴표를 뗀다.
file_get() {
  [ -f "$1" ] || return 0
  sed -n "s/^$2=//p" "$1" | tail -1 |
    sed -e 's/[[:space:]]\{1,\}#.*$//' -e 's/^[[:space:]]*//' -e 's/[[:space:]]*$//' \
        -e 's/^"\(.*\)"$/\1/' -e "s/^'\\(.*\\)'\$/\\1/"
}
state_get() { file_get "$STATE" "$1"; }
state_set() { # 값 하나를 바꾼다(없으면 추가). GNU·BSD sed 모두 되도록 -i.bak 을 쓴다.
  touch "$STATE"
  if grep -q "^$1=" "$STATE"; then sed -i.bak "s|^$1=.*|$1=$2|" "$STATE" && rm -f "$STATE.bak"
  else [ ! -s "$STATE" ] || [ -z "$(tail -c 1 "$STATE")" ] || echo >> "$STATE"; printf '%s=%s\n' "$1" "$2" >> "$STATE"; fi
}
conf() { # 환경변수 → deploy/server.env → 기본값
  local v=${!1:-}; [ -n "$v" ] || v=$(file_get "$SERVER_ENV" "$1"); printf '%s' "${v:-$2}"
}
AWS_REGION=$(conf AWS_REGION ap-northeast-2); export AWS_REGION
SECRET_ID=$(conf SECRET_ID bus/prod)
ECR_REPOSITORY=$(conf ECR_REPOSITORY mbus-app)
HEALTH_TIMEOUT=$(conf HEALTH_TIMEOUT 120)
KEEP_IMAGES=$(conf KEEP_IMAGES 3)

load_secrets() { # bus/prod 에서 compose·DB 계정 생성에 필요한 값만 꺼낸다. 파일에 쓰지 않는다
  [ -n "${REDIS_PASSWORD:-}" ] && return 0
  local json
  json=$(aws secretsmanager get-secret-value --secret-id "$SECRET_ID" --query SecretString --output text) \
    || die "Secrets Manager $SECRET_ID 를 읽지 못했다(인스턴스 역할 권한, 리전 $AWS_REGION 확인)"
  eval "$(printf '%s' "$json" | python3 -c '
import json, shlex, sys
d = json.load(sys.stdin)
for k in ("REDIS_PASSWORD", "DB_PASSWORD", "DB_OWNER_PASSWORD"):
    print("export %s=%s" % (k, shlex.quote(str(d.get(k, "")))))')"
  [ -n "$REDIS_PASSWORD" ] || die "$SECRET_ID 에 REDIS_PASSWORD 가 없다"
}
compose() { # 상태·서버 설정을 보간에 쓴다. 저장소에 .env 가 있어도 읽지 않는다(--env-file 을 주면 기본 .env 를 읽지 않는다)
  [ -f "$SERVER_ENV" ] || die "$SERVER_ENV 가 없다(deploy/server.env.example 을 복사해 채운다)"
  touch "$STATE"
  docker compose --env-file "$SERVER_ENV" --env-file "$STATE" "$@"
}

valid_tag() { [[ $1 =~ ^[A-Za-z0-9_][A-Za-z0-9_.-]{0,127}$ ]] || die "태그 형식이 아니다: $1"; }

write_upstream() { # Caddy 가 볼 앱을 바꾼다. 임시 파일에 쓰고 이름을 바꿔, 반쯤 쓴 파일을 읽는 일이 없게 한다. 형식은 Caddyfile 과 짝이다
  printf 'to %s:8080\n' "$1" > "$UPSTREAM.tmp"
  mv "$UPSTREAM.tmp" "$UPSTREAM"
}
reload_caddy() { compose exec -T caddy caddy reload --config /etc/caddy/Caddyfile >/dev/null; }
current_color() { [ -f "$UPSTREAM" ] && grep -oE 'app-(blue|green)' "$UPSTREAM" | head -1; }

on_exit() { # 실패·중단 때 되돌리고 잠금을 푼다. ERR trap 과 달리 Ctrl-C·SSH 끊김(INT·HUP·TERM)에도 돈다
  local rc=$?
  set +e; trap '' INT HUP TERM   # 되돌리는 도중에는 다시 끊기지 않게
  case $PHASE in
    switching)
      log "실패/중단: $NEXT 를 내리고 $VAR 를 $OLD 로 되돌린다"
      if [ "$(current_color)" != "$CUR" ]; then write_upstream "$CUR"; reload_caddy; fi   # 전환 도중이었다면 기존 쪽으로
      compose stop -t 40 "$NEXT" >/dev/null 2>&1
      state_set "$VAR" "$OLD"; rm -f "$PENDING" ;;
    init)
      log "실패/중단: app-blue·caddy 를 내린다(DB·Valkey 는 둔다). 원인을 고친 뒤 --init 을 다시 한다"
      compose stop -t 40 app-blue caddy >/dev/null 2>&1
      rm -f "$UPSTREAM" ;;
  esac
  rm -rf "$LOCK"
  exit "$rc"
}
acquire_lock() { # 배포가 두 개 겹치지 않게 한다(mkdir 잠금)
  mkdir "$LOCK" 2>/dev/null || die "다른 배포가 진행 중이다. 아니라면 $LOCK 을 지운다"
  trap on_exit EXIT
  trap 'exit 130' INT; trap 'exit 129' HUP; trap 'exit 143' TERM   # 신호도 EXIT 로 모아 on_exit 가 되돌리게 한다
  load_secrets   # compose 는 ps·stop·exec 에도 REDIS_PASSWORD 를 요구한다. 아래 복구와 롤백 전 스키마 검사보다 먼저 읽는다
  recover_pending
}
recover_pending() { # 지난 배포가 전환 전에 끊겼다(재부팅·kill -9): 새 쪽을 내리고 태그를 되돌린 뒤 진행한다
  [ -f "$PENDING" ] || return 0
  local next var old; read -r next var old < "$PENDING"
  if [ "$(current_color)" = "$next" ]; then rm -f "$PENDING"; return 0; fi   # 전환은 끝났었다
  log "지난 배포가 끝나지 않았다: $next 를 내리고 $var 를 $old 로 되돌린다"
  compose stop -t 40 "$next" >/dev/null 2>&1 || true
  state_set "$var" "$old"; rm -f "$PENDING"
}

psql_db() { compose exec -T database sh -c 'psql -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" -d "$POSTGRES_DB" -tA' ; }
schema_fingerprint() { # Liquibase 적용 이력의 지문(행 수 + 마지막 적용 시각). 시각대와 무관하게 "그 뒤에 바뀌었는가"만 본다
  psql_db <<'SQL'
SELECT count(*) || ' ' || coalesce(max(dateexecuted)::text, '') FROM public.databasechangelog;
SQL
}
record_schema() {
  local fp
  if fp=$(schema_fingerprint 2>/dev/null) && [ -n "$fp" ]; then printf '%s\n' "$fp" > "$SCHEMA_MARK"
  else rm -f "$SCHEMA_MARK"; log "경고: Liquibase 이력을 읽지 못했다. 다음 롤백 때 스키마 검사를 하지 못한다"; fi
}
check_schema_for_rollback() { # 실패·중단된 배포가 changeset 을 적용했으면 롤백하지 않는다(블루그린 호환은 바로 직전 버전까지만 보장)
  local target=$1 now
  [ "${FORCE_ROLLBACK:-}" = 1 ] && { log "FORCE_ROLLBACK=1: 스키마 검사를 건너뛴다"; return 0; }
  [ -f "$SCHEMA_MARK" ] || { log "경고: 지난 배포의 스키마 기록이 없어 검사를 건너뛴다"; return 0; }
  now=$(schema_fingerprint 2>/dev/null) || { log "경고: Liquibase 이력을 읽지 못해 검사를 건너뛴다"; return 0; }
  [ "$now" = "$(cat "$SCHEMA_MARK")" ] && return 0
  die "마지막 성공 배포 뒤 DB 스키마가 바뀌었다(실패·중단된 배포가 changeset 을 적용함). $target 은 이 스키마와 호환이 보장되지 않는다. 지금 버전을 유지하거나 고친 버전을 배포한다. 확인: SELECT id, filename, dateexecuted FROM public.databasechangelog ORDER BY orderexecuted DESC LIMIT 10. 확인 뒤 강행: FORCE_ROLLBACK=1 scripts/deploy.sh --rollback"
}

ecr_registry() {
  if [ -n "${ECR_REGISTRY:-}" ]; then printf '%s' "$ECR_REGISTRY"; return; fi   # 시험용으로만 덮어쓴다
  printf '%s.dkr.ecr.%s.amazonaws.com' "$(aws sts get-caller-identity --query Account --output text)" "$AWS_REGION"
}
fetch_image() { # 서버에 없으면 ECR 에서 받아 bus-app:<태그> 로 둔다. ECR 태그는 변경 불가라 같은 태그는 항상 같은 이미지다
  local tag=$1 reg ref
  if docker image inspect "bus-app:$tag" >/dev/null 2>&1; then log "이미지 bus-app:$tag 가 이미 있다"; return; fi
  reg=$(ecr_registry) || die "ECR 주소를 정하지 못했다(인스턴스 역할 확인)"
  ref="$reg/$ECR_REPOSITORY:$tag"
  aws ecr get-login-password | docker login --username AWS --password-stdin "$reg" >/dev/null || die "ECR 로그인 실패(인스턴스 역할의 ECR 권한 확인)"
  log "ECR 에서 받는 중: $ref"
  if ! docker pull -q "$ref" >/dev/null; then docker logout "$reg" >/dev/null 2>&1 || true; die "이미지를 받지 못했다(태그가 틀렸거나 아직 올리지 않았다)"; fi
  docker logout "$reg" >/dev/null 2>&1 || true
  docker tag "$ref" "bus-app:$tag"
  docker rmi "$ref" >/dev/null   # 이름표만 지운다. 이미지는 bus-app:<태그> 로 남는다
  log "이미지 준비 완료: bus-app:$tag ($(docker image inspect -f '{{index .RepoDigests 0}}' "bus-app:$tag" 2>/dev/null | sed 's/.*@//'))"
}

wait_healthy() { # healthy 가 되면 0. 시간이 지나거나, 기동 중 죽어 재시작되면(힙 부족·마이그레이션 실패 반복) 바로 1
  local svc=$1 id deadline=$((SECONDS + HEALTH_TIMEOUT)) health state restarts start
  id=$(compose ps -q "$svc")
  [ -n "$id" ] || return 1
  start=$(docker inspect -f '{{.RestartCount}}' "$id" 2>/dev/null || echo 0)
  while :; do
    read -r health state restarts <<<"$(docker inspect -f '{{if .State.Health}}{{.State.Health.Status}}{{else}}none{{end}} {{.State.Status}} {{.RestartCount}}' "$id" 2>/dev/null || echo 'none gone 0')"
    [ "$health" = healthy ] && return 0
    if [ "$state" != running ] || [ "${restarts:-0}" -gt "$start" ]; then
      log "$svc 가 기동 중 멈췄다(상태 $state, 재시작 $((restarts - start))회)"; return 1
    fi
    [ $SECONDS -ge $deadline ] && return 1
    sleep 1
  done
}
explain_failure() { # 실패한 쪽의 마지막 로그와, Liquibase 잠금 때문이면 그 안내를 보여 준다
  compose logs --tail 30 "$1" || true
  if compose logs "$1" 2>/dev/null | grep -Eqi 'change ?log lock'; then   # 대기 "changelog lock", 실패 "change log lock" 둘 다
    log "Liquibase 잠금 때문에 멈췄다. docs/agents/db-migration.md 의 'Liquibase 잠금이 남았을 때' 절차로 잠금을 쥔 쪽을 확인한 뒤에만 푼다"
  fi
}

cleanup_images() { # 지금 쓰는 두 태그와 최근 KEEP_IMAGES 개만 남긴다(docker images 는 만든 시각의 역순으로 나온다)
  local blue green tag n=0
  blue=$(state_get BLUE_TAG); green=$(state_get GREEN_TAG)
  docker images bus-app --format '{{.Tag}}' | while read -r tag; do
    n=$((n + 1))
    [ "$tag" = "$blue" ] || [ "$tag" = "$green" ] || [ "$n" -le "$KEEP_IMAGES" ] && continue
    docker rmi "bus-app:$tag" >/dev/null 2>&1 && log "오래된 이미지 삭제: bus-app:$tag" || true
  done
}

ensure_db_accounts() { # 빈 DB 면 bus_owner·bus_app 을 만든다(앱보다 먼저). 이미 있으면 건너뛴다
  local exists
  exists=$(psql_db <<<"SELECT 1 FROM pg_roles WHERE rolname = 'bus_owner';") || die "DB 에 접속하지 못했다"
  if [ "$exists" = 1 ]; then log "DB 계정이 이미 있다(bus_owner·bus_app)"; return; fi
  [ -n "$DB_PASSWORD" ] && [ -n "$DB_OWNER_PASSWORD" ] || die "$SECRET_ID 에 DB_PASSWORD·DB_OWNER_PASSWORD 가 없다"
  [ -z "$(psql_db <<<"SELECT 1 FROM pg_namespace WHERE nspname = 'auth';")" ] \
    || die "계정은 없는데 스키마가 이미 있다(앱이 계정 분리 전에 떴던 DB). docs/infra/create-db-accounts.sql 주석대로 직접 정리한다"
  log "DB 계정을 만든다($DB_ACCOUNTS_SQL)"
  # 비밀번호는 명령 인자(ps 로 보인다)가 아니라 표준 입력 첫 두 줄로 넘긴다. 컨테이너 셸이 읽어 환경변수로 두고,
  # 나머지 입력(SQL 파일)은 psql 이 읽는다. SQL 파일은 \getenv 로 비밀번호를 읽는다. printf 는 셸 내장이라 인자가 남지 않는다
  { printf '%s\n%s\n' "$DB_OWNER_PASSWORD" "$DB_PASSWORD"; cat "$DB_ACCOUNTS_SQL"; } |
    compose exec -T database sh -c 'read -r BUS_OWNER_PASSWORD && read -r BUS_APP_PASSWORD &&
      export BUS_OWNER_PASSWORD BUS_APP_PASSWORD &&
      exec psql -v ON_ERROR_STOP=1 -q -U "$POSTGRES_USER" -d "$POSTGRES_DB"' >/dev/null \
    || die "DB 계정 생성 실패(scripts/dc logs database)"
}

init() {
  local tag=$1
  [ ! -f "$UPSTREAM" ] || die "이미 초기화됐다($UPSTREAM 있음). 배포는 --init 없이 한다"
  local running   # 아직 태그가 없으므로 조회에만 쓸 임시 값을 준다(없으면 compose 가 실패해 검사가 되지 않는다)
  running=$(BLUE_TAG=none GREEN_TAG=none compose ps -q app-blue app-green) || die "떠 있는 앱을 확인하지 못했다"
  [ -z "$running" ] || die "이미 앱이 떠 있다. 배포는 --init 없이 한다"
  fetch_image "$tag"
  state_set BLUE_TAG "$tag"; state_set GREEN_TAG "$tag"   # compose up 은 파일 전체의 :? 값을 요구하므로 먼저 쓴다
  PHASE=init
  # 빈 볼륨이면 PostgreSQL 관리자 비밀번호가 필요하다. 무작위로 만들어 이번 한 번만 넘기고 저장하지 않는다(관리는 컨테이너 안 접속으로 한다)
  POSTGRES_PASSWORD=$(head -c 32 /dev/urandom | od -An -tx1 | tr -d ' \n') \
    compose up -d --wait database valkey                   # 새 서버에는 postgres·valkey 이미지가 없으므로 받아 온다
  ensure_db_accounts
  compose up -d --no-deps --pull never app-blue
  if ! wait_healthy app-blue; then explain_failure app-blue; die "app-blue 가 healthy 가 되지 않았다(최대 ${HEALTH_TIMEOUT}초)"; fi
  write_upstream app-blue
  compose up -d caddy
  # up -d 는 컨테이너만 만들면 성공한다. 설정 오류로 Caddy 가 재시작을 반복해도 모르므로 확인한다
  sleep 2
  compose exec -T caddy caddy validate --config /etc/caddy/Caddyfile >/dev/null 2>&1 \
    || die "Caddy 가 설정을 읽지 못했다(deploy/server.env 의 CADDY_TRUSTED_PROXIES·Caddyfile 확인, scripts/dc logs caddy)"
  PHASE=
  record_schema
  printf '%s init %s app-blue\n' "$(date '+%F %T')" "$tag" >> "$HISTORY"
  log "완료: app-blue ($tag) 가 트래픽을 받는다"
}

deploy() {
  local tag=$1 kind=${2:-deploy}
  CUR=$(current_color) || die "$UPSTREAM 에서 현재 색을 읽지 못했다(--init 을 먼저 한다)"
  if [ "$CUR" = app-blue ]; then NEXT=app-green; VAR=GREEN_TAG; else NEXT=app-blue; VAR=BLUE_TAG; fi
  OLD=$(state_get "$VAR")
  log "지금 $CUR ($(state_get "$( [ "$CUR" = app-blue ] && echo BLUE_TAG || echo GREEN_TAG)")) → $NEXT 에 $tag 배포"
  fetch_image "$tag"

  PHASE=switching   # 여기부터 끝나기 전에 멈추면(실패·신호) on_exit 가 새 쪽을 내리고 태그를 되돌린다
  printf '%s %s %s\n' "$NEXT" "$VAR" "$OLD" > "$PENDING"
  state_set "$VAR" "$tag"
  compose up -d --no-deps --pull never "$NEXT"
  if ! wait_healthy "$NEXT"; then
    log "$NEXT 가 healthy 가 되지 않았다(최대 ${HEALTH_TIMEOUT}초). 마지막 로그:"
    explain_failure "$NEXT"
    exit 1
  fi
  log "$NEXT healthy → Caddy 전환"
  write_upstream "$NEXT"
  reload_caddy || die "Caddy reload 실패"
  PHASE=; rm -f "$PENDING"
  record_schema

  log "$CUR 종료 (처리 중인 요청을 마치고 내려간다, 최대 40초)"
  compose stop -t 40 "$CUR" >/dev/null
  printf '%s %s %s %s\n' "$(date '+%F %T')" "$kind" "$tag" "$NEXT" >> "$HISTORY"
  cleanup_images
  log "완료: $NEXT ($tag) 가 트래픽을 받는다. 롤백: scripts/deploy.sh --rollback"
}

rollback() {
  local cur prev now
  cur=$(current_color) || die "$UPSTREAM 이 없다(--init 을 먼저 한다)"
  if [ "$cur" = app-blue ]; then prev=$(state_get GREEN_TAG); now=$(state_get BLUE_TAG); else prev=$(state_get BLUE_TAG); now=$(state_get GREEN_TAG); fi
  [ "$prev" != "$now" ] || die "쉬던 쪽도 같은 태그($now)라 돌아갈 버전이 없다. --status 이력에서 태그를 골라 scripts/deploy.sh <태그> 로 배포한다"
  check_schema_for_rollback "$prev"
  log "롤백 대상: $prev"
  deploy "$prev" rollback
}

status() {
  local cur; cur=$(current_color) || cur="(초기화 전)"
  echo "트래픽: $cur"
  echo "BLUE_TAG=$(state_get BLUE_TAG)  GREEN_TAG=$(state_get GREEN_TAG)"
  (load_secrets; compose ps --format '{{.Service}}\t{{.Image}}\t{{.Status}}' app-blue app-green caddy) || true
  if [ -f "$HISTORY" ]; then echo "최근 배포:"; tail -5 "$HISTORY"; fi
}

[ -f "$SERVER_ENV" ] || die "$SERVER_ENV 가 없다(deploy/server.env.example 을 복사해 채운다)"

case "${1:-}" in
  --init)     [ -n "${2:-}" ] || die "사용: $0 --init <태그>"; valid_tag "$2"; acquire_lock; init "$2" ;;
  --rollback) acquire_lock; rollback ;;
  --status)   status ;;
  --dc)       shift
              case "${1:-}" in up|create|run|start|restart)   # 앱 색을 직접 바꾸면 Caddy 가 가리키는 쪽과 어긋난다
                [ "${DC_FORCE:-}" = 1 ] || die "scripts/dc $1 는 막아 두었다. 배포는 scripts/deploy.sh 로 한다(DB·Valkey·Caddy 만 다룰 때: DC_FORCE=1 scripts/dc $* )";;
              esac
              load_secrets; compose "$@" ;;
  ""|-*)      die "사용: $0 <태그> | --init <태그> | --rollback | --status" ;;
  *)          valid_tag "$1"; acquire_lock; deploy "$1" ;;
esac
