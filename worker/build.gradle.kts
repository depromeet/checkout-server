// 요청 스레드 밖에서 도는 진입점. 작업 큐를 받는 워커, 정해진 시각에 도는 스케줄러, 채팅 답변 실행기를 둔다.
// 실행 모듈이 아니다. api 의 실행 파일(이미지)에 포함된다. 서버에서는 같은 이미지를 역할 플래그로 나눠
// worker 컨테이너에서만 받기 루프 · 예약 작업이 돈다(docs/architecture.md 4장).
dependencies {
    implementation(project(":core"))

    implementation("org.springframework:spring-context")
    implementation("org.slf4j:slf4j-api")
    // 작업 처리 구간(job.process)을 남기고, 채팅 답변 스레드에 질문 요청의 관측 문맥을 넘긴다.
    implementation("io.micrometer:micrometer-observation")
    implementation("io.micrometer:context-propagation")

    // core 의 가짜 저장소·큐로 서비스를 조립해 테스트한다.
    testImplementation(testFixtures(project(":core")))
}
