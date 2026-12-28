package me.rerere.rikkahub.data.agentlab

import kotlinx.serialization.json.*

// Contract 02, not registry abbreviations. Rules apply to parsed values only.
internal typealias Rule = (JsonElement) -> Unit
internal fun JsonObject.text(key: String) = getValue(key).jsonPrimitive.content
internal fun JsonObject.number(key: String) = text(key).toLong()
internal fun JsonObject.obj(key: String) = getValue(key).jsonObject

internal object AlbpSchema {
    private val identifier = Regex("[A-Za-z0-9_-]{1,96}")
    val id: Rule = { valid(it is JsonPrimitive && it.isString && identifier.matches(it.content)) }
    val string: Rule = { valid(it is JsonPrimitive && it.isString && it.content.toByteArray().size <= 1024) }
    val bool: Rule = { valid(it is JsonPrimitive && !it.isString && it.booleanOrNull != null) }
    val n: Rule = { valid(it is JsonPrimitive && !it.isString && it.longOrNull != null) }
    val generation: Rule = { n(it); valid(it.jsonPrimitive.long >= 1) }
    val limit: Rule = { generation(it); valid(it.jsonPrimitive.long <= 32) }
    fun one(names: String): Rule = { string(it); valid(it.jsonPrimitive.content in names.split(' ')) }
    fun list(rule: Rule, max: Int = 64): Rule = {
        valid(it is JsonArray && it.size <= max)
        it.jsonArray.forEach(rule)
    }
    fun fields(vararg specs: Pair<String, Rule>): Rule = { element ->
        valid(element is JsonObject)
        val data = element.jsonObject
        var seen = 0
        for ((name, rule) in specs) {
            val value = data[name.removeSuffix("?")]
            if (value == null) valid(name.endsWith('?')) else {
                rule(value)
                seen++
            }
        }
        valid(seen == data.size)
    }
    val version: Rule = { valid(it == JsonPrimitive("ALBP/1"), "UNSUPPORTED_VERSION") }
    const val PROFILE = "1-draft2"
    val profile: Rule = { valid(it == JsonPrimitive(PROFILE), "UNSUPPORTED_PROFILE") }
    val objectOnly: Rule = { valid(it is JsonObject) }
    val ctx = fields("context_id" to id, "context_generation" to generation)
    val identity = fields(
        "assistant_id" to id, "conversation_id" to id, "parent_conversation_id?" to id,
        "task_id" to id, "run_id" to id, "principal_type" to one("CONTROLLER WORKER REVIEWER"),
        "task_generation" to generation, "policy_generation" to generation,
    )
    private val binary: Rule = {
        string(it)
        val value = it.jsonPrimitive.content
        val decoded = try {
            java.util.Base64.getUrlDecoder().decode(value)
        } catch (_: IllegalArgumentException) {
            throw AlbpFault("INVALID_ARGUMENT")
        }
        valid(decoded.isNotEmpty() && java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(decoded) == value)
    }
    private val challenge: Rule = { binary(it); valid(it.jsonPrimitive.content.length == 43) }
    private val ref: Rule = {
        val base = arrayOf("kind" to one("REQUEST GRANT PROJECT DELIVERY REVIEW TASK OPERATION CONTEXT PAIRING"),
            "id" to id, "generation" to generation, "state" to string)
        valid(it is JsonObject)
        val row = it.jsonObject
        if (row["kind"] == JsonPrimitive("TASK") && row["state"] != JsonPrimitive("REMOVED")) {
            fields(*base, "task_generation" to generation, "run_id" to id, "stopped" to bool)(it)
        } else fields(*base)(it)
        val states = when (row.text("kind")) {
            "REQUEST" -> "PENDING APPROVED PROVISIONING PROVISIONING_FAILED READY REJECTED EXPIRED CANCELLED"
            "GRANT" -> "ACTIVE SUSPENDED EXPIRED REVOKED"
            "PROJECT" -> "ACTIVE PAUSED FROZEN"
            "DELIVERY" -> "SUBMITTED WITHDRAWN"
            "REVIEW" -> "PENDING SUBMITTED CANCELLED"
            "OPERATION" -> "PENDING COMMITTED FAILED UNKNOWN"
            "CONTEXT" -> "REGISTERED BOUND INVALIDATED"
            "PAIRING" -> "PENDING PAIRED EXPIRED REVOKED"
            else -> null // task.status uses free text
        }
        if (states != null) one("$states REMOVED")(row.getValue("state"))
    }
    private val project = fields("workspace_id" to id, "project_id" to id, "revision_id" to id,
        "revision" to generation, "state_generation" to generation, "state" to one("ACTIVE PAUSED FROZEN"))
    private val snapshot = fields("snapshot_id" to id, "project_id" to id, "revision_id" to id,
        "revision" to generation, "created_at" to n)
    private val delivery = fields("delivery_id" to id, "snapshot" to snapshot, "receipt_id" to id,
        "state" to one("SUBMITTED WITHDRAWN"))
    private val report = fields("coverage" to one("FULL PARTIAL EXCERPT NONE"), "compiled" to bool,
        "executed" to bool, "tests" to one("NONE PARTIAL FULL"),
        "verdict" to one("PASS CONDITIONAL FAIL INCONCLUSIVE"), "summary" to string)
    private val review = fields("review_id" to id, "review_group_id" to id, "delivery_id" to id,
        "reviewer" to ctx, "state" to one("PENDING SUBMITTED CANCELLED"), "snapshot_id" to id, "report?" to report)
    private val tool: Rule = { op ->
        string(op)
        valid(op.jsonPrimitive.content.isNotBlank() && op.jsonPrimitive.content.none { it in "*?[]" })
    }
    private val intent = fields(
        "workspace_type" to one("ANDROID JAVA KOTLIN CPP PYTHON WEB TEXT"), "workspace_id?" to id,
        "project_id?" to id, "snapshot_id?" to id, "review_id?" to id,
        "requested_capabilities" to list(one("source.read source.search source.create source.edit source.move source.batch " +
            "project.create project.snapshot project.freeze project.restore_copy delivery.submit review.read review.submit " +
            "template.android template.java template.cpp template.python build.android build.java build.cpp " +
            "runtime.python runtime.native runtime.jvm isolation.filesystem isolation.process isolation.network")),
        "requested_operations" to list(tool), "reason" to string, "duration_ms" to n, "allow_rebind" to bool,
    )
    private val record = fields(
        "request_id" to id, "request_version" to generation, "requester" to ctx, "beneficiary" to ctx, "effective_beneficiary?" to ctx, "intent" to intent,
        "state" to one("PENDING APPROVED PROVISIONING PROVISIONING_FAILED READY REJECTED EXPIRED CANCELLED"),
        "expires_at" to n, "workspace_id?" to id, "project_id?" to id, "grant_id?" to id, "decision_id?" to id,
    )
    private val decision: Rule = { value ->
        fields("decision_id" to id, "request_id" to id, "request_version" to generation, "beneficiary" to ctx,
            "decision" to one("APPROVE REJECT"), "authority" to one("USER PREAUTHORIZED"), "policy_id?" to id,
            "allowed_operations" to list(tool), "valid_until" to n, "allow_rebind" to bool)(value)
        val p = value.jsonObject
        if (p.text("authority") == "PREAUTHORIZED") valid("policy_id" in p)
        if (p.text("decision") == "REJECT") valid(p.getValue("allowed_operations").jsonArray.isEmpty() &&
            p.number("valid_until") == 0L && p["allow_rebind"] == JsonPrimitive(false))
    }
    private val grant = fields(
        "grant_id" to id, "grant_generation" to generation, "request_id" to id, "decision_id" to id,
        "resource_type" to one("WORKSPACE PROJECT SNAPSHOT FROZEN_REVISION"), "resource_id" to id,
        "allowed_operations" to list(tool), "state" to one("ACTIVE SUSPENDED EXPIRED REVOKED"),
        "valid_until" to n, "allow_rebind" to bool, "binding?" to ctx,
    )
    private val receipt = fields(
        "receipt_id" to id, "operation_id" to id, "committed_at" to n, "project_id?" to id,
        "revision_id?" to id, "revision?" to generation, "snapshot_id?" to id, "delivery_id?" to id,
        "review_id?" to id, "request_id?" to id, "grant_id?" to id, "context_id?" to id, "decision_id?" to id,
    )
    const val LAST_SEQUENCE = 9007199254740990L
    private val water: Rule = { n(it); valid(it.jsonPrimitive.long <= LAST_SEQUENCE) }
    private val stream: Rule = {
        fields("stream_id" to id, "high_water" to water, "oldest_available" to n,
            "state" to one("OPEN SEALED"), "event_types" to list(string), "acked_through" to water)(it)
        val row = it.jsonObject
        val high = row.number("high_water")
        valid(row.number("acked_through") <= high)
        valid(high < LAST_SEQUENCE || row.text("state") == "SEALED")
        valid(row.number("oldest_available") in 1L..(high + 1))
    }
    private val operation: Rule = {
        fields("state" to one("PENDING COMMITTED FAILED UNKNOWN"), "receipt_id?" to id, "error_code?" to string)(it)
        if (it.jsonObject.text("state") == "COMMITTED") valid("receipt_id" in it.jsonObject)
    }
    private val event = fields(
        "protocol_version" to version, "event_id" to id, "event_type" to string, "source" to one("STUDIO LAB"),
        "source_instance_id" to id, "target_instance_id" to id, "pairing_id" to id,
        "pairing_generation" to generation, "stream_id" to id, "sequence" to generation, "created_at" to n,
        "expires_at?" to n, "correlation_id" to id, "causation_id?" to id, "task_id?" to id,
        "run_id?" to id, "operation_id?" to id, "request_id?" to id, "workspace_id?" to id,
        "project_id?" to id, "revision_id?" to id, "grant_id?" to id, "grant_generation?" to generation,
        "snapshot_id?" to id, "delivery_id?" to id, "review_id?" to id, "receipt_id?" to id, "payload" to objectOnly,
    )
    private val eventFields = buildMap<String, List<String>> {
        fun group(names: String, vararg keys: String) {
            names.split(' ').forEach { put(it, keys.toList()) }
        }
        group("workspace.requested approval.requested approval.approved approval.rejected approval.expired workspace.provisioning_failed", "request_id")
        group("workspace.ready", "request_id", "workspace_id", "project_id")
        group("grant.issued grant.revoked grant.expired grant.suspended grant.rebound", "grant_id", "grant_generation")
        group("project.changed project.paused project.resumed project.frozen", "project_id", "revision_id")
        group("snapshot.created", "project_id", "revision_id", "snapshot_id")
        group("delivery.submitted delivery.withdrawn", "delivery_id", "snapshot_id")
        group("review.requested review.completed review.access_revoked", "review_id", "delivery_id")
        group("operation.committed", "operation_id", "receipt_id")
        group("operation.failed", "operation_id")
        group("context.invalidated pairing.revoked reconcile.required")
        group("task.interrupted task.cancelled task.completed", "task_id", "run_id")
    }
    private val system = setOf("pairing.revoked", "reconcile.required")
    private val local = setOf("project.changed", "project.paused", "project.resumed", "project.frozen", "snapshot.created")
    // Whether an operation caused a non-operation event needs authoritative business context.
    // Unknown types fail closed for reconciliation; decoding never advances a frontier.
    fun page(request: JsonObject, result: JsonObject) {
        val params = request.obj("params")
        val events = result.getValue("events").jsonArray
        valid(events.size.toLong() <= params.number("limit"))
        var cursor = params.number("after_sequence")
        val high = result.number("high_water")
        valid(cursor <= high, "STREAM_GAP")
        val ids = mutableSetOf<String>()
        for (entry in events) {
            val e = entry.jsonObject
            val type = e.text("event_type")
            val required = eventFields[type] ?: throw AlbpFault("UNSUPPORTED_CAPABILITY")
            valid(e.keys.containsAll(required))
            val source = e.text("source")
            valid(source != request.text("source"))
            valid(type in system || (source == "STUDIO") == type.startsWith("task."))
            valid(("task_id" in e) == ("run_id" in e))
            val payload = e.obj("payload")
            when {
                type.startsWith("task.") -> fields("task_generation" to generation)(payload)
                type == "context.invalidated" -> fields("context_id" to id)(payload)
                type in local -> {
                    fields("local?" to bool)(payload)
                    if ("task_id" !in e) valid(payload["local"] == JsonPrimitive(true))
                }
                else -> fields()(payload)
            }
            if (type !in system && type !in local) valid("task_id" in e)
            valid(ids.add(e.text("event_id")), "EVENT_CONFLICT")
            valid(e.number("sequence") == cursor + 1, "STREAM_GAP")
            cursor++
            valid(e["source_instance_id"] == request["target_instance_id"] && e["target_instance_id"] == request["source_instance_id"])
            valid(e["pairing_id"] == request["pairing_id"] && e["pairing_generation"] == request["pairing_generation"])
            valid(e["stream_id"] == params["stream_id"] && e.number("sequence") <= result.number("high_water"))
        }
        val more = result.getValue("has_more").jsonPrimitive.boolean
        valid(more == (cursor < high) && (!more || events.isNotEmpty()), "STREAM_GAP")
    }

