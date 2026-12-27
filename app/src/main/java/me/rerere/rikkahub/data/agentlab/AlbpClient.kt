package me.rerere.rikkahub.data.agentlab

import kotlinx.serialization.json.*
import lab.agent.bridge.v1.IAlbpBridge
import java.util.UUID

// Class namespace is me.rerere.rikkahub. The release applicationId is not that namespace.
internal object AlbpClient {
    const val STUDIO_APPLICATION_ID = "com.grd.l3hub.studio"
    const val LAB_APPLICATION_ID = "lab.agent.local"
    const val LAB_SERVICE = "$LAB_APPLICATION_ID.bridge.AlbpService"
    const val DESCRIPTOR = "lab.agent.bridge.v1.IAlbpBridge"

    sealed interface Outcome {
        class Reply(val body: JsonObject) : Outcome
        class Rejected(val code: String) : Outcome
        object Unknown : Outcome { const val code = "TRANSPORT_UNKNOWN" }
    }

    // No binding or implementation in this release. Only a future native trust owner
    // may supply a live, mutually authenticated, authorized lease on a worker thread.
    interface VerifiedLease {
        val profile: String
        val studio: String
        val lab: String
        val pairing: String
        val generation: Long
        fun authorizedBridge(method: String, params: JsonObject, operation: String?): IAlbpBridge?
    }

    fun exchange(lease: VerifiedLease, method: String, params: JsonObject, operation: String? = null): Outcome {
        // Initial hello is codec-only; the exchange path always needs a paired lease.
        if (lease.profile != AlbpSchema.PROFILE) return Outcome.Rejected("UNSUPPORTED_PROFILE")
        // New pairing and ticket contracts are codec-only; no challenge or ticket lifecycle yet.
        if (method in setOf("pairing.begin", "pairing.confirm", "call.issue")) return Outcome.Rejected("UNSUPPORTED_CAPABILITY")
        if (lease.generation < 1) return Outcome.Rejected("PAIRING_REQUIRED")
        val bytes = try {
            AlbpWire.encodeRequest(buildJsonObject {
                put("protocol_version", "ALBP/1")
                put("profile", AlbpSchema.PROFILE)
                put("source", "STUDIO")
                put("source_instance_id", lease.studio)
                put("target_instance_id", lease.lab)
                put("pairing_id", lease.pairing)
                put("pairing_generation", lease.generation)
                put("rpc_id", UUID.randomUUID().toString())
                put("method", method)
                put("params", params)
                if (operation != null) put("operation_id", operation)
            })
        } catch (e: AlbpFault) {
            return Outcome.Rejected(e.code)
        }
        val request = AlbpWire.request(bytes)
        val bridge = lease.authorizedBridge(method, request.obj("params"), operation)
            ?: return Outcome.Rejected("SCOPE_DENIED")
        return try {
            val reply = bridge.exchange(bytes) ?: return Outcome.Unknown
            Outcome.Reply(AlbpWire.response(request, reply))
        } catch (e: java.util.concurrent.CancellationException) {
            throw e
        } catch (_: Exception) {
            // A lost or malformed reply is not evidence of failure. Never replay here.
            Outcome.Unknown
        }
    }
}
