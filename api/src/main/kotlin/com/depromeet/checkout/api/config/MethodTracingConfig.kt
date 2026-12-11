package com.depromeet.checkout.api.config

import io.micrometer.observation.Observation
import io.micrometer.observation.ObservationRegistry
import org.aopalliance.intercept.MethodInterceptor
import org.aopalliance.intercept.MethodInvocation
import org.springframework.aop.Advisor
import org.springframework.aop.ClassFilter
import org.springframework.aop.support.AopUtils
import org.springframework.aop.support.DefaultPointcutAdvisor
import org.springframework.aop.support.StaticMethodMatcherPointcut
import org.springframework.beans.factory.ObjectProvider
import org.springframework.beans.factory.config.BeanDefinition
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.context.annotation.Role
import org.springframework.core.Ordered
import org.springframework.core.annotation.AnnotatedElementUtils
import org.springframework.util.ClassUtils
import java.lang.reflect.Method
import java.lang.reflect.Modifier

/**
 * core 서비스와 infra 경계 구현의 메서드 호출마다 트레이스 구간을 만든다(docs/deployment.md 7절 "트레이스").
 * 요청 · 작업 구간 안에서 어느 메서드가 오래 걸렸고, 어느 메서드가 쿼리 · 외부 호출을 했는지 보이게 한다.
 * - 다른 빈에서 부른 public 메서드만 잡힌다. 같은 클래스 안에서 부른 메서드와 private 메서드는 프록시를 거치지 않아 구간이 없다.
 * - 열린 클래스만 감싼다. kotlin-spring 이 @Service · @Component · @Repository 클래스를 열고, @Bean 으로 만든 닫힌 클래스는 건너뛴다.
 * - 트랜잭션보다 바깥에서 감싸 커밋 시간까지 구간에 든다.
 * - 요청 · 작업 구간 밖에서 부른 호출(워커 받기 루프, 예약 작업)은 TracingNoiseFilter 가 뺀다.
 * 트레이싱을 켤 때만 둔다(management.tracing.export.enabled).
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnBooleanProperty("management.tracing.export.enabled")
class MethodTracingConfig {
    companion object {
        const val OBSERVATION_NAME = "app.method"

        // 조언자는 빈 후처리기가 만들 때 찾으므로 정적 메서드로 둔다. 설정 클래스까지 일찍 만들어지지 않게 한다.
        @JvmStatic
        @Bean
        @Role(BeanDefinition.ROLE_INFRASTRUCTURE)
        fun methodTracingAdvisor(registry: ObjectProvider<ObservationRegistry>): Advisor =
            DefaultPointcutAdvisor(MethodTracingPointcut(), MethodTracingInterceptor(registry)).apply {
                order = Ordered.HIGHEST_PRECEDENCE
            }
    }
}

/**
 * core · infra 패키지의 열린 빈 클래스에서 public 메서드를 고른다. 설정 클래스는 뺀다.
 * - 요청 하나에서 목록 항목 수만큼 불리는 계산용 빈은 [skipClasses]에 넣는다. 넣지 않으면 저장물 수만큼 구간이 생긴다.
 * - 물려받은 public final 메서드가 있는 클래스는 감싸지 않는다. 프록시가 그 메서드를 가로채지 못해,
 *   주입받은 필드가 빈 프록시 객체에서 실행되어 운영(트레이싱 켬)에서만 실패한다.
 */
internal class MethodTracingPointcut(
    private val packages: List<String> = listOf("com.depromeet.checkout.core.", "com.depromeet.checkout.infra."),
    private val skipClasses: Set<String> = setOf("com.depromeet.checkout.infra.external.item.GuavaRegistrableDomains"),
) : StaticMethodMatcherPointcut() {
    private val skipAnnotations = listOf(Configuration::class.java, ConfigurationProperties::class.java)
    private val objectMethods = setOf("toString", "hashCode", "equals")

    init {
        classFilter = ClassFilter { traced(ClassUtils.getUserClass(it)) }
    }

    private fun traced(type: Class<*>): Boolean = packages.any { type.name.startsWith(it) } &&
        type.name !in skipClasses &&
        !type.isInterface &&
        !Modifier.isFinal(type.modifiers) &&
        skipAnnotations.none { AnnotatedElementUtils.hasAnnotation(type, it) } &&
        type.methods.none {
            it.declaringClass != Any::class.java &&
                Modifier.isFinal(it.modifiers) &&
                !Modifier.isStatic(it.modifiers)
        }

    override fun matches(method: Method, targetClass: Class<*>): Boolean = Modifier.isPublic(method.modifiers) &&
        !method.isSynthetic &&
        !method.isBridge &&
        method.declaringClass != Any::class.java &&
        '$' !in method.name &&
        method.name !in objectMethods
}

/** 구간 이름은 `클래스.메서드`다. 클래스 · 메서드는 구간 속성으로만 남기고 지표 태그로 쓰지 않는다. */
internal class MethodTracingInterceptor(private val registryProvider: ObjectProvider<ObservationRegistry>) :
    MethodInterceptor {
    private val registry by lazy { registryProvider.getObject() }

    override fun invoke(invocation: MethodInvocation): Any? {
        val type = ClassUtils.getUserClass(AopUtils.getTargetClass(invocation.`this`!!))
        val method = invocation.method.name
        return Observation.createNotStarted(MethodTracingConfig.OBSERVATION_NAME, registry)
            .contextualName("${type.simpleName}.$method")
            .highCardinalityKeyValue("code.namespace", type.name)
            .highCardinalityKeyValue("code.function", method)
            .observeChecked(Observation.CheckedCallable<Any?, Throwable> { invocation.proceed() })
    }
}
