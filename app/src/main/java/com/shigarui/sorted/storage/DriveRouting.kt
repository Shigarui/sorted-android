package com.shigarui.sorted.storage

import okhttp3.Dns
import okhttp3.OkHttpClient
import java.net.Inet4Address
import java.net.InetAddress
import java.util.concurrent.TimeUnit

/**
 * Some handheld networks advertise many Google IPv6 routes that silently drop TCP.
 * OkHttp 4 tries them serially. Alternate families starting with IPv4 for Drive only.
 * Keep system DNS (including IPv6-only / DNS64), TLS hostnames and every fallback.
 */
internal class DriveDns(private val resolver: Dns = Dns.SYSTEM) : Dns {
    override fun lookup(hostname: String): List<InetAddress> {
        val addresses = resolver.lookup(hostname)
        if (hostname != DRIVE_HOST) return addresses
        val (v4, v6) = addresses.partition { it is Inet4Address }
        if (v4.isEmpty() || v6.isEmpty()) return addresses
        return buildList(addresses.size) {
            for (i in 0 until maxOf(v4.size, v6.size)) {
                if (i < v4.size) add(v4[i])
                if (i < v6.size) add(v6[i])
            }
        }
    }
}

internal const val DRIVE_HOST = "www.googleapis.com"

internal fun OkHttpClient.Builder.driveRouting(): OkHttpClient.Builder =
    dns(DriveDns()).addInterceptor { chain ->
        val request = chain.request()
        val route = if (request.url.host == DRIVE_HOST) {
            chain.withConnectTimeout(6, TimeUnit.SECONDS)
        } else chain
        route.proceed(request)
    }
