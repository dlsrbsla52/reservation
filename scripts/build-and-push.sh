#!/usr/bin/env bash
# 맥에서 실행한다. 지금 커밋으로 ARM64 이미지를 만들고 취약점 검사 후 ECR 에 올린다. 서버에서는 scripts/deploy.sh <태그> 로 배포한다.
#
#   AWS_PROFILE=mbus-prod-admin scripts/build-and-push.sh
#
# 태그는 커밋 해시(12자)다. ECR 태그는 변경 불가라 같은 커밋을 다시 올릴 수 없다. 보안 패치를 반영하려면 새 커밋을 만든다.
# 커밋하지 않은 변경(추적하지 않는 새 파일 포함)이 있거나 원격에 올리지 않은 커밋이면 멈춘다(어떤 코드가 배포됐는지 알 수 없게 되므로).
set -euo pipefail
cd "$(dirname "$0")/.."

: "${AWS_PROFILE:?AWS_PROFILE=<mbus-prod 계정에 ECR 푸시 권한이 있는 프로필> 을 지정한다}"
export AWS_REGION=${AWS_REGION:-ap-northeast-2}
ECR_REPOSITORY=${ECR_REPOSITORY:-mbus-app}
# 태그만으로 고정하지 않는다. Docker Hub 태그는 덮어쓸 수 있고 2026-03 에 aquasec/trivy 태그가 악성 이미지로 덮어써진 일이 있었다.
# 올릴 때는 Aqua 의 서명(cosign)을 확인하고 다이제스트를 바꾼다.
TRIVY_IMAGE=aquasec/trivy:0.77.0@sha256:6c905f47039ccead7e05e9c452b9a880e02d5a410d7eb6b70fa71fd9f7f54a36

log() { printf '[build %s] %s\n' "$(date '+%T')" "$*"; }
die() { log "중단: $*"; exit 1; }

[ -z "$(git status --porcelain)" ] || die "커밋하지 않은 변경이 있다(git status)"
TAG=$(git rev-parse --short=12 HEAD)
if [ "${ALLOW_UNPUSHED:-}" != 1 ]; then   # 로컬 시험용으로만 끈다
  git fetch -q origin
  [ -n "$(git branch -r --contains HEAD)" ] || die "원격에 올리지 않은 커밋이다. git push 뒤에 한다"
fi
if [ -n "${ECR_REGISTRY:-}" ]; then REG=$ECR_REGISTRY   # 시험용으로만 덮어쓴다
else REG="$(aws sts get-caller-identity --query Account --output text).dkr.ecr.$AWS_REGION.amazonaws.com"; fi
if aws ecr describe-images --repository-name "$ECR_REPOSITORY" --image-ids imageTag="$TAG" >/dev/null 2>&1; then
  die "이 커밋($TAG)은 이미 ECR 에 있다. 서버에서 scripts/deploy.sh $TAG 로 배포한다"
fi
OUT=$(mktemp -d)
trap 'rm -rf "$OUT"' EXIT

# --pull --no-cache: 캐시를 쓰면 새로 나온 OS·JDK 보안 패치가 빠진다
log "빌드: bus-app:$TAG"
docker build --pull --no-cache --platform linux/arm64 -t "bus-app:$TAG" .

log "취약점 검사(HIGH·CRITICAL 이 있으면 멈춘다). 검사 도구에는 Docker 소켓 대신 이미지 파일만 넘긴다"
docker save "bus-app:$TAG" -o "$OUT/app.tar"
docker run --rm -v "$OUT/app.tar:/app.tar:ro" -v bus-trivy-cache:/root/.cache/trivy "$TRIVY_IMAGE" \
  image --input /app.tar --scanners vuln --severity HIGH,CRITICAL --exit-code 1

log "ECR 에 올리는 중: $REG/$ECR_REPOSITORY:$TAG"
aws ecr get-login-password | docker login --username AWS --password-stdin "$REG" >/dev/null
docker tag "bus-app:$TAG" "$REG/$ECR_REPOSITORY:$TAG"
docker push -q "$REG/$ECR_REPOSITORY:$TAG"
docker logout "$REG" >/dev/null 2>&1 || true
docker rmi "$REG/$ECR_REPOSITORY:$TAG" >/dev/null

log "완료. 서버에서: git pull && scripts/deploy.sh $TAG"
