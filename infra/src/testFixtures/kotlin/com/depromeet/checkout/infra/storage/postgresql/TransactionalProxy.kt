package com.depromeet.checkout.infra.storage.postgresql

import org.springframework.beans.factory.config.AutowireCapableBeanFactory

/**
 * 생성자로 만든 core 서비스에 Spring 빈 후처리를 입혀, 운영과 같은 `@Transactional` 프록시를 돌려준다.
 * 저장소 테스트 컨텍스트는 core 서비스를 읽지 않고, 실패를 넣으려면 저장소를 감싼 대역을 넘겨야 해서 이렇게 만든다.
 * 서비스의 애너테이션을 지우면 프록시가 트랜잭션을 열지 않으므로, 트랜잭션 경계를 검증하는 테스트가 실패한다.
 */
inline fun <reified T : Any> AutowireCapableBeanFactory.transactionalProxy(service: T): T =
    initializeBean(service, checkNotNull(T::class.simpleName)) as T
