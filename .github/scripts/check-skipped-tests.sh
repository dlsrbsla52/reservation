#!/usr/bin/env bash
# 테스트가 조용히 건너뛰어지면 실패한다. ./gradlew check 뒤에 실행한다. CI는 나눠 돌린 결과를 모아 실행한다(.github/workflows/ci.yml).
#
#   bash .github/scripts/check-skipped-tests.sh
#
# 1. 건너뛴 테스트가 있으면 실패한다(아래 허용 목록 제외).
# 2. *IT.kt 파일마다 한 건 이상 돌린 결과가 있어야 한다. 파일이 아예 돌지 않은 경우를 잡는다.
set -euo pipefail
cd "$(dirname "$0")/../.."

# S3 호환 저장소, 저장소에 없는 원본 파일, 실제 외부 API가 필요해 CI에서 켜지 않는 테스트
ALLOWED=" CampaignStorageRustFsIT GradeTableRegionMatchTest SeoulBusApiClientTest "

failed=0
fail() { echo "::error::$*"; failed=1; }
attribute() { sed -n "s/^<testsuite .* $2=\"\([0-9]*\)\".*/\1/p" "$1"; }
class_of() { local name=${1##*/}; name=${name#TEST-}; name=${name%.xml}; name=${name##*.}; echo "${name%%\$*}"; }

results=$(find modules -path '*/build/test-results/test/TEST-*.xml' | sort)
[ -n "$results" ] || { echo "::error::테스트 결과가 없다. ./gradlew check 를 먼저 실행한다"; exit 1; }

ran=" "
while IFS= read -r file; do
  class=$(class_of "$file")
  tests=$(attribute "$file" tests)
  skipped=$(attribute "$file" skipped)
  if [ -z "$tests" ] || [ -z "$skipped" ]; then fail "결과 파일을 읽지 못했다: $file"; continue; fi
  if [ "$tests" -gt "$skipped" ]; then ran="$ran$class "; fi
  if [ "$skipped" -gt 0 ] && [[ $ALLOWED != *" $class "* ]]; then fail "$class: ${tests}건 중 ${skipped}건을 건너뛰었다"; fi
done <<< "$results"

count=0
while IFS= read -r file; do
  class=$(basename "$file" .kt)
  if [[ $ALLOWED == *" $class "* ]]; then continue; fi
  count=$((count + 1))
  if [[ $ran != *" $class "* ]]; then fail "$class: 돌린 테스트가 없다"; fi
done < <(find modules -path '*/src/test/*IT.kt' | sort)

[ "$failed" -eq 0 ] || exit 1
echo "실제 서버를 쓰는 테스트 클래스 ${count}개가 모두 돌았고, 허용 목록 밖에서 건너뛴 테스트가 없다"
