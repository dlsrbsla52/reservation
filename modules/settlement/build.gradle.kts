// 도메인 라이브러리 모듈(판매자 수수료 월 정산). 실행은 modules/app 이 맡는다.
// 다른 도메인 모듈에 의존하지 않는다 — 판매 목록·요율은 이 모듈이 정의한 포트를 app 어댑터가 구현한다.
dependencies {
    implementation(project(":modules:common"))
    implementation(project(":modules:auth-contract"))
    testImplementation(testFixtures(project(":modules:common")))
    testRuntimeOnly("com.h2database:h2")
}
