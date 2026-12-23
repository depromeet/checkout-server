package com.depromeet.checkout.architecture

import com.tngtech.archunit.core.domain.JavaClass
import com.tngtech.archunit.core.domain.JavaClasses
import com.tngtech.archunit.core.importer.ClassFileImporter
import com.tngtech.archunit.core.importer.ImportOption
import com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes
import com.tngtech.archunit.lang.syntax.ArchRuleDefinition.methods
import com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses
import org.junit.jupiter.api.Test
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Service
import org.springframework.web.bind.annotation.RestController
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * 모듈 안의 구조 규칙을 검사한다. 모듈 사이의 의존 방향은 Gradle 설정이 컴파일 단계에서 막으므로 여기서 다루지 않는다.
 * 규칙은 .claude/rules/architecture.md, 검사 목록은 docs/architecture.md 6장에 있다.
 */
class ArchitectureTest {
    @Test
    fun `core 의 서비스가 아닌 클래스는 Spring 에 의존하지 않는다`() {
        noClasses().that().resideInAPackage(CORE)
            .and().haveSimpleNameNotEndingWith("Service")
            .should().dependOnClassesThat().resideInAPackage("org.springframework..")
            .because("도메인 모델과 경계 인터페이스는 프레임워크 없이 만들고 테스트할 수 있어야 한다")
            .check(productionClasses)
    }

    @Test
    fun `core 의 서비스는 @Service 로 등록한다`() {
        classes().that().resideInAPackage(CORE)
            .and().haveSimpleNameEndingWith("Service")
            .and().areNotInterfaces()
            .should().beAnnotatedWith(Service::class.java)
            .check(productionClasses)
    }

    @Test
    fun `JPA 엔티티는 infra 의 storage 패키지에 두고 이름을 JpaEntity 로 끝낸다`() {
        classes().that().areAnnotatedWith("jakarta.persistence.Entity")
            .should().resideInAPackage(STORAGE)
            .andShould().haveSimpleNameEndingWith("JpaEntity")
            .because("도메인 모델(Item)과 JPA 엔티티(ItemJpaEntity)를 이름으로 구분한다")
            .check(productionClasses)
    }

    @Test
    fun `컨트롤러는 api 의 web 패키지에 두고 이름을 Controller 로 끝낸다`() {
        classes().that().areAnnotatedWith(RestController::class.java)
            .should().resideInAPackage(API_WEB)
            .andShould().haveSimpleNameEndingWith("Controller")
            .check(productionClasses)
    }

    @Test
    fun `예약 작업은 worker 에 둔다`() {
        methods().that().areAnnotatedWith(Scheduled::class.java)
            .should().beDeclaredInClassesThat().resideInAPackage(WORKER)
            .because("요청 없이 도는 진입점을 한 모듈에 모아, 나중에 따로 배포할 수 있게 한다")
            .check(productionClasses)
    }

    @Test
    fun `core 의 기능은 허용한 방향으로만 서로를 참조한다`() {
        val references = productionClasses.flatMap { from ->
            from.directDependenciesFromSelf.mapNotNull { dependency ->
                val feature = featureOf(from) ?: return@mapNotNull null
                val target = featureOf(dependency.targetClass)?.takeIf { it != feature } ?: return@mapNotNull null
                FeatureReference(feature, simpleNameOf(from), target, simpleNameOf(dependency.targetClass))
            }
        }.toSet()

        assertEquals(
            ALLOWED_FEATURES.keys,
            productionClasses.mapNotNull(::featureOf).toSet(),
            "core 에 기능 패키지를 더하거나 빼면 ALLOWED_FEATURES 도 고친다",
        )
        assertEquals(
            KNOWN_EXCEPTIONS,
            references.filter { it.target !in ALLOWED_FEATURES.getValue(it.feature) }.toSet(),
            "허용하지 않은 참조는 없애고, 없어진 예외는 KNOWN_EXCEPTIONS 에서 지운다",
        )
    }

    @Test
    fun `core 의 기능 사이에 허용한 방향은 서로 돌지 않는다`() {
        var left = ALLOWED_FEATURES
        while (left.isNotEmpty()) {
            val free = left.filterValues { targets -> targets.none { it in left } }.keys
            assertTrue(free.isNotEmpty(), "서로 도는 기능: ${left.keys}")
            left = left - free
        }
    }

