plugins {
    `java-library`
    `java-test-fixtures`
}

// bootJar/jar 활성화 여부는 루트 build.gradle.kts subprojects 블록에서 일괄 설정
// (라이브러리 모듈: bootJar=false, jar=true)

val exposedVersion = rootProject.extra["exposedVersion"] as String

dependencies {
    api("org.springframework.boot:spring-boot-starter-web")
    // 제거: spring-boot-starter-data-jpa → Exposed ORM으로 대체
    api("org.springframework.boot:spring-boot-starter-validation")
    api("org.springframework.boot:spring-boot-starter-security")
    // spring-aop는 spring-boot-starter-web이 전이적으로 포함. AspectJ 위빙 런타임만 명시 선언
    api("org.aspectj:aspectjweaver")

    // OpenAPI (Swagger) — springdoc 3.x: Spring Boot 4 / Spring Framework 7 지원
    api("org.springdoc:springdoc-openapi-starter-webmvc-ui:3.2.0")

    // Exposed ORM — JPA/QueryDSL 대체
    // exposed-spring-boot4-starter: Spring Boot 4.x + SpringTransactionManager 자동구성 포함
    api("org.jetbrains.exposed:exposed-spring-boot4-starter:$exposedVersion")
    api("org.jetbrains.exposed:exposed-core:$exposedVersion")
    api("org.jetbrains.exposed:exposed-dao:$exposedVersion")
    api("org.jetbrains.exposed:exposed-jdbc:$exposedVersion")
    // java.time.* 타입 지원 (OffsetDateTime, LocalDate 등)
    api("org.jetbrains.exposed:exposed-java-time:$exposedVersion")

    // 제거: querydsl-jpa, querydsl-core, querydsl-collections, querydsl-apt
    // 제거: annotationProcessor (Lombok, QueryDSL APT)

    // AWS SDK BOM 관리. app 의 spring-cloud-aws 가 쓰는 버전과 맞춘다(다르면 SDK 모듈 버전이 섞인다)
    api(platform("software.amazon.awssdk:bom:2.57.0"))
    api("software.amazon.awssdk:s3")

    // Resilience4j — Spring Boot 4 전용 artifact
    api("io.github.resilience4j:resilience4j-spring-boot4:2.4.0")

    testRuntimeOnly("com.h2database:h2")
    // jsonb 등 PostgreSQL 전용 타입을 코드(`PGobject`)에서 직접 다뤄야 하므로 컴파일 클래스패스에도 노출한다.
    // `api`로 두어 common을 소비하는 모든 모듈(iam, reservation 등)이 추가 선언 없이 PG JDBC 심볼을 사용할 수 있다.
    api("org.postgresql:postgresql")

    // Liquibase — 각 모듈 DB 마이그레이션 (Spring Boot 4.x는 starter 필수: auto-config이 spring-boot-liquibase 모듈에 분리됨)
    api("org.springframework.boot:spring-boot-starter-liquibase")

    // Logging: Log4j2 + LMAX Disruptor 락프리 비동기 로깅
    // Virtual Thread 핀닝(pinning) 방지
    api("org.springframework.boot:spring-boot-starter-log4j2")
    api("com.lmax:disruptor:4.0.0")

    // 호출 제한(`common.ratelimit`)이 쓰는 Redis 타입. Redis를 쓰지 않는 모듈에 클라이언트를 넘기지 않으려고 컴파일에만 둔다.
    // 이 제한기를 쓰는 모듈은 자기 build 파일에 Redis 스타터를 선언한다
    compileOnly("org.springframework.boot:spring-boot-starter-data-redis")
    testImplementation("org.springframework.boot:spring-boot-starter-data-redis")

    // 헬스체크와 런타임 로그 레벨 제어용 Actuator
    api("org.springframework.boot:spring-boot-starter-actuator")

    // 테스트 도우미(src/testFixtures). common 의 api 의존성은 플러그인이 자동으로 넘겨준다.
    // 쓰는 모듈은 testImplementation(testFixtures(project(":modules:common")))로 받는다. main 이나 실행 jar 에는 들어가지 않는다
    testFixturesImplementation("org.junit.jupiter:junit-jupiter-api")
}
