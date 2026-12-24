package com.wisp.app.corebridge

import com.wisp.app.data.ProbeEndpoint
import com.wisp.app.data.ProbeTransport
import com.wisp.core.compile.ProbeSpec
import kotlinx.coroutines.channels.Channel

/**
 * Routes probe requests through the hidden loopback SOCKS slots of the running kernel.
 * A slot is held for the whole request so concurrent tests target different nodes.
 */
class KernelProbeTransport(
    private val bridge: CoreBridge,
    private val secret: suspend () -> String,
) : ProbeTransport {
    private val slots = Channel<Int>(ProbeSpec.SLOT_COUNT).also { channel ->
        repeat(ProbeSpec.SLOT_COUNT) { channel.trySend(it) }
    }

    override suspend fun <T> withNode(nodeId: String, block: suspend (ProbeEndpoint) -> T): T {
        val slot = slots.receive()
        try {
            val password = secret().ifBlank { "wisp-local-probe" }
            bridge.selectProbeNode(slot, nodeId)
            return block(ProbeEndpoint(ProbeSpec.port(slot), ProbeSpec.USERNAME, password))
        } finally {
            slots.send(slot)
        }
    }
}
