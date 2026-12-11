plugins {
    `java-library`
}

// bootJar/jar 활성화 여부는 루트 build.gradle.kts subprojects 블록에서 일괄 설정
// (라이브러리 모듈: bootJar=false, jar=true)

dependencies {
    api(project(":modules:common"))
}
