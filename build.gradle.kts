import org.jetbrains.kotlin.gradle.dsl.KotlinJvmProjectExtension
import org.springframework.boot.gradle.plugin.SpringBootPlugin

plugins {
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.spring) apply false
    alias(libs.plugins.kotlin.jpa) apply false
    alias(libs.plugins.spring.boot) apply false
    // 루트에도 적용한다. git 커밋 훅 설치 태스크가 루트 프로젝트에만 생긴다.
    alias(libs.plugins.ktlint)
}

// git 훅을 로컬에서 처음 빌드할 때 설치한다. CI 와 .git 이 없는 곳(Docker 빌드 등)에서는 설치하지 않는다.
//   - pre-commit: 스테이지된 Kotlin 파일을 자동으로 포맷한다 (ktlint 플러그인 제공)
//   - commit-msg: 커밋 메시지 규칙을 검사하고 브랜치의 이슈 번호를 붙인다 (scripts/git-hooks/commit-msg)
//   - pre-push: 문서 검사(scripts/check-docs.sh)를 돌린다 (scripts/git-hooks/pre-push)
// 루트에서 Spring Boot BOM 을 읽을 수 있게 JVM 속성 규칙만 등록한다(checkBomOverrides). 소스 · 빌드 태스크는 생기지 않는다.
apply(plugin = "jvm-ecosystem")

val installGitHook = rootProject.file(".git").isDirectory && System.getenv("CI") == null

val installRepoGitHooks by tasks.registering(Copy::class) {
    from("scripts/git-hooks")
    into(".git/hooks")
    filePermissions { unix("rwxr-xr-x") }
}

// CI 의 테스트 선택(scripts/ci/select-tests.sh)이 읽는 모듈 목록.
// 한 줄에 모듈 하나씩 "<Gradle 경로> <디렉터리> <의존하는 모듈들(쉼표로 구분)>"을 출력한다. 예: ":api api :core,:infra,:worker"
// 의존은 설정 종류(implementation, runtimeOnly, testFixtures(project(..)) 등)를 구분하지 않고 모두 모은다.
// 모든 모듈의 설정을 읽은 뒤에 모은다. 그 전에 모으면 의존이 비어 의존하는 모듈을 놓친다.
val ciModuleLines = mutableListOf<String>()
gradle.projectsEvaluated {
    ciModuleLines += subprojects.map { module ->
        val dependsOn = module.configurations
            .flatMap { it.dependencies.withType<ProjectDependency>() }
            .map { it.path }
            .filter { it != module.path }
            .toSortedSet()
        val dir = module.projectDir.relativeTo(rootDir).invariantSeparatorsPath
        "${module.path} $dir ${dependsOn.joinToString(",")}".trimEnd()
    }
}
tasks.register("ciModules") {
    group = "ci"
    description = "CI 테스트 선택이 읽는 모듈과 모듈 간 의존을 출력한다"
    doLast { ciModuleLines.forEach(::println) }
}

// Spring Boot BOM 이 정한 버전을 덮어쓰는 라이브러리와 그 이유(docs/ci.md 8장 "BOM이 정하는 라이브러리"). 지금은 없다.
// 예: libs.tomcat.embed.core to "CVE-...: Spring Boot BOM 의 Tomcat 11.0.27"
// subprojects 안에서는 libs 를 읽을 수 없어 여기서 꺼낸다.
val bomOverrides = emptyList<Pair<Provider<MinimalExternalModuleDependency>, String>>()

// Spring Boot BOM 이 덮어쓴 버전 이상을 쓰게 되면 실패한다. 덮어쓴 줄을 지울 때를 사람이 기억하지 않아도 되게 한다.
// Spring Boot 를 올리는 Dependabot PR 이 이 검사에서 실패하면, 그 PR 에서 toml 줄, bomOverrides 항목, dependabot.yml 의 ignore 를 지운다.
val checkBomOverrides = tasks.register("checkBomOverrides") {
    group = "verification"
    description = "Spring Boot BOM 이 덮어쓴 라이브러리를 따라잡았으면 실패한다"
    val overrides = bomOverrides.map { (dependency, _) ->
        dependency.get().module.toString() to
            dependency.get().version.orEmpty()
    }
    // 덮어쓴 라이브러리를 BOM 만으로 받았을 때의 버전을 구한다.
    val bomOnly = configurations.detachedConfiguration(
        dependencies.platform(SpringBootPlugin.BOM_COORDINATES),
        *overrides.map { dependencies.create(it.first) }.toTypedArray(),
    )
    bomOnly.attributes { attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage.JAVA_RUNTIME)) }
    doLast {
        val bomVersions = bomOnly.resolvedConfiguration.resolvedArtifacts
            .associate { "${it.moduleVersion.id.group}:${it.moduleVersion.id.name}" to it.moduleVersion.id.version }
        val caughtUp = overrides.mapNotNull { (module, overridden) ->
            val bom = bomVersions.getValue(module)
            val line = "$module: Spring Boot BOM $bom, 덮어쓴 버전 $overridden"
            logger.lifecycle(line)
            line.takeIf { compareVersions(bom, overridden) >= 0 }
        }
        if (caughtUp.isNotEmpty()) {
            throw GradleException(
                (
                    listOf(
                        "Spring Boot BOM 이 덮어쓴 버전을 따라잡았다. gradle/libs.versions.toml 의 줄, build.gradle.kts 의 bomOverrides 항목, .github/dependabot.yml 의 ignore 를 지운다.",
                    ) +
                        caughtUp
                    ).joinToString("\n"),
            )
        }
    }
}

