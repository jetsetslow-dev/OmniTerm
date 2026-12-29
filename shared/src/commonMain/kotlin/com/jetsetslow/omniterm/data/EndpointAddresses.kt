package com.jetsetslow.omniterm.data

/** Plain address parsing that opens nothing. */
object EndpointAddresses {
    /**
     * [host] as `ping` should get it: trimmed, without the brackets around an IPv6 address. Null
     * unless it is one name or address, and never when it would read as an option (a leading `-`).
     */
    fun pingHost(host: String): String? = normalizePingHost(host)
}
