---
name: run-app
description: 앱을 로컬(local 프로필)로 띄우고 관리자 로그인 뒤 API를 curl로 호출해 실제 응답을 확인한다. "앱 띄워서 확인", "실제로 호출해 봐", "응답 확인", API 변경을 테스트가 아니라 실행으로 검증할 때 사용.
---

# 앱 실행과 API 확인

## 1. 인프라

```bash
docker ps --format '{{.Names}} {{.Status}}'          # msa-postgres, msa-valkey 가 healthy 여야 한다
docker compose -f docker-compose-local.yml up -d database valkey   # 없을 때만
```

Valkey가 없으면 앱이 시작되지 않는다. 이미지 업로드를 볼 때만 `rustfs`도 올린다.

## 2. 실행

```bash
./gradlew :modules:app:bootRun --args='--spring.profiles.active=local'   # 백그라운드로 실행
```

- 로그에 `Started BusApplicationKt`가 나오면 준비됐다(보통 10초 안쪽).
- 8080이 이미 쓰이고 있으면 사용자가 IDE에서 띄운 것이다. 그 프로세스를 끄지 말고 그대로 호출한다. 코드 변경을 반영해야 하면 사용자에게 재시작을 요청한다.
- 헬스체크는 관리 포트다: `curl -s localhost:8081/actuator/health`. 8080의 `/actuator`는 404가 정상이다.
- 시작할 때 Liquibase가 새 changelog를 로컬 DB에 적용한다.

## 3. 로그인

비밀번호는 `HTTP/env/http-client.private.env.json`의 `.local.password`, 계정은 `HTTP/iam/HttpAuthController.http`의 `loginId`다. 비밀번호와 쿠키 값은 출력하지 않는다(세션 ID가 곧 로그인 자격이다). 쿠키 파일은 저장소 밖 임시 디렉터리에 둔다.

```bash
B=http://localhost:8080
JAR=<임시 디렉터리>/jar-admin
PW=$(jq -r '.local.password' HTTP/env/http-client.private.env.json)
jq -n --arg id "<loginId>" --arg p "$PW" '{loginId:$id,password:$p}' |
  curl -s -o /dev/null -w '%{http_code}\n' -c "$JAR" \
    -H 'X-Site: admin' -H 'Content-Type: application/json' -d @- "$B/api/v1/auth/admin/login"
```

- 로컬 계정은 관리자 유형이라 `X-Site: user` 로그인(`/api/v1/auth/login`)은 403 `A0019`다. 사용자 사이트 API를 확인하려면 일반 회원 계정이 따로 필요하다(회원가입 + 이메일 인증). 없으면 사용자에게 알린다.
- zsh에서는 변수 이름으로 `path`를 쓰지 않는다(`PATH`와 묶여 있어 명령을 못 찾게 된다).

## 4. 호출

```bash
curl -s -b "$JAR" -H 'X-Site: admin' "$B/api/v1/admin/regions?level=SIDO" | jq '{code, message, count: (.data|length)}'
curl -s "$B/api/v1/content/notice?size=1" | jq .code          # 공개 API는 헤더·쿠키가 필요 없다
```

| 응답 | 뜻 |
|---|---|
| 403 `A0032` | `X-Site` 헤더가 없다 |
| 401 `A0031` | 로그인 세션이 없다(쿠키 파일, 사이트 불일치 확인) |
| 404 | `ApiPathPolicy.ROUTED_PREFIXES`에 없는 경로다 |

쓰기 API를 호출하면 로컬 DB가 바뀐다. 만든 데이터는 확인 뒤 지우고, 지우지 못한 것은 보고한다.

## 5. 마무리

자신이 띄운 bootRun만 종료하고, 확인한 요청과 응답 코드를 보고한다. 새 API라면 `HTTP/<module>/*.http`에 예제를 추가한다.
