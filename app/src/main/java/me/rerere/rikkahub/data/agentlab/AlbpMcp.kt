package me.rerere.rikkahub.data.agentlab

import kotlinx.serialization.json.*
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.ExecutionPermission
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okio.BufferedSink
import java.net.Proxy
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

// One serialized native owner per run. Dedicated E2 leases only; no generic native adapter.
internal class AlbpMcp private constructor(
    private val run: StudioRun, private val route: PairRoute, private val lease: Lease,
    private val journal: Journal, private val post: Post?, private val nano: () -> Long,
) {
    // The owner MUST recheck live pairing, policy, immutable local revision and
    // effective resource rights, including the complete requested intent.
    // Native selection only. Epoch changes on disconnect/revocation, even across reconnects.
    data class Target(val project: String, val grant: String, val generation: Long)
    data class Local(val epoch: Long, val requestRef: UUID?, val target: Target?,
                     val capabilities: Set<String>, val readOnly: Boolean, val limit: Set<String>?) {
        fun snapshot() = copy(capabilities = capabilities.toSet(), limit = limit?.toSet())
        fun allows(name: String) = (limit == null || name in limit) &&
            (!readOnly || name !in setOf("workspace_request", "lab_write", "lab_edit", "lab_checkpoint", "lab_submit"))

        companion object {
            // Caller supplies the same persisted chain used to verify StudioScope.
            fun from(chain: List<Pair<Conversation, Assistant>>, epoch: Long, requestRef: UUID?,
                     target: Target?, capabilities: Set<String>): Local {
                require(chain.isNotEmpty())
                val limits = chain.mapNotNull { it.first.config?.dispatchToolLimit }
                return Local(epoch, requestRef, target, capabilities.toSet(), chain.any { (_, agent) ->
                    agent.planMode || agent.executionPermission == ExecutionPermission.READ_ONLY
                }, limits.reduceOrNull { a, b -> a.intersect(b) }?.toSet())
            }
        }
    }

    interface Lease : AlbpClient.VerifiedLease {
        fun local(run: StudioRun, ctx: JsonObject): Local?
        fun online(run: StudioRun, route: PairRoute, ctx: JsonObject): Boolean
        fun permits(run: StudioRun, ctx: JsonObject, action: Action, grant: JsonObject?): Boolean
    }

    interface FirstLease : Lease, Journal {
        fun checked(method: String, params: JsonObject, live: () -> Boolean): JsonObject
    }

    // Discovery never receives an execution handle, journal claim or generic Binder.
    private class Catalog(val expected: StudioRun, val pair: PairRoute, val context: JsonObject,
                          val policy: Local, val active: () -> Boolean,
                          val exchange: (String, JsonObject, () -> Boolean) -> JsonObject) : FirstLease {
        override val profile = AlbpSchema.PROFILE
        override val studio = pair.studio
        override val lab = pair.peer.instance
        override val pairing = pair.pairing
        override val generation = pair.peer.generation
        override fun authorizedBridge(method: String, params: JsonObject, operation: String?) = null
        override fun local(run: StudioRun, ctx: JsonObject) = policy
        override fun online(run: StudioRun, route: PairRoute, ctx: JsonObject) =
            run == expected && route == pair && ctx == context && active()
        override fun permits(run: StudioRun, ctx: JsonObject, action: Action, grant: JsonObject?) = false
        override fun request(run: StudioRun, ref: UUID): String? = null
        override fun current(run: StudioRun, claim: AlbpInbox.Operation?) = claim == null && active()
        override fun take(run: StudioRun, revision: AlbpInbox.Revision): AlbpInbox.Operation? = null
        override fun checked(method: String, params: JsonObject, live: () -> Boolean): JsonObject {
            check(live() && method in setOf("bridge.capabilities", "context.status", "call.issue"))
            if (method == "call.issue") check(params.keys == setOf("ctx", "tool", "body_sha256") &&
                params["ctx"] == context && params.text("tool") in setOf(INIT, NOTICE, LIST))
            return exchange(method, params, live).also { check(live()) }
        }
    }

    private class Ready(val base: Catalog, val selected: Action, val authority: JsonObject,
                        val journal: Journal) : FirstLease by base {
        override fun permits(run: StudioRun, ctx: JsonObject, action: Action, grant: JsonObject?) =
            action === selected && grant == authority && base.online(run, base.pair, ctx)
        override fun current(run: StudioRun, claim: AlbpInbox.Operation?) = journal.current(run, claim)
        override fun take(run: StudioRun, revision: AlbpInbox.Revision) = journal.take(run, revision)
        override fun checked(method: String, params: JsonObject, live: () -> Boolean): JsonObject {
            if (method == "grant.status" || method == "call.issue" && params.text("tool") == selected.name) {
                check(live() && params["grant_id"] == authority["grant_id"])
                if (method == "call.issue") check(params["ctx"] == base.context &&
                    params["grant_generation"] == authority["grant_generation"] &&
                    ("business_operation_id" in params) == (selected is Action.Write || selected is Action.Edit || selected is Action.Checkpoint || selected is Action.Submit))
                return base.exchange(method, params, live).also { check(live()) }
            }
            return base.checked(method, params, live)
        }
    }

    interface Journal {
        fun request(run: StudioRun, ref: UUID): String?
        fun current(run: StudioRun, claim: AlbpInbox.Operation?): Boolean
        fun take(run: StudioRun, revision: AlbpInbox.Revision): AlbpInbox.Operation?
    }

    sealed class Action(val name: String, val ref: UUID?, val project: String?, val grant: String?, val generation: Long?) {
        class Request(ref: UUID, val reason: String, val duration: Long, operations: Set<String> = setOf("lab_list"),
                      val migrate: Boolean = false) :
            Action("workspace_request", ref, null, null, null) {
            val requested = java.util.Collections.unmodifiableList(operations.sorted())
        }
        class RequestStatus : Action("workspace_request_status", null, null, null, null)
        class Search(project: String, grant: String, generation: Long, val query: String, val version: Long) :
            Action("lab_search", null, project, grant, generation)
        class Checkpoint(ref: UUID, project: String, grant: String, generation: Long, val version: Long,
                         val revisionId: String) : Action("lab_checkpoint", ref, project, grant, generation)
        class Submit(ref: UUID, project: String, grant: String, generation: Long, val version: Long,
                     val revisionId: String) : Action("lab_submit", ref, project, grant, generation)
        class Read(project: String, grant: String, generation: Long, val filename: String,
                   val offset: Long = 0, val limit: Int = 4096, val version: Long? = null, val diff: Boolean = false) :
            Action(if (diff) "lab_diff" else "lab_read", null, project, grant, generation)
        class Write(ref: UUID, project: String, grant: String, generation: Long, val filename: String,
                    val version: Long, val text: String) : Action("lab_write", ref, project, grant, generation)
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
        if (lease is FirstLease) return lease.checked("call.issue", binding, live)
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
        private val resources = mapOf("lab_list" to "source.read", "lab_read" to "source.read",
            "lab_write" to "source.create", "lab_edit" to "source.edit", "lab_diff" to "source.read",
            "lab_search" to "source.search", "lab_checkpoint" to "project.snapshot", "lab_submit" to "delivery.submit")
        val manual = setOf("lab_search", "lab_diff", "lab_checkpoint", "lab_submit")
        fun queryAllowed(s: String) = s.isNotBlank() && s.length <= 1024 && s.toByteArray().size <= 1024 &&
            Charsets.UTF_8.newEncoder().canEncode(s) && s.none { it.isISOControl() || it == '\u2028' || it == '\u2029' }

        fun negotiated(name: String, caps: JsonObject) = JsonPrimitive(name) in caps.getValue("tools").jsonArray &&
            JsonPrimitive(resources.getValue(name)) in caps.getValue("capabilities").jsonArray &&
            (name != "lab_submit" || JsonPrimitive("delivery.status") in caps.getValue("methods").jsonArray) &&
            (name !in setOf("lab_checkpoint", "lab_submit") || listOf("snapshot.status", "operation.status", "receipt.get").all {
                JsonPrimitive(it) in caps.getValue("methods").jsonArray })

        // Fixed declaration: no editor contents, reproducible after response loss.
        fun declaration(version: Long) = "Studio delivery v$version · submitted for review, not accepted"
        fun submitArgs(version: Long) = buildJsonObject {
            put("expected_revision", version); put("summary", declaration(version))
        }

        fun deliveryMatches(value: JsonObject, project: String, version: Long, revision: String): Boolean {
            AlbpSchema.method("delivery.status").result(value)
            val snap = value.obj("snapshot")
            return value.text("state") == "SUBMITTED" && snap.text("project_id") == project &&
                snap.number("revision") == version && snap.text("revision_id") == revision
        }

        fun checkpointArgs(version: Long) = buildJsonObject {
            put("expected_revision", version); put("note", "Studio checkpoint")
        }
        private const val MAX = 512 * 1024

        // Decode the original bytes before any generic JSON map can discard duplicate keys.
        fun proposal(raw: String, options: Set<String>): JsonObject {
            require(raw.length <= 8192 && Charsets.UTF_8.newEncoder().canEncode(raw))
            val envelope = AlbpJson.read(raw.toByteArray())
            require(envelope.keys == setOf("intent"))
            val i = envelope.obj("intent")
            require(i.keys == setOf("workspace_type", "reason", "duration_ms", "allow_rebind",
                "requested_operations", "requested_capabilities") && i["workspace_type"] == JsonPrimitive("TEXT"))
            val reason = i.text("reason")
            val duration = i.number("duration_ms")
            require(i["duration_ms"] == JsonPrimitive(duration) && i["reason"] == JsonPrimitive(reason) &&
                validInput(reason, duration) && reason.none { it.isISOControl() || Character.getType(it) == Character.FORMAT.toInt() } &&
                i["allow_rebind"] in listOf(JsonPrimitive(true), JsonPrimitive(false)))
            fun entries(key: String): Set<String> {
                val items = i.getValue(key).jsonArray
                val names = items.map { require(it.jsonPrimitive.isString); it.jsonPrimitive.content }.toSet()
                require(names.isNotEmpty() && names.size == items.size)
                return names
            }
            val ops = entries("requested_operations")
            require(options.containsAll(ops) && ops.all { it in resources } &&
                entries("requested_capabilities") == ops.map { resources.getValue(it) }.toSet())
            return i
        }

        fun confirmedProposal(intent: JsonObject) = Action.Request(UUID.randomUUID(), intent.text("reason"),
            intent.number("duration_ms"), intent.getValue("requested_operations").jsonArray.map { it.jsonPrimitive.content }.toSet(),
            intent["allow_rebind"] == JsonPrimitive(true))

        fun proposalCapabilities(options: Set<String>) = options.associateWith { resources.getValue(it) }

        fun requestScope(local: Local, caps: JsonObject): Set<String> {
            if (!local.allows("workspace_request") || JsonPrimitive("workspace_request") !in caps.getValue("tools").jsonArray)
                return emptySet()
            return resources.filter { (name, cap) -> local.allows(name) && cap in local.capabilities &&
                JsonPrimitive(cap) in caps.getValue("capabilities").jsonArray && (name !in manual || negotiated(name, caps)) }.keys
        }

        fun projectScope(policy: Local, caps: JsonObject, grant: JsonObject, project: JsonObject,
                         ctx: JsonObject, listed: Set<String>, now: Long): Set<String> {
            if (grant["binding"] != ctx || grant.text("resource_type") != "PROJECT" ||
                grant.text("resource_id") != project.text("project_id") || grant.text("state") != "ACTIVE" ||
                grant.number("valid_until") <= now || grant.number("grant_generation") <= 0) return emptySet()
            val writable = project.text("state") == "ACTIVE" && "pause_fence" !in project
            return resources.filter { (name, cap) -> name in listed && policy.allows(name) &&
                (writable || cap == "source.read" || cap == "source.search") && negotiated(name, caps) && cap in policy.capabilities &&
                JsonPrimitive(cap) in caps.getValue("capabilities").jsonArray &&
                JsonPrimitive(name) in caps.getValue("tools").jsonArray &&
                JsonPrimitive(name) in grant.getValue("allowed_operations").jsonArray }.keys
        }

        fun relist(run: StudioRun, route: PairRoute, ctx: JsonObject, policy: Local, initialized: Boolean,
                   active: () -> Boolean, exchange: (String, JsonObject, () -> Boolean) -> JsonObject,
                   post: Post? = null): Set<String> {
            val permit = Catalog(run, route, ctx, policy.copy(requestRef = null, target = null), active, exchange)
            val client = AlbpMcp(run, route, permit, permit, post, System::nanoTime)
            client.initialized = initialized
            var page: Set<String>? = null
            val response = client.guarded(ctx, null, null) { page = it }
            check(response.status == Status.ACCEPTED && active())
            return requireNotNull(page)
        }

        fun sourceCall(run: StudioRun, route: PairRoute, ctx: JsonObject, policy: Local,
                       grant: JsonObject, project: JsonObject, action: Action, journal: Journal,
                       active: () -> Boolean, exchange: (String, JsonObject, () -> Boolean) -> JsonObject,
                       post: Post? = null, preview: EditPreview? = null, consume: (String) -> Unit): Response {
            val version = project.number("revision")
            val target = Target(project.text("project_id"), grant.text("grant_id"), grant.number("grant_generation"))
            val ok = when (action) {
                is Action.Edit -> action.version == version && preview != null && preview.matches(action) &&
                    project.text("state") == "ACTIVE" && "pause_fence" !in project
                is Action.Search -> action.version == version && queryAllowed(action.query)
                is Action.Submit -> action.version == version && project["revision_id"] == JsonPrimitive(action.revisionId) &&
                    project.text("state") == "ACTIVE" && "pause_fence" !in project
                is Action.Checkpoint -> action.version == version && project["revision_id"] == JsonPrimitive(action.revisionId) &&
                    project.text("state") == "ACTIVE" && "pause_fence" !in project
                is Action.Files -> true
                is Action.Read -> action.version == version && pathAllowed(action.filename)
                is Action.Write -> action.version == version && pathAllowed(action.filename) && validDraft(action.text) &&
                    project.text("state") == "ACTIVE" && "pause_fence" !in project
                else -> false
            }
            if (!ok || grant["resource_id"] != project["project_id"] || grant["binding"] != ctx) return Response(Status.DENIED)
            val base = Catalog(run, route, ctx, policy.copy(requestRef = null, target = target), active, exchange)
            val permit = Ready(base, action, grant, journal)
            val client = AlbpMcp(run, route, permit, permit, post, System::nanoTime)
            client.initialized = true
            val reply = client.guarded(ctx, action, consume) {}
            if (reply.status == Status.ACCEPTED && action is Action.Files && reply.result?.number("version") != version)
                return Response(Status.DENIED)
            return reply
        }

        fun pathAllowed(path: String): Boolean {
            val leaf = path.substringAfterLast('/')
            return path.length in 1..256 && path.split('/').all {
                it.matches(Regex("[A-Za-z0-9_+-][A-Za-z0-9_+.-]*")) && ".." !in it && !it.endsWith('.')
            } && (leaf in setOf("Makefile", "Dockerfile", "LICENSE") || leaf.substringAfterLast('.', "").lowercase() in
                "txt md rst java kt kts gradle groovy aidl xml json jsonl yaml yml toml properties ini cfg conf csv tsv sql proto c cc cpp cxx h hh hpp hxx inl ipp cmake mk m mm swift go rs py pyi js jsx ts tsx mjs cjs html htm css scss vue sh bash lua rb php cs dart scala pl pro smali glsl vert frag".split(' '))
        }

        fun validDraft(text: String) = text.length <= 8192 && text.codePointCount(0, text.length) <= 4096 &&
            '\u0000' !in text && Charsets.UTF_8.newEncoder().canEncode(text)

        fun validInput(reason: String, duration: Long) = duration in 1L..28_800_000L &&
            reason.isNotBlank() && reason.any { it > ' ' } && '\u0000' !in reason && reason.length <= 1024 &&
            Charsets.UTF_8.newEncoder().canEncode(reason) && reason.toByteArray().size <= 1024

        // No directory, read or project mutation handle escapes this one-shot entry point.
        fun first(run: StudioRun, route: PairRoute, lease: FirstLease, ctx: JsonObject, action: Action.Request) =
            AlbpMcp(run, route, lease, lease, null, System::nanoTime).execute(ctx, action)

        // An advertised method alone cannot enable the native adapter.
        private const val E2_AVAILABLE = false
        fun native(run: StudioRun, route: PairRoute, lease: Lease, db: AlbpInbox): AlbpMcp? =
            if (!E2_AVAILABLE) null else AlbpMcp(run, route, lease, object : Journal {
                override fun request(run: StudioRun, ref: UUID) = db.operations(run).singleOrNull {
                    it.revision.ref == ref && it.revision.change == AlbpInbox.Change.REQUEST &&
                        it.phase == AlbpInbox.Phase.COMMITTED && it.receipt != null
                }?.request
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
    private var initialized = false
    private var epoch: Long? = null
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

    private fun filename(name: String) = valid(pathAllowed(name) || name.matches(Regex("[A-Za-z0-9_-][A-Za-z0-9_.-]{0,254}")))
    private fun source(s: String) = valid(s.length <= 65536 && Charsets.UTF_8.newEncoder().canEncode(s) &&
        s.toByteArray().size <= 65536)

    private fun typed(action: Action): JsonObject = buildJsonObject {
        when (action) {
            is Action.Files, is Action.RequestStatus -> Unit
            is Action.Search -> { valid(queryAllowed(action.query)); put("query", action.query) }
            is Action.Submit -> submitArgs(action.version).forEach { (k, v) -> put(k, v) }
            is Action.Checkpoint -> checkpointArgs(action.version).forEach { (k, v) -> put(k, v) }
            is Action.Read -> {
                filename(action.filename)
                valid(action.offset in 0L..9007199254740991L && action.limit in 1..4096)
                valid(action.offset == 0L || action.version != null)
                put("filename", action.filename); put("offset", action.offset); put("limit", action.limit)
                action.version?.let { valid(it in 1L..9007199254740991L); put("version", it) }
            }
            is Action.Write -> {
                filename(action.filename); source(action.text)
                valid(action.version in 1L..9007199254740991L)
                put("filename", action.filename); put("version", action.version); put("text", action.text)
            }
            is Action.Request -> {
                valid(validInput(action.reason, action.duration))
                AlbpSchema.string(JsonPrimitive(action.reason))
                putJsonObject("intent") {
                    put("workspace_type", "TEXT"); put("reason", action.reason); put("duration_ms", action.duration)
                    put("allow_rebind", action.migrate)
                    valid(action.requested.isNotEmpty() && action.requested.all { it in resources })
                    putJsonArray("requested_operations") { action.requested.forEach { add(it) } }
                    putJsonArray("requested_capabilities") {
                        action.requested.map { resources.getValue(it) }.distinct().sorted().forEach { add(it) }
                    }
                }
            }
            is Action.Edit -> {
                filename(action.filename)
                valid(action.version in 1L..9007199254740991L && action.anchor.isNotEmpty())
                for (s in listOf(action.anchor, action.replacement)) {
                    source(s)
                }
                put("filename", action.filename); put("version", action.version)
                put("anchor", action.anchor); put("replacement", action.replacement)
            }
        }
    }

    private class Auth : Exception()
    private class Business : Exception()

    // Only names leave discovery. A snapshot is never accepted as execution authority.
    fun directory(ctx: JsonObject): Set<String> {
        var names = emptySet<String>()
        val reply = guarded(ctx, null, null) { names = java.util.Collections.unmodifiableSet(it.toMutableSet()) }
        return if (reply.status == Status.ACCEPTED) names else emptySet()
    }

    fun execute(ctx: JsonObject, action: Action) = guarded(ctx, action, null) {}

    // Dedicated native consumer, not a serializable tool result.
    fun read(ctx: JsonObject, action: Action.Read, consume: (String) -> Unit) = guarded(ctx, action, consume) {}

    private fun guarded(ctx: JsonObject, action: Action?, consume: ((String) -> Unit)?,
                        publish: (Set<String>) -> Unit): Response {
        if (!busy.compareAndSet(false, true)) return Response(Status.DENIED)
        try {
            if (stopped) return Response(Status.DENIED)
            return perform(AlbpJson.read(AlbpJson.write(ctx)), action, consume, publish)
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

    private fun perform(ctx: JsonObject, action: Action?, consume: ((String) -> Unit)?,
                        publish: (Set<String>) -> Unit): Response {
        AlbpSchema.ctx(ctx)
        val denied = Response(Status.DENIED)
        // Only the WORKER profile has a new-source intent. No review impersonation.
        val worker = run.scope.principalType == "WORKER"
        if (!worker && action != null && action !is Action.RequestStatus) return denied
        var claim: AlbpInbox.Operation? = null
        val first = lease is FirstLease
        val catalog = lease is Catalog
        if (catalog && (!worker || action != null || run.phase != LocalPhase.WAITING_WORKSPACE)) return denied
        val ready = lease as? Ready
        if (ready != null && (!worker || action !== ready.selected || run.phase != LocalPhase.WAITING_WORKSPACE)) return denied
        if (first && !catalog && ready == null && (action !is Action.Request || run.phase != LocalPhase.REGISTERED)) return denied
        fun connected() = (first || run.phase == LocalPhase.CREATED) && route.peer == run.scope.owner.peer &&
            route.accepts(lease) && lease.online(run, route, ctx) && journal.current(run, claim)
        if (!connected() || (bound != null && bound != ctx)) {
            if (initialized) stopped = true
            return denied
        }
        val local = lease.local(run, ctx)?.snapshot() ?: return denied
        if (local.epoch < 1 || (epoch != null && epoch != local.epoch)) return denied
        fun current() = connected() && lease.local(run, ctx) == local
        val preparedArgs = if (ready == null) action?.let { typed(it) } else null
        fun lookup(method: String, params: JsonObject): JsonObject {
            valid(current())
            if (lease is FirstLease) return lease.checked(method, params, ::current)
            val reply = AlbpClient.exchange(lease, method, params) as AlbpClient.Outcome.Reply
            valid(current())
            return reply.body.obj("result")
        }
        val caps = lookup("bridge.capabilities", empty)
        val port = caps.number("mcp_port")
        if (port !in 1024L..65535L || caps.text("mcp_path") != PATH || (endpoint != null && endpoint != port)) return denied
        val methods = caps.getValue("methods").jsonArray
        if (listOf("call.issue", "context.status").any { JsonPrimitive(it) !in methods }) return denied
        fun contextStatus() = lookup("context.status", buildJsonObject { put("context_id", ctx.text("context_id")) })
        val context = contextStatus()
        if (context["ctx"] != ctx || context["identity"] != identity() || context.text("state") !in setOf("REGISTERED", "BOUND")) return denied
        if (ready != null && context.getValue("request_ids").jsonArray.isNotEmpty()) return denied
        fun ownRequest() = ready?.authority?.text("request_id") ?: local.requestRef?.let { journal.request(run, it) }
            ?.takeIf { JsonPrimitive(it) in context.getValue("request_ids").jsonArray }
        val own = ownRequest()
        val target = local.target
        fun grantStatus(id: String) = lookup("grant.status", buildJsonObject { put("grant_id", id) })
        val grant = if (worker && own != null && target != null && context.text("state") == "BOUND" &&
            JsonPrimitive("grant.status") in methods && JsonPrimitive(target.grant) in context.getValue("grant_ids").jsonArray) {
            grantStatus(target.grant).takeIf { row ->
                row.number("grant_generation") == target.generation && row["binding"] == ctx &&
                    row.text("resource_type") == "PROJECT" && row.text("resource_id") == target.project &&
                    row.text("request_id") == own && row.text("state") == "ACTIVE" &&
                    row.number("valid_until") > System.currentTimeMillis()
            }
        } else null
        fun supported(name: String) = local.allows(name) && JsonPrimitive(name) in caps.getValue("tools").jsonArray
        fun capable(name: String) = name in local.capabilities && JsonPrimitive(name) in caps.getValue("capabilities").jsonArray
        val requestable = requestScope(local, caps)
        val candidates = buildSet<String> {
            if (worker && supported("workspace_request") && requestable.isNotEmpty()) add("workspace_request")
            if (own != null && supported("workspace_request_status")) add("workspace_request_status")
            if (grant != null) {
                val allowed = grant.getValue("allowed_operations").jsonArray
                for ((tool, cap) in resources) {
                    if (supported(tool) && capable(cap) && JsonPrimitive(tool) in allowed &&
                        (tool !in manual || ready != null && negotiated(tool, caps))) add(tool)
                }
            }
        }
        if (!catalog && candidates.isEmpty() || (action != null && action.name !in candidates)) return denied
        if (action?.grant != null && (target == null || action.grant != target.grant ||
            action.project != target.project || action.generation != target.generation)) return denied
        val resource = grant.takeIf { action?.grant != null }
        fun live() = current() && ownRequest() == own &&
            (grant == null || grant.number("valid_until") > System.currentTimeMillis()) &&
            (action == null || lease.permits(run, ctx, action, resource))
        fun confirmed() = live() && lookup("bridge.capabilities", empty) == caps && contextStatus() == context &&
            (grant == null || grantStatus(grant.text("grant_id")) == grant) && live()
        if (!live()) return denied
        bound = ctx; endpoint = port; epoch = local.epoch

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
                put("ctx", ctx); put("tool", if (method == CALL) requireNotNull(action).name else method)
                put("body_sha256", MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) })
                if (method == CALL) {
                    resource?.let { put("grant_id", it.text("grant_id")); put("grant_generation", it.number("grant_generation")) }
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

        if (!initialized) {
            val hello = rpc(INIT, buildJsonObject {
                put("protocolVersion", VERSION); put("capabilities", empty)
                putJsonObject("clientInfo") { put("name", "Studio"); put("version", "1") }
            })
            valid(hello["protocolVersion"] == JsonPrimitive(VERSION) && hello.obj("capabilities")["tools"] is JsonObject)
            hello.obj("serverInfo").let { AlbpSchema.string(it.getValue("name")); AlbpSchema.string(it.getValue("version")) }
            rpc(NOTICE)
            initialized = true
        }
        val page = rpc(LIST)
        valid(page.keys == setOf("tools"))
        val names = page.getValue("tools").jsonArray.map {
            val tool = it.jsonObject
            AlbpSchema.string(tool.getValue("name"))
            valid(tool.obj("inputSchema")["type"] == JsonPrimitive("object"))
            tool.text("name")
        }
        valid(names.distinct().size == names.size)
        val available = candidates.intersect(names.toSet()).toMutableSet()
        if (action is Action.Request && !requestable.containsAll(action.requested)) return denied
        if (!confirmed()) return denied
        if (action == null) {
            publish(if (catalog) names.toSet() else available)
            return Response(Status.ACCEPTED)
        }
        if (ready != null && action is Action.Edit && "lab_read" !in available) return denied
        if (action.name !in available) return denied
        val args = preparedArgs ?: typed(action)
        action.ref?.let { ref ->
            val change = when (action) {
                is Action.Request -> AlbpInbox.Change.REQUEST
                is Action.Write -> AlbpInbox.Change.WRITE
                is Action.Edit -> AlbpInbox.Change.EDIT
                is Action.Submit -> AlbpInbox.Change.SUBMIT
                is Action.Checkpoint -> AlbpInbox.Change.CHECKPOINT
                else -> return denied
            }
            val semantic = buildJsonArray {
                add(route.studio); add(route.peer.instance); add(route.pairing); add(route.peer.generation)
                add(identity()); add(ctx); add(action.name); action.grant?.let { add(it) }; action.project?.let { add(it) }
                action.generation?.let { add(it) }; add(args)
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
                when (action) {
                    is Action.Request -> {
                        put("request_id", requireNotNull(claim?.request))
                        put("intent", args.obj("intent"))
                    }
                    is Action.RequestStatus -> put("request_id", requireNotNull(own))
                    else -> args.forEach { (key, value) -> put(key, value) }
                }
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
            is Action.Submit -> valid(deliveryMatches(value, requireNotNull(action.project), action.version,
                action.revisionId) && confirmed())
            is Action.Checkpoint -> {
                AlbpSchema.method("snapshot.status").result(value)
                valid(value.text("project_id") == action.project && value.number("revision") == action.version &&
                    value.text("revision_id") == action.revisionId && confirmed())
            }
            is Action.Search -> {
                val hit = AlbpSchema.fields("filename" to AlbpSchema.string, "line" to AlbpSchema.generation)
                AlbpSchema.fields("version" to AlbpSchema.generation, "hits" to AlbpSchema.list(hit, 40))(value)
                val rows = value.getValue("hits").jsonArray
                valid(value.number("version") == action.version && rows.distinct().size == rows.size)
                val body = rows.joinToString("\n") {
                    val path = it.jsonObject.text("filename")
                    valid(pathAllowed(path))
                    "$path : ${it.jsonObject.number("line")}"
                }
                valid(confirmed())
                consume?.invoke(when (rows.size) {
                    0 -> "无匹配"
                    40 -> "达到 40 行上限，可能截断；请缩小搜索范围。\n$body"
                    else -> "匹配 ${rows.size} 行\n$body"
                })
                return Response(Status.ACCEPTED, JsonObject(value - "hits"))
            }
            is Action.Files -> AlbpSchema.fields("version" to AlbpSchema.generation, "files" to AlbpSchema.list(AlbpSchema.string))(value)
            is Action.Read -> {
                AlbpSchema.fields("version" to AlbpSchema.generation, "nextOffset?" to AlbpSchema.n,
                    "text" to { element: JsonElement ->
                        valid(element is JsonPrimitive && element.isString)
                        source(element.jsonPrimitive.content)
                    })(value)
                val text = value.text("text")
                val count = text.codePointCount(0, text.length)
                valid(count <= action.limit && (action.version == null || action.version == value.number("version")))
                if ("nextOffset" in value) valid(count > 0 && value.number("nextOffset") == action.offset + count)
                valid(confirmed())
                consume?.invoke(text)
                return Response(Status.ACCEPTED, JsonObject(value - "text"))
            }
            is Action.Request, is Action.RequestStatus -> {
                AlbpSchema.method("request.status").result(value)
                if (action is Action.Request) valid(value.text("request_id") == claim?.request && value["intent"] == args["intent"])
                else valid(value.text("request_id") == own && confirmed())
                valid(value["requester"] == ctx && value["beneficiary"] == ctx && (value["effective_beneficiary"] ?: ctx) == ctx)
            }
            is Action.Edit, is Action.Write -> {
                AlbpSchema.method("receipt.get").result(value)
                valid(("request_id" !in value || value.text("request_id") == own) &&
                    ("decision_id" !in value || value["decision_id"] == resource?.get("decision_id")) &&
                    value.text("operation_id") == claim?.id && ("project_id" !in value || value.text("project_id") == action.project) &&
                    ("grant_id" !in value || value.text("grant_id") == action.grant) && ("context_id" !in value || value["context_id"] == ctx["context_id"]))
            }
        }
        valid(if (action is Action.Files) confirmed() else live())
        // Not a ledger transition: mutations still require independent reconciliation.
        return Response(Status.ACCEPTED, value)
    }
}

// Ephemeral UI value. No generated toString/copy or durable source text.
internal class EditPreview private constructor(val filename: String, val version: Long, val page: RestrictedPage,
    val anchor: String, val replacement: String, val after: String, val position: Int) {
    fun matches(action: AlbpMcp.Action.Edit) = action.filename == filename && action.version == version &&
        action.anchor == anchor && action.replacement == replacement

    fun verified(revision: Long, read: RestrictedPage) = revision == version + 1 && read.files == null &&
        read.filename == filename && read.offset == 0L && read.next == null && read.body == after

    companion object {
        fun prepare(page: RestrictedPage, revision: Long, anchor: String, replacement: String): EditPreview? {
            if (page.tool != "lab_read" || page.localSlice || page.files != null || page.offset != 0L || page.next != null || !AlbpMcp.pathAllowed(page.filename) ||
                revision !in 1L until 2147483647L || anchor.isEmpty() || anchor == replacement ||
                !AlbpMcp.validDraft(page.body) || !AlbpMcp.validDraft(anchor) || !AlbpMcp.validDraft(replacement)) return null
            val start = page.body.indexOf(anchor)
            if (start < 0 || page.body.indexOf(anchor, start + 1) >= 0) return null
            val after = page.body.replaceRange(start, start + anchor.length, replacement)
            if (!AlbpMcp.validDraft(after)) return null
            return EditPreview(page.filename, revision, page, anchor, replacement, after, page.body.codePointCount(0, start))
        }
    }
}
