package com.vysp3r.anthology

import org.json.JSONObject

/**
 * One generation owns a fixed ordered set of eligible representations. IDs are
 * fixed-width and stored alongside a byte-sized outcome per ID in the same
 * encrypted checkpoint as the generation. Duplicate occurrences need one copy.
 */
internal object PlaylistPass {
    const val RETRY_MS = 30_000L
    private const val MAX_FAILURES = 3
    private const val WIDTH = 11
    private val runnable = setOf("queued", "syncing", "retrying")

    fun reset(plan: JSONObject) {
        for (key in listOf("cursor","members","outcomes","unavailable","retryAt","listFailures","round")) plan.remove(key)
        plan.put("generation", java.util.UUID.randomUUID().toString()).put("offset", 0)
            .put("status", if (plan.optBoolean("paused")) "paused" else "queued")
    }

    fun resume(plan: JSONObject, retry: Boolean) {
        if (retry && '3' !in plan.optString("outcomes") && plan.optInt("listFailures") == 0) {
            reset(plan)
            return
        }
        plan.put("generation", java.util.UUID.randomUUID().toString()).put("status","queued")
        plan.remove("retryAt")
        if (retry) {
            plan.remove("listFailures")
            plan.put("round", 0).put("offset", 0)
            if (plan.has("outcomes")) plan.put("outcomes",plan.getString("outcomes").map { if (it == '+') '+' else '0' }.joinToString(""))
        }
    }

    fun snapshot(plan: JSONObject, page: JSONObject) {
        require(page.getBoolean("membershipComplete") && page.getBoolean("snapshotSafe"))
        val ids = page.getJSONArray("eligibleIds")
        require(ids.length() <= 5000)
        val members = buildString { for (i in 0 until ids.length()) append(ids.getString(i).also { require(it.length == WIDTH) }) }
        if (plan.has("members")) {
            if (plan.getString("members") != members || plan.optString("cursor") != page.getString("pageCursor"))
                throw NativeHttpException(409)
        } else {
            plan.put("members", members).put("outcomes", "0".repeat(ids.length()))
                .put("offset",0).put("cursor",page.getString("pageCursor"))
        }
        plan.put("unavailable",page.getInt("unavailable")).remove("listFailures")
        plan.remove("retryAt")
        plan.put("status","syncing")
        if (members.isEmpty()) finish(plan)
    }

    fun counts(plan: JSONObject, target: JSONObject): JSONObject {
        val outcomes = plan.optString("outcomes")
        return target.put("verified",outcomes.count { it == '+' }).put("eligible",outcomes.length)
            .put("failed",outcomes.count { it in '1'..'3' }).put("unavailable",plan.optInt("unavailable"))
    }

    fun pending(plan: JSONObject) = !plan.optBoolean("paused") && plan.optString("status","queued") in runnable
    fun next(plans: List<JSONObject>, now: Long) = plans.filter { pending(it) && it.optLong("retryAt") <= now }
        .minByOrNull { it.optLong("turn") }

    private fun index(plan: JSONObject) = plan.getString("outcomes").indexOf('0' + plan.optInt("round"),plan.optInt("offset"))
    fun member(plan: JSONObject): String {
        val start = index(plan) * WIDTH
        return plan.getString("members").substring(start,start + WIDTH)
    }

    fun record(plan: JSONObject, success: Boolean, now: Long) {
        val i = index(plan)
        val result = plan.getString("outcomes").toCharArray()
        result[i] = if (success) '+' else result[i] + 1
        plan.put("outcomes",String(result)).put("offset",i+1)
        if (index(plan) >= 0) return
        val round = plan.optInt("round") + 1
        if (round < MAX_FAILURES && ('0' + round) in result) {
            plan.put("round",round).put("offset",0)
            backoff(plan,round,now)
        } else finish(plan)
    }

    private fun finish(plan: JSONObject) {
        plan.put("status",if (plan.optInt("unavailable") > 0 || plan.getString("outcomes").any { it != '+' }) "partial" else "ready")
    }
    private fun backoff(plan: JSONObject, failures: Int, now: Long) {
        plan.put("retryAt",now + (RETRY_MS shl (failures-1))).put("status","retrying")
    }
    fun listFailure(plan: JSONObject, failure: Exception, now: Long) {
        val count = plan.optInt("listFailures") + 1
        val status = (failure as? NativeHttpException)?.status
        if (status == 409) reset(plan)
        plan.put("listFailures",count)
        when {
            failure is PlaylistLimitException -> plan.put("status","limit-reached")
            status in listOf(400,404,422) -> plan.put("status","unavailable")
            count >= MAX_FAILURES -> plan.put("status","partial")
            else -> backoff(plan,count,now)
        }
    }
}

internal class PlaylistLimitException : java.io.IOException("Automatic downloads are limited to 5,000 entries")
