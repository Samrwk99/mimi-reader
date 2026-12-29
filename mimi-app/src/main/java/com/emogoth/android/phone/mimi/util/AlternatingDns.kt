package com.emogoth.android.phone.mimi.util

import okhttp3.Dns
import java.net.Inet6Address
import java.net.InetAddress

/**
 * Some networks hand out IPv6 addresses that lead nowhere. Big sites have several, and they used to
 * be tried one after another before any other kind. Now the second try is always of the other kind.
 */
class AlternatingDns(private val system: Dns = Dns.SYSTEM) : Dns {
    override fun lookup(hostname: String): List<InetAddress> {
        val found = system.lookup(hostname)
        val (first, second) = found.partition { (it is Inet6Address) == (found.first() is Inet6Address) }
        return (0 until maxOf(first.size, second.size)).flatMap { listOfNotNull(first.getOrNull(it), second.getOrNull(it)) }
    }
}
