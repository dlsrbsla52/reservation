# Docker Compose 단일 서버 배포 가이드

EC2 한 대에서 PostgreSQL, Valkey, Caddy와 모듈러 모놀리스 앱을 Docker Compose로 실행하고 블루그린으로 배포하는 기준이다.
(2026-11 MSA 4개 서비스 구성에서 전환했다. 배경은 `docs/modular-monolith-migration-plan.md`.)

## 구성 개요

```text
[맥]  scripts/build-and-push.sh   ARM64 빌드 → 취약점 검사 → ECR mbus-app:<커밋 해시>
[EC2] scripts/deploy.sh <태그>    쉬던 색에 띄우기 → healthy 면 Caddy 전환 → 기존 색 종료
[요청] CloudFront(VPC 원본, HTTP) → Caddy(8080) → app-blue 또는 app-green(8080)
[www 없는 주소] mbus.co.kr → Caddy(80·443) → https://www.mbus.co.kr 로 이동
```

| 컴포넌트 | 서비스명 | 외부 노출 | 용도 |
|----------|----------|-----------|------|
| Caddy 2.11.9 | `caddy` | 8080(보안 그룹이 CloudFront VPC 원본만 허용), 80·443(인터넷) | 8080: 트래픽을 받을 앱 선택, 방문자 IP 전달. 80·443: `mbus.co.kr`을 `www`로 이동 |
| App | `app-blue`, `app-green` | 없음 | 평소에는 한쪽만 뜬다. 배포할 때만 둘 다 뜬다 |
| PostgreSQL 18.3 | `database` | 없음 | 모듈별 schema를 쓰는 주 데이터베이스 |
| Valkey 8.1.6 | `valkey` | 없음 | 로그인 세션·캐시 저장소. 꺼져 있으면 앱이 시작되지 않고, 실행 중 꺼지면 로그인이 필요한 API가 503이 된다 |

Actuator는 컨테이너 안 `127.0.0.1:8081`에만 열린다. compose healthcheck가 이 포트를 쓴다. 공개 8080에서 `/actuator/**`는 404다.

## Compose 파일 역할

| 파일 | 용도 |
|------|------|
| `docker-compose.yml` | 단일 서버 운영 배포용. 서버에서 빌드하지 않고 ECR 이미지를 쓴다. 직접 실행하지 않고 `scripts/deploy.sh`·`scripts/dc`로만 다룬다. 앱마다 `mem_limit: 1g`, `-Xmx640m` |
| `docker-compose-local.yml` | 로컬 전체 스택 실행용. 운영과 같은 토폴로지지만 DB/Valkey/디버그 포트를 호스트에 노출, `local` 프로필 |

## 운영 설정과 비밀값

- 비밀값은 AWS Secrets Manager의 `bus/prod`에만 둔다. 앱은 `prod` 프로필로 직접 읽고, `scripts/deploy.sh`는 Valkey 비밀번호와 DB 계정 비밀번호만 꺼내 메모리로 넘긴다. 값 목록은 `docs/ci-cd/aws-cloudfront-deployment.md`에 있다.
- 서버에 `.env`를 두지 않는다. `docker-compose.yml`에 비밀값을 환경변수로 적지 않는다(환경변수가 Secrets Manager보다 우선해 값을 덮는다).
- 서버마다 다른 값은 `deploy/server.env`에 둔다(`deploy/server.env.example` 복사, git 제외). `CADDY_TRUSTED_PROXIES`에는 CloudFront VPC 원본이 들어오는 서브넷 CIDR을 넣는다.
- 앱의 `TRUSTED_PROXIES`는 compose가 Caddy의 고정 IP 하나로 정한다. Caddy는 방문자 IP 하나만 `X-Forwarded-For`로 넘긴다. 둘 중 하나가 틀리면 모든 방문자가 한 IP로 세어져 로그인이 막힌다.

## 메모리와 복구

