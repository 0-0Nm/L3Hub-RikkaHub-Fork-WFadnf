package me.rerere.rikkahub.data.agentlab

import kotlinx.serialization.json.*
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okio.BufferedSink
import java.net.Proxy
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

// One serialized native owner per run. No production lease provider before E2.
internal class AlbpMcp private constructor(
    private val run: StudioRun, private val route: PairRoute, private val lease: Lease,
    private val journal: Journal, private val post: Post?, private val nano: () -> Long,
) {
    // The owner MUST recheck live pairing, policy, immutable local revision and
    // effective resource rights, including the complete requested intent.
    interface Lease : AlbpClient.VerifiedLease {
        fun online(run: StudioRun, route: PairRoute, ctx: JsonObject): Boolean
        fun permits(run: StudioRun, ctx: JsonObject, action: Action, grant: JsonObject?): Boolean
    }

    interface Journal {
        fun current(run: StudioRun, claim: AlbpInbox.Operation?): Boolean
        fun take(run: StudioRun, revision: AlbpInbox.Revision): AlbpInbox.Operation?
    }

    sealed class Action(val name: String, val ref: UUID?, val project: String?, val grant: String?, val generation: Long?) {
        class Request(ref: UUID, val reason: String, val duration: Long) : Action("workspace_request", ref, null, null, null)
        class Files(project: String, grant: String, generation: Long) : Action("lab_list", null, project, grant, generation)
        class Edit(ref: UUID, project: String, grant: String, generation: Long, val filename: String,
                   val version: Long, val anchor: String, val replacement: String) :
            Action("lab_edit", ref, project, grant, generation)
    }

    enum class Status { DENIED, UNKNOWN, AUTH_REJECTED, BUSINESS_ERROR, ACCEPTED }
    class Response(val status: Status, val result: JsonObject? = null)
    class Http(val code: Int, val bytes: ByteArray, val bearer: Boolean = false)
    fun interface Post { fun once(request: Request, live: () -> Boolean): Http }

    // Deliberately private: even an authorized ordinary exchange cannot mint a ticket.
    private fun issue(binding: JsonObject, live: () -> Boolean): JsonObject {
        valid(live())
        val bytes = AlbpWire.encodeRequest(buildJsonObject {
            put("protocol_version", "ALBP/1"); put("profile", AlbpSchema.PROFILE)
            put("source", "STUDIO"); put("source_instance_id", route.studio)
            put("target_instance_id", route.peer.instance); put("pairing_id", route.pairing)
            put("pairing_generation", route.peer.generation); put("rpc_id", UUID.randomUUID().toString())
            put("method", "call.issue"); put("params", binding)
        })
        val request = AlbpWire.request(bytes)
        val bridge = requireNotNull(lease.authorizedBridge("call.issue", request.obj("params"), null))
        valid(live())
        val response = AlbpWire.response(request, requireNotNull(bridge.exchange(bytes)))
        valid(live())
        return response.obj("result")
    }

    companion object {
        private const val VERSION = "2025-03-26"
        private const val PATH = "/albp/v1/mcp"
        private const val INIT = "initialize"
        private const val NOTICE = "notifications/initialized"
        private const val LIST = "tools/list"
        private const val CALL = "tools/call"
        private const val MAX = 512 * 1024

        // An advertised method alone cannot enable the native adapter.
        private const val E2_AVAILABLE = false
        fun native(run: StudioRun, route: PairRoute, lease: Lease, db: AlbpInbox): AlbpMcp? =
            if (!E2_AVAILABLE) null else AlbpMcp(run, route, lease, object : Journal {
                override fun current(run: StudioRun, claim: AlbpInbox.Operation?) = db.mcpCurrent(run, claim)
                override fun take(run: StudioRun, revision: AlbpInbox.Revision): AlbpInbox.Operation? {
                    val op = db.prepareOperation(run, revision)
                    if (op.phase != AlbpInbox.Phase.PREPARED) return null
                    return db.takeOnce(run, revision)
                }
            }, null, System::nanoTime)

        fun fixture(run: StudioRun, route: PairRoute, lease: Lease, journal: Journal, post: Post,
                    nano: () -> Long = System::nanoTime) = AlbpMcp(run, route, lease, journal, post, nano)

        fun checkId(message: JsonObject) {
            val id = message["id"] as? JsonPrimitive
            if (message["method"] == JsonPrimitive(NOTICE)) valid("id" !in message)
            else valid(id != null && id.isString && id.content.isNotEmpty())
        }
    }

    private object Direct : Post {
        override fun once(request: Request, live: () -> Boolean): Http {
            val started = AtomicBoolean()
            val client = OkHttpClient.Builder().proxy(Proxy.NO_PROXY)
                .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
                .callTimeout(5, TimeUnit.SECONDS).addNetworkInterceptor { chain ->
                    valid(started.compareAndSet(false, true) && live())
                    chain.proceed(chain.request())
                }.build()
            return client.newCall(request).execute().use { reply ->
                valid(reply.code in setOf(200, 202, 401))
                if (reply.code != 202) valid(reply.header("Content-Type")?.substringBefore(';')?.trim()
                    ?.equals("application/json", true) == true)
                val source = reply.body.source()
                valid(!source.request(MAX + 1L))
                Http(reply.code, source.readByteArray(), reply.header("WWW-Authenticate") == "Bearer")
            }
        }
    }

    private val empty = buildJsonObject {}
    private val used = mutableSetOf<String>()
    private var directory: Set<String>? = null
    private var endpoint: Long? = null
    private var bound: JsonObject? = null
    private var stopped = false
    private val busy = AtomicBoolean()

    private fun identity() = buildJsonObject {
        put("assistant_id", run.scope.owner.agent.toString()); put("conversation_id", run.scope.owner.conversation.toString())
        run.scope.parent?.let { put("parent_conversation_id", it.toString()) }
        put("task_id", run.attempt.task); put("run_id", run.attempt.run); put("principal_type", run.scope.principalType)
        put("task_generation", run.taskGeneration); put("policy_generation", run.policyGeneration)
    }

    private fun typed(action: Action): JsonObject = buildJsonObject {
        when (action) {
            is Action.Files -> Unit
            is Action.Request -> {
                valid(action.reason.isNotBlank() && action.duration in 1L..9007199254740991L)
                AlbpSchema.string(JsonPrimitive(action.reason))
                putJsonObject("intent") {
                    put("workspace_type", "TEXT"); put("reason", action.reason); put("duration_ms", action.duration)
                    put("allow_rebind", false)
                    putJsonArray("requested_operations") { add("lab_list") }
                    putJsonArray("requested_capabilities") { add("source.read") }
                }
            }
            is Action.Edit -> {
                valid(action.filename.matches(Regex("[A-Za-z0-9_-][A-Za-z0-9_.-]{0,254}")))
                valid(action.version in 1L..9007199254740991L && action.anchor.isNotEmpty())
                for (s in listOf(action.anchor, action.replacement)) {
                    valid(s.length <= 65536 && Charsets.UTF_8.newEncoder().canEncode(s) && s.toByteArray().size <= 65536)
                }
                put("filename", action.filename); put("version", action.version)
                put("anchor", action.anchor); put("replacement", action.replacement)
            }
        }
    }

    private class Auth : Exception()
    private class Business : Exception()

    fun execute(ctx: JsonObject, action: Action): Response {
        if (!busy.compareAndSet(false, true)) return Response(Status.DENIED)
        try {
            if (stopped) return Response(Status.DENIED)
            return perform(AlbpJson.read(AlbpJson.write(ctx)), action)
        } catch (e: java.util.concurrent.CancellationException) {
            stopped = true
            throw e
        } catch (e: Exception) {
            stopped = true // no automatic retry, including setup, 401 and lost replies
            return Response(when (e) {
                is Auth -> Status.AUTH_REJECTED
                is Business -> Status.BUSINESS_ERROR
                else -> Status.UNKNOWN
            })
        } finally {
            busy.set(false)
        }
    }

    private fun perform(ctx: JsonObject, action: Action): Response {
        AlbpSchema.ctx(ctx)
        val denied = Response(Status.DENIED)
        var claim: AlbpInbox.Operation? = null
        fun current() = run.phase == LocalPhase.CREATED && route.peer == run.scope.owner.peer &&
            route.accepts(lease) && lease.online(run, route, ctx) && journal.current(run, claim)
        if (!current() || (bound != null && bound != ctx)) return denied
        val args = typed(action)
        fun lookup(method: String, params: JsonObject): JsonObject {
            valid(current())
            val reply = AlbpClient.exchange(lease, method, params) as AlbpClient.Outcome.Reply
            valid(current())
            return reply.body.obj("result")
        }
        val caps = lookup("bridge.capabilities", empty)
        val port = caps.number("mcp_port")
        if (port !in 1024L..65535L || caps.text("mcp_path") != PATH || (endpoint != null && endpoint != port)) return denied
        val methods = caps.getValue("methods").jsonArray
        if (listOfNotNull("call.issue", "context.status", action.grant?.let { "grant.status" }).any { JsonPrimitive(it) !in methods }) return denied
        val capability = if (action is Action.Edit) "source.edit" else "source.read"
        if (JsonPrimitive(capability) !in caps.getValue("capabilities").jsonArray ||
            JsonPrimitive(action.name) !in caps.getValue("tools").jsonArray ||
            (action is Action.Request && JsonPrimitive("lab_list") !in caps.getValue("tools").jsonArray)) return denied
        val context = lookup("context.status", buildJsonObject { put("context_id", ctx.text("context_id")) })
        if (context["ctx"] != ctx || context["identity"] != identity() || context.text("state") !in setOf("REGISTERED", "BOUND")) return denied
        val grant = action.grant?.let { id ->
            if (context.text("state") != "BOUND" || JsonPrimitive(id) !in context.getValue("grant_ids").jsonArray) return denied
            val row = lookup("grant.status", buildJsonObject { put("grant_id", id) })
            if (row.number("grant_generation") != action.generation || row["binding"] != ctx ||
                row.text("resource_type") != "PROJECT" || row.text("resource_id") != action.project ||
                row.text("state") != "ACTIVE" || JsonPrimitive(action.name) !in row.getValue("allowed_operations").jsonArray) return denied
            row
        }
        fun live() = current() && (grant == null || grant.number("valid_until") > System.currentTimeMillis()) &&
            lease.permits(run, ctx, action, grant)
        if (!live()) return denied
        bound = ctx; endpoint = port

        fun rpc(method: String, params: JsonObject? = null): JsonObject {
            val id = UUID.randomUUID().toString()
            val message = buildJsonObject {
                put("jsonrpc", "2.0"); put("method", method)
                if (method != NOTICE) put("id", id)
                if (params != null) put("params", params)
            }
            checkId(message)
            val bytes = message.toString().encodeToByteArray(throwOnInvalidSequence = true)
            valid(bytes.size <= MAX)
            val binding = buildJsonObject {
                put("ctx", ctx); put("tool", if (method == CALL) action.name else method)
                put("body_sha256", MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) })
                if (method == CALL) {
                    grant?.let { put("grant_id", it.text("grant_id")); put("grant_generation", it.number("grant_generation")) }
                    claim?.let { put("business_operation_id", it.id) }
                }
            }
            val start = nano()
            val issue = issue(binding, ::live)
            val ticket = issue.text("ticket")
            valid(used.add(PairProof.digest(ticket)))
            fun fresh() = live() && nano() - start in 0L until issue.number("ttl_ms") * 1_000_000L
            val body = object : RequestBody() {
                private val sent = AtomicBoolean()
                override fun isOneShot() = true
                override fun contentType() = "application/json".toMediaType()
                override fun contentLength() = bytes.size.toLong()
                override fun writeTo(sink: BufferedSink) {
                    valid(sent.compareAndSet(false, true) && fresh())
                    sink.write(bytes)
                }
            }
            val request = Request.Builder().url("http://127.0.0.1:$port$PATH").post(body)
                .header("Accept-Encoding", "identity")
                .header("Accept", "application/json, text/event-stream").apply {
                    if (method != INIT) header("MCP-Protocol-Version", VERSION)
                }.build()
            valid(fresh())
            val response = post?.once(request, ::fresh) ?: Direct.once(
                request.newBuilder().header("Authorization", "Bearer $ticket").build(), ::fresh,
            )
            valid(live())
            // Do not allow an echoed credential to escape as a tool result.
            valid(response.bytes.size <= MAX && !response.bytes.decodeToString().contains(ticket))
            if (response.code == 401 && response.bearer) {
                val failure = AlbpJson.mcp(response.bytes)
                valid(failure.keys == setOf("ok", "error") && failure["ok"] == JsonPrimitive(false))
                valid(AlbpWire.checkedError(failure.obj("error")) in setOf("TICKET_INVALID", "TICKET_USED", "TICKET_EXPIRED", "AUTH_CHANGED", "TICKET_MISMATCH"))
                throw Auth()
            }
            if (method == NOTICE) {
                valid(response.code == 202 && response.bytes.isEmpty())
                return empty
            }
            valid(response.code == 200)
            val reply = AlbpJson.mcp(response.bytes)
            valid(reply.keys == setOf("jsonrpc", "id", "result") && reply["jsonrpc"] == JsonPrimitive("2.0") && reply["id"] == JsonPrimitive(id))
            return reply.obj("result")
        }

        if (directory == null) {
            val hello = rpc(INIT, buildJsonObject {
                put("protocolVersion", VERSION); put("capabilities", empty)
                putJsonObject("clientInfo") { put("name", "Studio"); put("version", "1") }
            })
            valid(hello["protocolVersion"] == JsonPrimitive(VERSION) && hello.obj("capabilities")["tools"] is JsonObject)
            hello.obj("serverInfo").let { AlbpSchema.string(it.getValue("name")); AlbpSchema.string(it.getValue("version")) }
            rpc(NOTICE)
            val page = rpc(LIST)
            valid(page.keys == setOf("tools"))
            val names = page.getValue("tools").jsonArray.map {
                val tool = it.jsonObject
                AlbpSchema.string(tool.getValue("name"))
                valid(tool.obj("inputSchema")["type"] == JsonPrimitive("object"))
                tool.text("name")
            }
            valid(names.distinct().size == names.size)
            directory = names.toSet()
        }
        if (action.name !in requireNotNull(directory) || !live()) return denied
        action.ref?.let { ref ->
            val change = if (action is Action.Request) AlbpInbox.Change.REQUEST else AlbpInbox.Change.EDIT
            val semantic = buildJsonArray {
                add(route.studio); add(route.peer.instance); add(route.pairing); add(route.peer.generation)
                add(identity()); add(ctx); add(action.name); action.grant?.let { add(it) }; action.project?.let { add(it) }; add(args)
            }
            val revision = AlbpInbox.Revision(ref, change, PairProof.digest(semantic.toString()))
            val op = journal.take(run, revision) ?: return denied
            claim = op
            valid(op.revision == revision && op.phase == AlbpInbox.Phase.UNKNOWN && op.receipt == null &&
                op.decision == null && (op.request != null) == (action is Action.Request) && live())
            op.request?.let { AlbpSchema.id(JsonPrimitive(it)) }
        }
        val result = rpc(CALL, buildJsonObject {
            put("name", action.name)
            putJsonObject("arguments") {
                args.forEach { (key, value) -> put(key, value) }
                if (action is Action.Request) { put("request_id", requireNotNull(claim?.request)); put("beneficiary", ctx) }
            }
        })
        valid(result.keys.all { it == "content" || it == "isError" })
        val item = result.getValue("content").jsonArray.single().jsonObject
        valid(item.keys == setOf("type", "text") && item["type"] == JsonPrimitive("text") && item.getValue("text").jsonPrimitive.isString)
        val envelope = AlbpJson.mcp(item.text("text").toByteArray())
        if (envelope["ok"] == JsonPrimitive(false)) {
            valid(result["isError"] == JsonPrimitive(true) && envelope.keys == setOf("ok", "error"))
            AlbpWire.checkedError(envelope.obj("error"))
            throw Business()
        }
        valid(envelope.keys == setOf("ok", "result") && envelope["ok"] == JsonPrimitive(true) &&
            ("isError" !in result || result["isError"] == JsonPrimitive(false)))
        val value = envelope.obj("result")
        when (action) {
            is Action.Files -> AlbpSchema.fields("version" to AlbpSchema.generation, "files" to AlbpSchema.list(AlbpSchema.string))(value)
            is Action.Request -> {
                AlbpSchema.method("request.status").result(value)
                valid(value.text("request_id") == claim?.request && value["intent"] == args["intent"] &&
                    value["requester"] == ctx && value["beneficiary"] == ctx && (value["effective_beneficiary"] ?: ctx) == ctx)
            }
            is Action.Edit -> {
                AlbpSchema.method("receipt.get").result(value)
                valid(value.text("operation_id") == claim?.id && ("project_id" !in value || value.text("project_id") == action.project) &&
                    ("grant_id" !in value || value.text("grant_id") == action.grant) && ("context_id" !in value || value["context_id"] == ctx["context_id"]))
            }
        }
        valid(live())
        // Not a ledger transition: mutations still require independent reconciliation.
        return Response(Status.ACCEPTED, value)
    }
}
