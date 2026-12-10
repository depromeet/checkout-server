package com.depromeet.checkout.infra.external.link

import org.apache.hc.client5.http.DnsResolver
import java.net.InetAddress
import java.net.UnknownHostException

/**
 * 정해 둔 IP 를 돌려주는 [DnsResolver]. 기본은 모든 호스트를 가짜 서버가 있는 127.0.0.1 로 해석한다.
 * [register] 한 호스트는 그 IP 로, [registerSequence] 한 호스트는 해석할 때마다 다음 IP 로 해석한다. IP 가 여럿이면 HttpClient 가 앞의 IP 부터 차례로 연결을 시도하고,
 * 앞에서 연결되면 뒤의 IP 로는 연결하지 않는다. 실제로 연결하면 안 되는 IP 는 가짜 서버 뒤에 둔다.
 */
class FakeDnsResolver(private val defaultAddresses: List<InetAddress> = listOf(InetAddress.getLoopbackAddress())) :
    DnsResolver {
    private val addressesByHost = mutableMapOf<String, List<InetAddress>>()

    /** 테스트 확인용: 해석을 요청받은 호스트. */
    val resolvedHosts = mutableListOf<String>()

    private val unknownHosts = mutableSetOf<String>()

    /** 해석할 때마다 차례로 돌려줄 답. 마지막 답은 그 뒤로 계속 돌려준다. */
    private val answersByHost = mutableMapOf<String, ArrayDeque<List<InetAddress>>>()

    fun register(host: String, vararg addresses: InetAddress) {
        addressesByHost[host] = addresses.toList()
    }

    /** [host] 를 해석할 때마다 [answers] 를 차례로 돌려준다. 해석하는 때마다 IP 가 바뀌는 DNS(DNS 리바인딩)를 흉내 낸다. */
    fun registerSequence(host: String, vararg answers: List<InetAddress>) {
        require(answers.isNotEmpty())
        answersByHost[host] = ArrayDeque(answers.toList())
    }

    /** [host] 를 없는 도메인으로 둔다. 해석하면 실제 해석기처럼 [UnknownHostException] 을 던진다. */
    fun registerUnknown(host: String) {
        unknownHosts += host
    }

    override fun resolve(host: String): Array<InetAddress> {
        resolvedHosts += host
        if (host in unknownHosts) throw UnknownHostException(host)
        answersByHost[host]?.let { answers ->
            return (if (answers.size > 1) answers.removeFirst() else answers.first()).toTypedArray()
        }
        return (addressesByHost[host] ?: defaultAddresses).toTypedArray()
    }

    override fun resolveCanonicalHostname(host: String): String = host
}