    private fun rows(o: JsonObject, key: String) = o.getValue(key).jsonArray.map { it.jsonObject }
    private val rebind: Rule = {
        fields("previous" to ctx, "next" to ctx,
            "grants" to list(fields("grant_id" to id, "expected_grant_generation" to generation,
                "expected_revision?" to generation)),
            "pending" to list(fields("request_id" to id, "request_version" to generation)))(it)
        val p = it.jsonObject
        valid(p.obj("previous")["context_id"] != p.obj("next")["context_id"])
        val grants = rows(p, "grants").map { row -> row.text("grant_id") }
        val pending = rows(p, "pending").map { row -> row.text("request_id") }
        valid(grants.isNotEmpty() || pending.isNotEmpty())
        for (ids in listOf(grants, pending)) valid(ids == ids.distinct().sorted())
        // Completeness and which grants require expected_revision depend on Lab's records.
    }
    fun checkMove(p: JsonObject, result: JsonObject) {
        for (key in listOf("previous", "next")) {
            val before = p.obj(key)
            val after = result.obj(key)
            valid(after["context_id"] == before["context_id"] &&
                after.number("context_generation") == before.number("context_generation") + 1)
        }
        val expected = rows(p, "grants").associate { it.text("grant_id") to it.number("expected_grant_generation") + 1 }
        val actual = rows(result, "grants")
        valid(actual.size == expected.size && actual.associate { it.text("grant_id") to it.number("grant_generation") } == expected)
        valid(rows(p, "pending").map { it.text("request_id") }.toSet() ==
            result.getValue("request_ids").jsonArray.map { it.jsonPrimitive.content }.toSet())
    }
    val recoveryMethods = setOf("context.binding_status", "context.resolve_rebind", "context.resume_binding")
    private val moves = list(fields("grant_id" to id, "expected_grant_generation" to generation,
        "expected_revision?" to generation))
    private val requests = list(fields("request_id" to id, "request_version" to generation))
    private val binding: Rule = { value ->
        fields("task_id" to id, "latest" to ctx, "latest_task_generation" to generation, "owner?" to ctx,
            "binding_generation" to n, "state" to one("EMPTY BOUND RECOVERING STOPPED BLOCKED"),
            "grants" to moves, "pending" to requests, "unbound_attempts" to list(ctx),
            "last_operation_id?" to id, "unresolved_operation_id?" to id)(value)
        val b = value.jsonObject
        val chain = rows(b, "unbound_attempts")
        val owner = b["owner"]?.jsonObject
        valid((owner == null) == (b.number("binding_generation") == 0L))
        valid((chain + listOfNotNull(owner)).distinctBy { it["context_id"] }.size == chain.size + listOfNotNull(owner).size)
        if (owner != null) valid((chain.lastOrNull() ?: owner) == b["latest"])
        for ((key, field) in listOf("grants" to "grant_id", "pending" to "request_id")) {
            val ids = rows(b, key).map { it.text(field) }
            valid(ids == ids.distinct().sorted() && (owner != null || ids.isEmpty()))
        }
    }
    private val resume: Rule = { value ->
        fields("task_id" to id, "claim_id" to id, "expected_binding_generation" to generation,
            "previous" to ctx, "next" to ctx, "intermediate" to list(ctx, 63),
            "grants" to moves, "pending" to requests)(value)
        val p = value.jsonObject
        rebind(JsonObject(p.filterKeys { it in setOf("previous", "next", "grants", "pending") }))
        val all = rows(p, "intermediate") + listOf(p.obj("previous"), p.obj("next"))
        valid(all.size > 2 && all.distinctBy { it["context_id"] }.size == all.size)
    }
    private val setup = setOf("initialize", "notifications/initialized", "tools/list")
    private val writes = setOf("workspace_request", "lab_write", "lab_edit", "lab_checkpoint", "lab_submit",
        "control_pause", "control_resume", "control_freeze", "control_review", "review_submit")
    private val reads = setOf("workspace_request_status", "workspace_list", "workspace_status", "lab_list",
        "lab_read", "lab_diff", "lab_search", "review_read", "review_diff", "review_status")
    private val ttl: Rule = { generation(it); valid(it.jsonPrimitive.long <= 30000L) }
    private val issue: Rule = {
        fields("ctx" to ctx, "tool" to tool, "body_sha256" to string, "grant_id?" to id,
            "grant_generation?" to generation, "business_operation_id?" to id)(it)
        val p = it.jsonObject
        val name = p.text("tool")
        valid(name in setup || name in reads || name in writes, "UNSUPPORTED_CAPABILITY")
        valid(Regex("[0-9a-f]{64}").matches(p.text("body_sha256")))
        val resource = name !in setup && name != "workspace_request" && name != "workspace_request_status"
        valid(("grant_id" in p) == resource && ("grant_generation" in p) == resource)
        valid(("business_operation_id" in p) == (name in writes))
    }
    // Wire vocabulary, not an advertisement of executable handlers.
    private val shared = setOf("bridge.hello", "bridge.health", "bridge.health_page", "bridge.capabilities", "pairing.status",
        "pairing.revoke", "events.pull", "events.ack", "state.reconcile")
    private val details = setOf("request.status", "grant.status", "project.status", "delivery.status",
        "review.status", "context.status", "operation.status", "task.status", "pairing.status")
    fun direction(name: String, source: String, conditional: Boolean) {
        valid(name in shared || (source == "LAB") == (name == "task.status"))
        valid(!conditional || name in details)
    }
    class Method(val params: Rule, val result: Rule, val mutation: Boolean = false)
    private val methods = mapOf(
        "bridge.hello" to Method(fields("challenge" to challenge), fields("instance_id" to id, "role" to one("STUDIO LAB"), "proof?" to binary)),
        "pairing.begin" to Method(fields("studio_key" to binary, "studio_nonce" to binary),
            fields("pairing_id" to id, "pairing_generation" to generation, "lab_key" to binary,
                "lab_nonce" to binary, "proof" to binary, "expires_at" to n), true),
        "pairing.confirm" to Method(fields("proof" to binary), fields("state" to one("PAIRED")), true),
        "task.status" to Method(fields("task_id" to id), fields("task_id" to id, "task_generation" to generation,
            "run_id" to id, "stopped" to bool, "state" to string)),
        "call.issue" to Method(issue, fields("ticket" to challenge, "ttl_ms" to ttl)),
        "pairing.status" to Method(fields(), fields("state" to one("PENDING PAIRED EXPIRED REVOKED"), "generation" to generation)),
        "pairing.revoke" to Method(fields(), fields("state" to one("REVOKED")), true),
        "state.reconcile" to Method(fields("stream_id" to id, "cursor?" to id, "limit" to limit),
            fields("watermark" to water, "items" to list(ref, 32), "next_cursor?" to id, "reconcile_token?" to id)),
        "request.status" to Method(fields("request_id" to id), record),
        "approval.decide" to Method(decision, record, true),
        "grant.change" to Method(fields("grant_id" to id, "expected_grant_generation" to generation,
            "action" to one("SUSPEND RESUME REVOKE")), grant, true),
        "project.status" to Method(fields("project_id" to id), project),
        "snapshot.status" to Method(fields("snapshot_id" to id), snapshot),
        "delivery.status" to Method(fields("delivery_id" to id), delivery),
        "review.status" to Method(fields("review_id" to id), review),
        "bridge.health" to Method(fields(), fields("state" to one("READY DEGRADED LOCKED"), "streams" to list(stream))),
        "bridge.health_page" to Method(fields("limit" to limit, "cursor?" to id),
            fields("state" to one("READY DEGRADED LOCKED"), "streams" to list(stream, 32), "next_cursor?" to id)),
        "bridge.capabilities" to Method(fields(), fields(
            "methods" to list(string), "tools" to list(string), "capabilities" to list(string),
            "event_types" to list(string), "mcp_port?" to n, "mcp_path?" to string,
        )),
        "context.binding_status" to Method(fields("task_id" to id), binding),
        "context.resolve_rebind" to Method(fields("task_id" to id, "prior_operation_id" to id),
            fields("prior_operation_id" to id, "outcome" to one("COMMITTED ABORTED PENDING UNKNOWN"),
                "prior_receipt_id?" to id, "binding" to binding), true),
        "context.resume_binding" to Method(resume, fields("previous" to ctx, "next" to ctx,
            "grants" to list(fields("grant_id" to id, "grant_generation" to generation)),
            "request_ids" to list(id), "binding_generation" to generation, "receipt_id" to id), true),
        "context.register" to Method(identity, ctx, true),
        "context.status" to Method(fields("context_id" to id), fields("ctx" to ctx,
            "request_ids" to list(id), "identity" to identity, "state" to one("REGISTERED BOUND INVALIDATED"), "grant_ids" to list(id))),
        "context.invalidate" to Method(fields("ctx" to ctx, "task_generation" to generation), fields("state" to one("INVALIDATED")), true),
        "context.rebind" to Method(rebind, fields("previous" to ctx, "next" to ctx,
            "grants" to list(fields("grant_id" to id, "grant_generation" to generation)), "request_ids" to list(id)), true),
        "grant.status" to Method(fields("grant_id" to id), grant),
        "operation.status" to Method(fields("operation_id" to id), operation),
        "receipt.get" to Method(fields("receipt_id" to id), receipt),
        "events.pull" to Method(fields("stream_id" to id, "after_sequence" to n, "limit" to limit),
            fields("events" to list(event, 32), "high_water" to water, "has_more" to bool)),
        "events.ack" to Method(fields("stream_id" to id, "through_sequence" to n, "reconcile_token?" to id),
            fields("acked_through" to water)),
    )
    fun method(name: String) = methods[name] ?: throw AlbpFault("UNKNOWN_METHOD")
}