- 힙 상한은 `mem_limit`과 `-Xmx`를 함께 줘야 보장된다. 제한 없이 `MaxRAMPercentage`만 주면 호스트 메모리 기준으로 잡힌다(4GB 호스트에서 60%면 약 2.4GB).
- 시작점은 `mem_limit: 1g` / `-Xmx640m`이다. 실제 상한은 실행 중인 프로세스에서 확인한다: `scripts/dc exec app-blue jcmd 1 VM.flags -all | grep MaxHeapSize`. 유휴·일반 요청·정류소 일괄 등록 중 RSS를 측정해 조정한다.
- `restart: unless-stopped`는 **프로세스가 종료됐을 때만** 재시작한다. healthcheck가 `unhealthy`여도 프로세스가 살아 있으면 재시작하지 않으므로, 응답 불능은 외부 감시(업타임 모니터 + 알림)로 대응한다.

## 서버 준비 (한 번)

```bash
docker version --format '{{.Server.Version}}'   # 25 이상(start_interval)
docker compose version                           # AL2023 docker 패키지에는 compose 플러그인이 없다. 없으면 설치한다
aws --version                                    # 최소 AMI 면 sudo dnf install -y awscli-2
python3 --version                                # deploy.sh 가 비밀값 JSON 을 읽을 때 쓴다(AL2023 기본 포함)
sudo systemctl enable --now docker
sudo usermod -aG docker ec2-user                 # sudo 없이 실행한다. 다시 로그인해야 적용된다
sudo dnf install -y tmux git
sudo ss -ltnp '( sport = :80 or sport = :443 or sport = :8080 )'   # 이 포트를 쓰는 프로세스가 없어야 한다
git clone <저장소> ~/reservation && cd ~/reservation   # 비공개 저장소면 읽기 전용 deploy key
cp deploy/server.env.example deploy/server.env   # CADDY_TRUSTED_PROXIES 에 EC2 서브넷 CIDR
```

## 첫 배포

```bash
# 맥: 커밋·push 뒤
AWS_PROFILE=mbus-prod-admin scripts/build-and-push.sh       # 마지막 줄에 태그가 나온다

# 서버 (tmux 안에서)
cd ~/reservation && git pull
scripts/deploy.sh --init <태그>   # DB·Valkey → DB 계정(bus_owner·bus_app) → app-blue → caddy
scripts/deploy.sh --status
```

**배포 뒤 확인** (재배포 없이):

```bash
S=app-blue   # --status 의 트래픽 쪽
scripts/dc logs $S 2>&1 | grep -F '][aot]' || echo "AOT 경고 없음"      # "Unable to use AOT cache" 가 보이면 캐시 미사용
scripts/dc exec $S jcmd 1 VM.info | grep 'CDS archive'                   # size 가 1억 이상이면 AOT 캐시, 약 1400만이면 JDK 기본 CDS 만
scripts/dc exec $S jcmd 1 VM.flags | tr ' ' '\n' | grep -E 'AOTCache|ExitOnOutOfMemoryError|HeapDump|UseSerialGC|MaxHeapSize'
docker inspect -f '{{json .Config.Healthcheck}}' "$(scripts/dc ps -q $S)"   # "StartInterval":1000000000
scripts/dc exec $S ls -ldn /dumps                                        # drwx------ 10001 10001
scripts/dc exec database psql -U postgres -d bus -c '\du'                # bus_owner·bus_app 이 있다
curl -s -o /dev/null -w '%{http_code}\n' -H 'X-Site: user' https://api.mbus.co.kr/api/v1/auth/me   # 401
```

방문자 IP 확인: 로그인 실패를 한 번 낸 뒤 `scripts/dc logs $S | grep 'ACCESS POST /api/v1/auth/login'`의 `ip=`가 내 공인 IP인지 본다. CloudFront·Caddy 주소가 보이면 `CADDY_TRUSTED_PROXIES`가 틀렸다.

