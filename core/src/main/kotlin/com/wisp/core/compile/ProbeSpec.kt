package com.wisp.core.compile

/**
 * Loopback-only probe listeners used by the app to exercise one specific outbound with a
 * real HTTP request (speed test latency, diagnostics). They never touch the user's selection,
 * never reload the running session and are bound to 127.0.0.1 with per-install credentials
 * so other apps on the device cannot use them as an open local proxy.
 */
object ProbeSpec {
    const val SLOT_COUNT = 4
    const val BASE_PORT = 39080
    const val USERNAME = "wisp-probe"
    private const val PREFIX = "wisp-probe-"

    fun port(slot: Int): Int = BASE_PORT + slot
    fun inboundTag(slot: Int): String = "$PREFIX$slot"
    fun selectorTag(slot: Int): String = "${PREFIX}sel-$slot"
    fun isInternalTag(tag: String): Boolean = tag.startsWith(PREFIX)
}
