package com.media.bus.app.web

import org.springframework.boot.test.context.SpringBootTest

/** 앱 전체 컨텍스트를 H2·더미 비밀값으로 띄우는 테스트용 메타 어노테이션. H2에 없는 PostgreSQL 잠금 함수는 아무 일도 하지 않는 함수로 대신한다. */
@Target(AnnotationTarget.CLASS)
@Retention(AnnotationRetention.RUNTIME)
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = [
        "management.server.port=0",
        "spring.datasource.url=jdbc:h2:mem:bus-web-test;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1;" +
            "INIT=CREATE ALIAS IF NOT EXISTS pg_advisory_xact_lock FOR 'java.lang.Math.abs(long)'",
        "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.datasource.username=sa",
        "spring.datasource.password=",
        "spring.liquibase.enabled=false",
        "spring.data.redis.host=127.0.0.1",
        "spring.data.redis.port=1",
        "management.health.redis.enabled=false",
        "reservation.hold.expiry-enabled=false",
        "content.inquiry.purge-enabled=false",
        "cookie.secure=false",
        "app.session.in-memory=true",
        "cors.allowed-origin=http://localhost:3000",
        "cors.admin-allowed-origin=http://admin.localhost:3001",
        "seoul.api.key=dummy",
        "app.security.expose-api-docs=false",
        "iam.rate-limit.login-ip.count=0",
        "iam.rate-limit.login-id.count=0",
        "iam.rate-limit.password-check.count=0",
        "iam.rate-limit.register-ip.count=0",
        "iam.rate-limit.password-reset-ip.count=0",
        "iam.rate-limit.password-reset-target.count=0",
        "iam.rate-limit.password-reset-token-ip.count=0",
    ],
)
annotation class BusAppContextTest