**부하 뒤 메모리:** 정류소 일괄 등록 같은 무거운 작업 뒤 `scripts/dc exec $S cat /sys/fs/cgroup/memory.peak`. 900MB(약 943,718,400)를 넘으면 `-Xmx512m`로 내리거나 `mem_limit`을 1152m로 올린다(`-Xmx`를 바꾸면 Dockerfile 학습 줄도 같이).

## 운영 절차

| 할 일 | 명령 |
|---|---|
| 배포 | 맥 `build-and-push.sh` → 서버 `git pull` → `scripts/deploy.sh <태그>` (tmux 안에서) |
| 롤백 | `scripts/deploy.sh --rollback`. 쉬던 쪽에 남은 직전 태그로 무중단 전환. 두 번 하면 원래 버전으로 돌아온다. 그보다 이전은 `--status` 이력에서 골라 `deploy.sh <태그>` |
| 롤백이 거부될 때 | "마지막 성공 배포 뒤 DB 스키마가 바뀌었다": 실패·중단된 배포가 changeset을 적용했다. 직전 버전이 그 스키마에서 돈다는 보장이 없으므로 지금 버전을 유지하거나 고친 버전을 배포한다. 확인한 뒤에만 `FORCE_ROLLBACK=1 scripts/deploy.sh --rollback` |
| 상태 | `scripts/deploy.sh --status` |
| 그 밖의 compose | `scripts/dc ps`, `scripts/dc logs -f --tail=200 app-blue`, `scripts/dc exec …`. `up`·`restart` 등은 막혀 있다. DB·Valkey·Caddy만 다룰 때 `DC_FORCE=1 scripts/dc up -d caddy`처럼 **서비스 이름을 꼭 붙인다**(이름 없이 `up`하면 두 앱이 다 뜨고 DB 컨테이너가 다시 만들어진다) |
| Caddyfile을 바꿈 | `git pull` 뒤 바로 `scripts/dc exec caddy caddy reload --config /etc/caddy/Caddyfile`. reload 없이 두다 Caddy가 재시작되면 그때 설정 오류로 전체가 멈춘다. `deploy/server.env`를 바꿨으면 `DC_FORCE=1 scripts/dc up -d caddy`(짧게 끊긴다) |
| `docker-compose.yml`의 앱 설정만 바꿈 | `scripts/deploy.sh <지금 태그>`. 같은 이미지로 무중단 전환하며 새 설정이 반영된다. 이후 `--rollback`은 같은 태그라 거부되므로 이전 버전은 `deploy.sh <이전 태그>` |
| 배포 중 끊김 | Ctrl-C·SSH 끊김이면 스크립트가 새 쪽을 내리고 태그를 되돌린다. 재부팅·강제 종료면 다음 실행이 먼저 되돌린다(`deploy/pending`). `--status`로 확인 |
| 잠금이 남음 | "다른 배포가 진행 중이다": 정말 진행 중인 배포가 없으면 `/tmp/bus-deploy.lock`을 지운다 |
| 힙 덤프 | 아래 |

**힙 덤프:** 로그에 `Heap dump file created`가 있거나 `/dumps`에 파일이 있으면 힙 부족이 한 번 있었다. 색마다 볼륨이 다르다(`reservation_app_dumps_blue`·`_green`).

```bash
docker cp "$(scripts/dc ps -aq app-blue)":/dumps/java_pid1.hprof ~/heap-blue-$(date +%Y%m%d-%H%M).hprof   # 정지된 컨테이너에서도 된다
scripts/dc exec app-blue rm /dumps/java_pid1.hprof                                                        # 떠 있을 때
sudo rm "$(docker volume inspect -f '{{.Mountpoint}}' reservation_app_dumps_blue)/java_pid1.hprof"         # 정지돼 있을 때
```

- 지워야 그 색의 다음 덤프가 남는다(이름이 늘 `java_pid1.hprof`라 덮어쓰지 않는다).
- 덤프에는 회원 정보와 로그인 세션 ID(그 자체가 로그인 자격)가 들어 있을 수 있다. 저장소 디렉터리나 메신저·공유 드라이브에 두지 않고, 분석 뒤 서버와 PC에서 지운다.
- 덤프 없이 재시작만 늘었으면 컨테이너 메모리 초과(커널 강제 종료)다: `sudo journalctl -k | grep -iE 'oom-kill|Killed process'`.

