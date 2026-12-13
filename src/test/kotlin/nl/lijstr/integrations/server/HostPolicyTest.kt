package nl.lijstr.integrations.server

import com.github.tomakehurst.wiremock.WireMockServer
import com.github.tomakehurst.wiremock.client.WireMock.aResponse
import com.github.tomakehurst.wiremock.client.WireMock.get
import com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo
import com.github.tomakehurst.wiremock.core.WireMockConfiguration.options
import nl.lijstr.platform.error.ApiException
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.net.InetAddress
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class HostPolicyTest {
    private fun ip(text: String) = InetAddress.getByName(text)

    @Test
    fun `only public addresses count as outside`() {
        val inside =
            listOf(
                "127.0.0.1",
                "10.1.2.3",
                "172.20.0.5",
                "192.168.1.10",
                "169.254.169.254",
                "100.100.1.1",
                "0.0.0.0",
                "0.1.2.3",
                "224.0.0.1",
                "::1",
                "fe80::1",
                "fd12:3456::1",
                "::ffff:127.0.0.1",
                "::",
            )
        inside.forEach { assertTrue(HostPolicy.internal(ip(it)), it) }
        listOf(
            "8.8.8.8",
            "100.128.0.1",
            "172.32.0.1",
            "2a00:1450::1",
        ).forEach { assertFalse(HostPolicy.internal(ip(it)), it) }
    }

    @Test
    fun `a host is checked by every address it resolves to`() {
        val dns =
            mapOf(
                "jelly.example" to listOf(ip("93.184.216.34")),
                "sneaky.example" to listOf(ip("93.184.216.34"), ip("10.0.0.1")),
            )
        val policy = HostPolicy(allowPrivate = false) { dns[it].orEmpty() }
        policy.check("https://jelly.example:8920/jellyfin")
        assertEquals(HostPolicy.PRIVATE, assertThrows<ApiException> { policy.check("http://sneaky.example") }.reason)
        assertThrows<ApiException> { policy.check("http://nowhere.example") }
        assertThrows<ApiException> { policy.check("file:///etc/passwd") }
        assertThrows<ApiException> { policy.check("not a url") }
        HostPolicy(
            allowPrivate = true,
        ) { error("no lookups when private hosts are allowed") }.check("http://sneaky.example")
    }

    @Test
    fun `calls to a local server are refused before they go out, and redirects aren't followed`() {
        val wiremock = WireMockServer(options().dynamicPort()).apply { start() }
        try {
            wiremock.stubFor(
                get(
                    urlEqualTo("/System/Info"),
                ).willReturn(aResponse().withStatus(302).withHeader("Location", "http://10.0.0.1/")),
            )
            val refused =
                assertThrows<ApiException> {
                    ServerHttp(
                        wiremock.baseUrl(),
                        emptyMap(),
                        HostPolicy(false),
                    ).get("/System/Info")
                }
            assertEquals(HostPolicy.PRIVATE, refused.reason)
            assertEquals(0, wiremock.allServeEvents.size)

            val redirect =
                assertThrows<ServerException> {
                    ServerHttp(
                        wiremock.baseUrl(),
                        emptyMap(),
                        HostPolicy(true),
                    ).get("/System/Info")
                }
            assertEquals(302, redirect.status)
        } finally {
            wiremock.stop()
        }
    }
}
