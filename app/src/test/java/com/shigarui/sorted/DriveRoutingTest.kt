package com.shigarui.sorted

import com.shigarui.sorted.storage.DriveDns
import okhttp3.Dns
import org.junit.Assert.assertEquals
import org.junit.Test
import java.net.InetAddress

class DriveRoutingTest {
    private val a = InetAddress.getByName("192.0.2.1")
    private val b = InetAddress.getByName("192.0.2.2")
    private val x = InetAddress.getByName("2001:db8::1")
    private val y = InetAddress.getByName("2001:db8::2")
    private val z = InetAddress.getByName("2001:db8::3")

    private fun resolve(vararg ips: InetAddress, host: String = "www.googleapis.com") =
        DriveDns(object : Dns {
            override fun lookup(hostname: String) = ips.toList()
        }).lookup(host)

    @Test fun avoidsSequentialIpv6Timeouts() =
        assertEquals(listOf(a, x, b, y, z), resolve(x, y, z, a, b))

    @Test fun retainsBothFallbackFamilies() =
        assertEquals(listOf(a, x, b), resolve(a, b, x))

    @Test fun preservesSingleStackOrder() {
        assertEquals(listOf(x, y), resolve(x, y))
        assertEquals(listOf(b, a), resolve(b, a))
    }

    @Test fun leavesOtherProvidersAlone() =
        assertEquals(listOf(x, y, a), resolve(x, y, a, host = "example.com"))
}