## 로컬 실행

전체 스택:

```bash
docker compose -f docker-compose-local.yml up --build -d
docker compose -f docker-compose-local.yml up -d --build --no-deps app
```

앱을 IntelliJ나 터미널에서 직접 실행할 때는 인프라만 올린다.

```bash
docker compose -f docker-compose-local.yml up -d database valkey
./gradlew :modules:app:bootRun --args='--spring.profiles.active=local'
```

홈페이지 콘텐츠 이미지 업로드(관리자 포트폴리오·공지사항)까지 확인하려면 로컬 확인용 저장소를 함께 올린다.

```bash
docker compose -f docker-compose-local.yml up -d database valkey rustfs rustfs-init
```

> **RustFS는 로컬 확인용이다.** 운영은 AWS S3를 쓰며 `docker-compose.yml`과 앱 이미지에는 RustFS가 없다.
> 운영과 같은 코드(S3 presigned PUT → 등록 → 공개 URL)를 로컬에서 끝까지 확인하려고 두는 S3 호환 저장소다.
> MinIO는 2025-10 커뮤니티 이미지 배포 중단으로 받을 수 없어 RustFS(`rustfs/rustfs:1.0.6`)를 쓴다.
> `rustfs-init`이 버킷 `bus-content` 생성, 공개 읽기 정책, `CORS_ALLOWED_ORIGIN`(기본 `http://localhost:3000`)의 PUT CORS를 설정하고 끝난다.
> 접속 키는 `LOCAL_CONTENT_STORAGE_ACCESS_KEY`·`LOCAL_CONTENT_STORAGE_SECRET_KEY`(기본값은 로컬 전용 더미 값 `local-only-access-key`)이고 rustfs·rustfs-init·app 컨테이너와 `application-local.yml`이 같은 값을 쓴다.
> local 프로필은 운영 `CONTENT_STORAGE_*`를 읽지 않으므로, 운영 저장소 키가 `.env`에 있어도 로컬 실행이 운영 저장소에 붙지 않는다.

주요 로컬 포트:

| 서비스 | 호스트 포트 |
|--------|-------------|
| App | `8080` (Swagger UI: `/swagger-ui.html`, local 프로필만) |
| RustFS (로컬 확인용 이미지 저장소) | `9000` (S3 API), `9001` (콘솔) |
| App 디버그(JDWP) | `18080` |
| PostgreSQL | `15433` |
| Valkey | `6379` |

## 로그 확인

로그는 애플리케이션 stdout → Docker json-file 로그로만 남긴다. 모든 프로파일이 사람이 읽기 쉬운 패턴 로그를 출력한다.
로그 줄의 `[user:...]`는 인증 필터가 로그인 세션을 확인한 뒤 넣은 회원 ID다(클라이언트 헤더로는 바뀌지 않는다).

## 운영 주의사항

- 서버 보안 그룹은 8080번을 CloudFront VPC 원본 보안 그룹에만 연다. 80·443은 인터넷에 열지만 `www`로 넘기기만 한다. 22번은 열지 않고 SSM으로 접속한다. 앱 컨테이너·PostgreSQL·Valkey 포트는 호스트에 공개하지 않는다.
- `postgres_data`, `valkey_data`는 Docker named volume으로 유지된다. compose 프로젝트 이름을 바꾸면 새 빈 볼륨이 생기니 바꾸지 않는다. 볼륨을 지우는 `down -v`는 운영 서버에서 쓰지 않는다.
- 단일 서버·단일 JVM 구성은 단순하고 저렴하지만, 서버나 JVM 장애가 전체 장애로 이어진다. 운영 중요도가 올라가면 DB 백업(`docs/infra/postgres-backup-plan.md`), 볼륨 스냅샷을 마련한다.
