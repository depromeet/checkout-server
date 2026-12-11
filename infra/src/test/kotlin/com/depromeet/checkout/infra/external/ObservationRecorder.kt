package com.depromeet.checkout.infra.external

import io.micrometer.observation.Observation
import io.micrometer.observation.ObservationHandler
import io.micrometer.observation.ObservationRegistry
import java.util.concurrent.CopyOnWriteArrayList

/** 끝난 관측을 모은다. 운영에서는 관측 하나가 트레이스 구간 하나가 된다. */
class ObservationRecorder : ObservationHandler<Observation.Context> {
    private val stopped = CopyOnWriteArrayList<Observation.Context>()

    val registry: ObservationRegistry = ObservationRegistry.create().also {
        it.observationConfig().observationHandler(this)
    }

    override fun supportsContext(context: Observation.Context): Boolean = true

    override fun onStop(context: Observation.Context) {
        stopped += context
    }

    fun named(name: String): List<Observation.Context> = stopped.filter { it.name == name }
}

fun Observation.Context.value(key: String): String? = allKeyValues.firstOrNull { it.key == key }?.value
