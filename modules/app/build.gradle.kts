plugins {
    id("org.springdoc.openapi-gradle-plugin")
}

// 실행 모듈 — 루트 subprojects 기본값(bootJar=false)을 되돌린다.
// 산출물 이름을 app.jar 로 고정해 Dockerfile 이 정확한 파일을 복사하게 한다.
tasks.named<org.springframework.boot.gradle.tasks.bundling.BootJar>("bootJar") {
    enabled = true
    archiveFileName.set("app.jar")
    // 문서 생성 전용 프로필은 실행 JAR 에 넣지 않는다. 그 프로필이 쓰는 H2 는 developmentOnly 라 bootJar 가 알아서 뺀다
    exclude("application-openapi.yml")
}
tasks.named("jar") { enabled = false }

dependencies {
    implementation(project(":modules:iam"))
    implementation(project(":modules:stop"))
    implementation(project(":modules:reservation"))
    implementation(project(":modules:content"))
    implementation(project(":modules:settlement"))
    implementation(project(":modules:campaign"))
    // 도메인 모듈의 common·auth-contract 의존은 implementation 이라 전이되지 않으므로 직접 선언한다
    implementation(project(":modules:auth-contract"))
    implementation(project(":modules:common"))
    // 로그인 세션을 Valkey 에 저장한다(Spring Session)
    implementation("org.springframework.boot:spring-boot-starter-session-data-redis")
    // 운영 비밀값을 AWS Secrets Manager 에서 읽는다(application-prod.yml). 운영이 아니면 꺼져 있다
    implementation("io.awspring.cloud:spring-cloud-aws-starter-secrets-manager:4.2.2")
    // 문서 생성(openapi 프로필)이 bootRun 클래스패스에서 쓴다
    "developmentOnly"("com.h2database:h2")
    testRuntimeOnly("com.h2database:h2")
    testImplementation(testFixtures(project(":modules:common")))
    // 세션 만료·회원별 삭제처럼 실제 Valkey 에서만 확인되는 동작을 테스트한다
    testImplementation("org.testcontainers:testcontainers-junit-jupiter")
}

// 스프링 컨텍스트를 여러 벌 띄워 둔다. 실제 DB 테스트까지 켜면 끝날 때 약 620MB가 남고 힙은 약 1GB까지 커진다(2026-12-25 측정)
tasks.named<Test>("test") {
    maxHeapSize = "2g"
    // CI는 app 테스트만 도는 서버에서 JVM 둘로 나눈다(ci.yml의 -PappTestForks). 로컬은 다른 모듈과 함께 돌아 나누면 더 느리다.
    maxParallelForks = providers.gradleProperty("appTestForks").map(String::toInt).getOrElse(1)
}

// 통합 OpenAPI 명세. 앱을 openapi 프로필(H2, 127.0.0.1:8090)로 띄운 뒤 내려받는다.
openApi {
    apiDocsUrl.set("http://127.0.0.1:8090/api-docs.yaml")
    outputDir.set(layout.buildDirectory.dir("docs/openapi"))
    outputFileName.set("openapi.yaml")
    waitTimeInSeconds.set(90)
    customBootRun {
        args.set(listOf("--spring.profiles.active=openapi"))
    }
}

tasks.named("forkedSpringBootRun") {
    dependsOn(
        ":modules:common:jar",
        ":modules:auth-contract:jar",
        ":modules:iam:jar",
        ":modules:stop:jar",
        ":modules:reservation:jar",
        ":modules:content:jar",
        ":modules:settlement:jar",
        ":modules:campaign:jar",
    )
}
