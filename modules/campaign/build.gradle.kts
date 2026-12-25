// 도메인 라이브러리 모듈(보고서·게첨 일정·소재). 실행은 modules/app 이 맡는다(bootJar=false, jar=true 는 루트 subprojects 기본값).
// 다른 도메인 모듈(iam/stop/reservation/content)에 의존하지 않는다 — 계약·정류장 조회는 이 모듈의 포트를 app 어댑터가 구현한다.
dependencies {
    implementation(project(":modules:common"))
    implementation(project(":modules:auth-contract"))
    testImplementation(testFixtures(project(":modules:common")))
}