// "11.0.30" 같은 버전을 점으로 나눠 숫자로 비교한다. 숫자가 아닌 꼬리(-M1 등)는 무시한다.
fun compareVersions(a: String, b: String): Int {
    val left = a.split('.').map { it.takeWhile(Char::isDigit).toIntOrNull() ?: 0 }
    val right = b.split('.').map { it.takeWhile(Char::isDigit).toIntOrNull() ?: 0 }
    for (i in 0 until maxOf(left.size, right.size)) {
        val diff = left.getOrElse(i) { 0 } - right.getOrElse(i) { 0 }
        if (diff != 0) return diff
    }
    return 0
}

// 모든 모듈에 공통으로 적용하는 설정. 모듈별 의존성은 각 모듈의 build.gradle.kts 에 둔다.
subprojects {
    group = "com.depromeet.checkout"
    version = "0.0.1-SNAPSHOT"

    apply(plugin = "org.jetbrains.kotlin.jvm")
    apply(plugin = "org.jetbrains.kotlin.plugin.spring")
    // 포맷 검사. ./gradlew check(build) 에 포함되고, ./gradlew ktlintFormat 으로 자동 수정한다.
    apply(plugin = "org.jlleitschuh.gradle.ktlint")

    extensions.configure<KotlinJvmProjectExtension> {
        jvmToolchain(25)
        compilerOptions {
            freeCompilerArgs.addAll(
                "-Xjsr305=strict",
                "-Xannotation-default-target=param-property",
            )
        }
    }

    dependencies {
        // 라이브러리 버전은 Spring Boot BOM 이 정한다. 모듈에서는 버전 없이 선언한다.
        "implementation"(platform(SpringBootPlugin.BOM_COORDINATES))
        "implementation"("org.jetbrains.kotlin:kotlin-reflect")

        // BOM 이 정한 버전에 고친 버전이 있는 취약점이 있을 때, Spring Boot 가 따라잡을 때까지 그 라이브러리만 올린다.
        // 따라잡으면 checkBomOverrides 가 실패해 지울 때를 알린다(docs/ci.md 8장 "BOM이 정하는 라이브러리").
        constraints {
            bomOverrides.forEach { (dependency, reason) ->
                "implementation"(dependency) { because(reason) }
            }
        }

        "testImplementation"("org.springframework.boot:spring-boot-starter-test")
        "testImplementation"("org.jetbrains.kotlin:kotlin-test-junit5")
        "testRuntimeOnly"("org.junit.platform:junit-platform-launcher")
    }

    if (installGitHook) {
        tasks.matching { it.name == "compileKotlin" }.configureEach {
            dependsOn(rootProject.tasks.named("addKtlintFormatGitPreCommitHook"))
            dependsOn(installRepoGitHooks)
        }
    }

    tasks.withType<Test>().configureEach {
        useJUnitPlatform()
    }

    tasks.named("check") { dependsOn(checkBomOverrides) }

    // jar 에 파일 수정 시각을 넣지 않고 항목 순서를 고정한다. 그래야 같은 코드로 다시 빌드한 jar 가 바이트 단위로 같다.
    // CI 는 실행 jar 와 Dockerfile, .dockerignore 의 sha256 이 이전과 같으면 서버 이미지를 새로 만들지 않는다(.github/workflows/ci.yml).
    // 이 성질이 깨지면 코드가 그대로여도 빌드할 때마다 새 이미지가 생긴다. Gradle 9 의 기본값과 같지만 여기에 기대는 곳이 있어 명시한다.
    tasks.withType<AbstractArchiveTask>().configureEach {
        isPreserveFileTimestamps = false
        isReproducibleFileOrder = true
    }
}
