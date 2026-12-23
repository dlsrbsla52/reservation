-- 운영 DB 계정을 나눈다. 앱을 처음 띄우기 전, 빈 DB에서 DB 관리자 계정으로 한 번만 실행한다.
-- 단일 서버 운영에서는 scripts/deploy.sh --init 이 대신 실행한다.
-- 이미 이 스크립트를 실행한 DB에 모듈 스키마가 늘면 스크립트 전체를 다시 돌리지 않는다(CREATE ROLE에서 멈춘다).
-- 새 모듈을 배포하기 전에 그 스키마의 CREATE SCHEMA·GRANT USAGE·ALTER DEFAULT PRIVILEGES 세 줄만 DB 관리자 계정으로 따로 실행한다.
-- 배포가 먼저 돼 Liquibase가 스키마·테이블을 만들었으면 CREATE SCHEMA는 빼고, 이미 있는 테이블은
-- GRANT SELECT, INSERT, UPDATE, DELETE ON ALL TABLES IN SCHEMA <스키마> TO bus_app 으로 따로 준다.
--
--   bus_owner : 테이블을 만드는 계정. 앱이 시작할 때 Liquibase만 쓴다
--   bus_app   : 앱이 평소에 쓰는 계정. 데이터만 읽고 쓴다. 감사 로그는 고치거나 지울 수 없다
--
-- 앱이 뚫려 DB 비밀번호가 새도 테이블을 지우거나 감사 로그를 조작하지 못하게 하려는 것이다.
--
-- 실행 (비밀번호는 환경변수로 넘겨 명령 기록에 남지 않게 한다. 값은 Secrets Manager 의 bus/prod 와 같아야 한다):
--   read -rs BUS_OWNER_PASSWORD && export BUS_OWNER_PASSWORD
--   read -rs BUS_APP_PASSWORD && export BUS_APP_PASSWORD
--   psql -h <호스트> -U <DB 관리자> -d <DB 이름> -f create-db-accounts.sql

\set ON_ERROR_STOP on
\getenv owner_password BUS_OWNER_PASSWORD
\getenv app_password BUS_APP_PASSWORD

BEGIN;

CREATE ROLE bus_owner LOGIN PASSWORD :'owner_password';
CREATE ROLE bus_app LOGIN PASSWORD :'app_password';

-- Aurora 처럼 관리자가 슈퍼유저가 아니면, 소유자로 지정할 계정의 구성원이어야 아래 명령을 실행할 수 있다
GRANT bus_owner TO CURRENT_USER;

ALTER DATABASE :"DBNAME" OWNER TO bus_owner;

-- 스키마를 미리 만들어야 "앞으로 만들 테이블"의 권한을 스키마마다 다르게 정할 수 있다
CREATE SCHEMA auth AUTHORIZATION bus_owner;
CREATE SCHEMA audit AUTHORIZATION bus_owner;
CREATE SCHEMA stop AUTHORIZATION bus_owner;
CREATE SCHEMA reservation AUTHORIZATION bus_owner;
CREATE SCHEMA content AUTHORIZATION bus_owner;
CREATE SCHEMA settlement AUTHORIZATION bus_owner;

GRANT USAGE ON SCHEMA auth, audit, stop, reservation, content, settlement TO bus_app;

-- bus_owner(Liquibase)가 앞으로 만들 테이블에 자동으로 적용된다
ALTER DEFAULT PRIVILEGES FOR ROLE bus_owner IN SCHEMA auth, stop, reservation, content, settlement
    GRANT SELECT, INSERT, UPDATE, DELETE ON TABLES TO bus_app;
ALTER DEFAULT PRIVILEGES FOR ROLE bus_owner IN SCHEMA audit
    GRANT SELECT, INSERT ON TABLES TO bus_app;

COMMIT;
