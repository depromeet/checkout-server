plugins {
    id("org.springframework.boot")
}

dependencies {
    implementation(project(":core"))

    // 구현 모듈과 워커는 실행할 때만 담는다. api 코드에서 infra·worker 의 클래스를 직접 쓰면 컴파일되지 않는다.
    runtimeOnly(project(":infra"))
    runtimeOnly(project(":worker"))

    implementation("org.springframework.boot:spring-boot-starter-webmvc")
    implementation("tools.jackson.module:jackson-module-kotlin")
    implementation("org.springframework.boot:spring-boot-starter-validation")
    implementation("org.springframework.boot:spring-boot-starter-actuator")
    // 앱 지표(DB 커넥션 풀 · JVM 힙)를 /actuator/prometheus 로 낸다. 운영(application-prod.yml)과 개발 서버(Compose 환경변수)에서만 열고 서버 안 Alloy 가 읽는다(docs/deployment.md 7절).
    runtimeOnly("io.micrometer:micrometer-registry-prometheus")
    // 운영 트레이싱(docs/deployment.md 7절). 끄고 켜는 설정은 application.yml 의 management.tracing 이다.
    implementation("org.springframework.boot:spring-boot-starter-opentelemetry")
    // 트레이스의 DB 쿼리 구간. DataSource 를 감싸며, jdbc.datasource-proxy.enabled 로 따로 끈다.
    runtimeOnly(libs.datasource.micrometer.spring.boot)
    // 쿼리 구간을 OpenTelemetry 표준 속성(db.*)으로 남기고, 쿼리 문장 속 값을 지운다. 없으면 쿼리 문장이 그대로 남는다.
    runtimeOnly(libs.datasource.micrometer.opentelemetry)
    implementation(libs.springdoc.webmvc.ui)
    // 요청의 액세스 토큰(JWT) 검증. 검증에 쓰는 JwtDecoder 빈은 infra(security/jwt)가 만든다.
    implementation("org.springframework.boot:spring-boot-starter-security-oauth2-resource-server")

    // 가짜 구현과 도메인 객체를 만드는 함수, 테스트용 PostgreSQL 컨테이너 설정을 가져온다.
    testImplementation(testFixtures(project(":core")))
    testImplementation(testFixtures(project(":infra")))
    testImplementation(libs.archunit)
    // 컨트롤러·보안 설정만 띄우는 테스트(@WebMvcTest)
    testImplementation("org.springframework.boot:spring-boot-starter-webmvc-test")
    testImplementation("org.springframework.boot:spring-boot-starter-security-oauth2-resource-server-test")
    // 트레이싱 설정 테스트: 실제로 만들어진 구간을 메모리에 모아 본다.
    testImplementation("org.springframework.boot:spring-boot-starter-opentelemetry-test")
    testImplementation("io.opentelemetry:opentelemetry-sdk-testing")
}

// 실행 가능한 jar 하나만 만든다.
tasks.named<Jar>("jar") {
    enabled = false
}