    @Test
    fun `정리 작업을 수행하는 패키지는 core 의 다른 곳에서 참조하지 않는다`() {
        assertTrue(
            productionClasses.any { it.packageName == ITEM_PROCESSING.removeSuffix("..") },
            "패키지를 옮기면 ITEM_PROCESSING 도 고친다. 맞는 클래스가 없으면 아래 검사가 아무것도 막지 않는다",
        )
        noClasses().that().resideInAPackage(CORE)
            .and().resideOutsideOfPackage(ITEM_PROCESSING)
            .should().dependOnClassesThat().resideInAPackage(ITEM_PROCESSING)
            .because("저장물 서비스와 화면 상태 계산이 작업 수행 클래스에 묶이지 않게 참조를 한 방향으로 둔다")
            .check(productionClasses)
    }

    @Test
    fun `infra 의 저장소 구현과 외부 연동 구현은 서로를 부르지 않는다`() {
        noClasses().that().resideInAPackage(STORAGE)
            .should().dependOnClassesThat().resideInAPackage(EXTERNAL)
            .check(productionClasses)
        noClasses().that().resideInAPackage(EXTERNAL)
            .should().dependOnClassesThat().resideInAPackage(STORAGE)
            .check(productionClasses)
    }

    /** [feature] 의 [className] 이 다른 기능 [target] 의 [targetClassName] 을 참조한다. */
    private data class FeatureReference(
        val feature: String,
        val className: String,
        val target: String,
        val targetClassName: String,
    )

    companion object {
        /** 기능마다 참조해도 되는 다른 기능. 규칙은 .claude/rules/architecture.md "기능 사이의 참조 방향"에 있다. */
        private val ALLOWED_FEATURES: Map<String, Set<String>> = mapOf(
            "common" to emptySet(),
            "link" to setOf("common"),
            "job" to setOf("common"),
            "member" to setOf("common"),
            "llm" to setOf("common", "member"),
            "metric" to setOf("common", "member"),
            "item" to setOf("common", "link", "job", "member", "llm", "metric"),
            "chat" to setOf("common", "link", "member", "llm", "metric", "item"),
        )

        /** 아직 남은 반대 방향 참조. 늘리지 않는다. */
        private val KNOWN_EXCEPTIONS = setOf(
            FeatureReference("member", "AuthService", "item", "ItemService"),
            FeatureReference("member", "AuthService", "metric", "BehaviorEventName"),
            FeatureReference("member", "AuthService", "metric", "BehaviorEventService"),
        )

        private fun simpleNameOf(type: JavaClass): String = type.name.substringAfterLast('.').substringBefore('$')

        /** `core` 바로 아래에 둔 클래스는 빈 이름의 기능이 되어 기능 목록 검사에 걸린다. */
        private fun featureOf(type: JavaClass): String? = type.packageName
            .takeIf { it == CORE_ROOT || it.startsWith("$CORE_ROOT.") }
            ?.removePrefix(CORE_ROOT)
            ?.removePrefix(".")
            ?.substringBefore('.')

        private const val CORE_ROOT = "com.depromeet.checkout.core"
        private const val CORE = "com.depromeet.checkout.core.."
        private const val ITEM_PROCESSING = "com.depromeet.checkout.core.item.processing.."
        private const val STORAGE = "com.depromeet.checkout.infra.storage.."
        private const val EXTERNAL = "com.depromeet.checkout.infra.external.."
        private const val API_WEB = "com.depromeet.checkout.api.web.."
        private const val WORKER = "com.depromeet.checkout.worker.."

        private val productionClasses: JavaClasses = ClassFileImporter()
            .withImportOption(ImportOption.DoNotIncludeTests())
            // DoNotIncludeTests 는 testFixtures 를 빼지 않는다. 가짜 구현은 방향 검사 대상이 아니다.
            .withImportOption { !it.contains("testFixtures") && !it.contains("test-fixtures") }
            .importPackages("com.depromeet.checkout")
    }
}
