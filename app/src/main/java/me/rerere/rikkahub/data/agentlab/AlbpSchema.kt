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
    val profile: Rule = { valid(it == JsonPrimitive("1-draft1"), "UNSUPPORTED_PROFILE") }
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
        if (it is JsonObject && it["kind"] == JsonPrimitive("TASK")) {
            fields(*base, "task_generation" to generation, "run_id" to id, "stopped" to bool)(it)
        } else fields(*base)(it)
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
        "request_id" to id, "request_version" to generation, "requester" to ctx, "beneficiary" to ctx, "intent" to intent,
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
    private val stream = fields("stream_id" to id, "high_water" to n, "oldest_available" to n)
    private val operation: Rule = {
        fields("state" to one("PENDING COMMITTED FAILED UNKNOWN"), "receipt_id?" to id, "error_code?" to string)(it)
        if (it.jsonObject.text("state") == "COMMITTED") valid("receipt_id" in it.jsonObject)
    }
    private val event = fields(
        "protocol_version" to version, "event_id" to id, "event_type" to string, "source" to one("LAB"),
        "source_instance_id" to id, "target_instance_id" to id, "pairing_id" to id,
        "pairing_generation" to generation, "stream_id" to id, "sequence" to n, "created_at" to n,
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
    }
    // Unknown types fail closed for reconciliation; decoding never advances a frontier.
    fun page(request: JsonObject, result: JsonObject) {
        val params = request.obj("params")
        val events = result.getValue("events").jsonArray
        valid(events.size.toLong() <= params.number("limit"))
        for (entry in events) {
            val e = entry.jsonObject
            val type = e.text("event_type")
            val required = eventFields[type] ?: throw AlbpFault("UNSUPPORTED_CAPABILITY")
            valid(e.keys.containsAll(required))
            if (type == "context.invalidated") fields("context_id" to id)(e.obj("payload"))
            else fields()(e.obj("payload"))
            if (!type.startsWith("project.") && type !in setOf("pairing.revoked", "reconcile.required", "snapshot.created")) {
                valid("task_id" in e && "run_id" in e)
            }
            valid(e["source_instance_id"] == request["target_instance_id"] && e["target_instance_id"] == request["source_instance_id"])
            valid(e["pairing_id"] == request["pairing_id"] && e["pairing_generation"] == request["pairing_generation"])
            valid(e["stream_id"] == params["stream_id"] && e.number("sequence") <= result.number("high_water"))
        }
    }

    // Studio-origin codec subset only. No pairing state machine, ticket issuance or automatic ACK.
    class Method(val params: Rule, val result: Rule, val mutation: Boolean = false)
    private val methods = mapOf(
        "bridge.hello" to Method(fields("challenge" to challenge), fields("instance_id" to id, "role" to one("LAB"), "proof?" to binary)),
        "pairing.status" to Method(fields(), fields("state" to one("PENDING PAIRED REVOKED"), "generation" to generation)),
        "pairing.revoke" to Method(fields(), fields("state" to one("REVOKED")), true),
        "state.reconcile" to Method(fields("stream_id" to id, "cursor?" to id, "limit" to limit),
            fields("watermark" to n, "items" to list(ref, 32), "next_cursor?" to id)),
        "request.status" to Method(fields("request_id" to id), record),
        "approval.decide" to Method(decision, record, true),
        "grant.change" to Method(fields("grant_id" to id, "expected_grant_generation" to generation,
            "action" to one("SUSPEND RESUME REVOKE")), grant, true),
        "project.status" to Method(fields("project_id" to id), project),
        "snapshot.status" to Method(fields("snapshot_id" to id), snapshot),
        "delivery.status" to Method(fields("delivery_id" to id), delivery),
        "review.status" to Method(fields("review_id" to id), review),
        "bridge.health" to Method(fields(), fields("state" to one("READY DEGRADED LOCKED"), "streams" to list(stream))),
        "bridge.capabilities" to Method(fields(), fields(
            "methods" to list(string), "tools" to list(string), "capabilities" to list(string),
            "event_types" to list(string), "mcp_port?" to n, "mcp_path?" to string,
        )),
        "context.register" to Method(identity, ctx, true),
        "context.status" to Method(ctx, fields("identity" to identity, "state" to one("REGISTERED BOUND INVALIDATED"), "grant_ids" to list(id))),
        "context.invalidate" to Method(fields("ctx" to ctx, "task_generation" to generation), fields("state" to one("INVALIDATED")), true),
        "context.rebind" to Method(fields("previous" to ctx, "next" to ctx, "grant_id" to id,
            "expected_grant_generation" to generation, "expected_revision?" to generation), grant, true),
        "grant.status" to Method(fields("grant_id" to id), grant),
        "operation.status" to Method(fields("operation_id" to id), operation),
        "receipt.get" to Method(fields("receipt_id" to id), receipt),
        "events.pull" to Method(fields("stream_id" to id, "after_sequence" to n, "limit" to limit),
            fields("events" to list(event, 32), "high_water" to n, "has_more" to bool)),
        "events.ack" to Method(fields("stream_id" to id, "through_sequence" to n), fields("acked_through" to n)),
    )
    fun method(name: String) = methods[name] ?: throw AlbpFault("UNKNOWN_METHOD")
}
