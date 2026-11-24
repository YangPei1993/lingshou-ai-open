package com.lingshou.ai.core

import java.io.StringReader
import java.io.StringWriter
import java.util.Base64
import java.util.Properties

/** Versioned, bounded metadata. No UI text, account details, or coordinates are persisted. */
object CheckpointCodec {
    private fun enc(v: String) = Base64.getUrlEncoder().withoutPadding().encodeToString(v.toByteArray(Charsets.UTF_8))
    private fun dec(v: String) = String(Base64.getUrlDecoder().decode(v), Charsets.UTF_8)
    fun encode(s: SessionState): String {
        val c = s.config.withoutPermissionPrompt()
        val p = Properties()
        fun set(k: String, v: Any) { p.setProperty(k, v.toString()) }
        set("rulesText", enc(c.rulesText)); set("ruleWaitTimeoutMs", c.ruleWaitTimeoutMs)
        set("perceptionMode", c.perceptionMode.name); set("captureMaxAgeMs", c.captureMaxAgeMs)
        set("relaxedMode", c.relaxedMode); set("agentMode", c.agentMode); set("agentTrace", c.agentTrace); set("typingPermission", c.typingPermission.name)
        set("extraPackages", c.extraPackages.joinToString(",")); set("askForApps", c.askForApps); set("fullAccess", c.fullAccess)
        set("executionMode", c.executionMode.name); set("stopCondition", enc(c.stopCondition))
        set("schema", 5); set("runId", s.runId); set("target", c.targetPackage)
        set("duration", c.durationMinutes); set("tick", c.tickMs); set("settle", c.settleMs)
        set("stall", c.stallMs); set("maxSteps", c.maxSteps); set("maxRecovery", c.maxRecoveryAttempts)
        set("maxPages", c.maxPages); set("maxKeys", c.maxActionKeys)
        set("labels", c.allowLabels.joinToString(",") { enc(it) }); set("ids", c.allowResourceIds.joinToString(",") { enc(it) })
        // Endpoint/model are non-secret. The key stays only in Android Keystore encrypted storage.
        set("aiEnabled", c.aiEnabled); set("aiEndpoint", c.aiEndpoint); set("aiModel", c.aiModel)
        set("aiThinking", c.aiThinking.name)
        set("aiMinInterval", c.aiMinIntervalMs); set("aiTimeout", c.aiTimeoutMs)
        set("aiMaxRequests", c.aiMaxRequests); set("aiConfidence", c.visionConfidenceMin)
        set("gestureEnabled", c.visionGesturesEnabled); set("imageEdge", c.visionMaxImageEdge)
        set("jpegQuality", c.visionJpegQuality); set("visionTTL", c.visionCacheTtlMs)
        set("maxStorageMiB", c.maxStorageMiB); set("checkpointMs", c.checkpointMs)
        set("heartbeatMs", c.heartbeatMs)
        set("maxCachedFrames", c.maxCachedFrames); set("visionPixelDiffBits", c.visionPixelDiffBits)
        set("gestureDurationMs", c.gestureDurationMs)
        set("startElapsed", s.startElapsedMs); set("startWall", s.startWallMs); set("boot", s.bootCount)
        set("lastAccount", s.lastAccountMs); set("lastProgress", s.lastProgressMs); set("lastRelaunch", s.lastRelaunchMs)
        set("mode", s.mode); set("paused", s.paused); set("finished", s.finished); set("endReason", s.endReason)
        set("attempts", s.attempts); set("accepted", s.accepted); set("verified", s.verifiedTransitions)
        set("unchanged", s.unchangedActions); set("failed", s.failedDispatches); set("recoveries", s.recoveries)
        set("recoveryStreak", s.recoveryStreak); set("evictions", s.memoryEvictions); set("lastPage", s.lastPage)
        set("aiRequestsCount", s.aiRequests); set("aiFailuresCount", s.aiFailures)
        set("aiCacheHitsCount", s.aiCacheHits); set("visionGestureAttempts", s.visionGestureAttempts)
        set("visionObservedChanges", s.visionObservedChanges)
        set("lastOrigin", s.lastOriginKey); set("lastReason", s.lastReason); set("lastContent", s.lastContent)
        for ((name, map) in listOf("time" to s.buckets, "pages" to s.pages, "actions" to s.actions, "blocked" to s.blockedEdges, "edges" to s.transitions))
            for ((k, v) in map) set("$name.${enc(k)}", v)
        return StringWriter().also { p.store(it, "Android AI Explorer V5 checkpoint") }.toString()
    }
    fun decode(text: String): SessionState {
        require(text.length <= 8_000_000) { "Checkpoint is too large" }
        val p = Properties().apply { load(StringReader(text)) }
        fun str(k: String) = requireNotNull(p.getProperty(k)) { "Missing checkpoint field $k" }
        fun long(k: String) = str(k).toLong()
        fun int(k: String) = str(k).toInt()
        fun bool(k: String) = str(k).toBooleanStrict()
        fun items(k: String) = str(k).split(',').filter { it.isNotBlank() }.map { dec(it) }.toSet()
        val schema = int("schema")
        require(schema == 4 || schema == 5) { "Unsupported checkpoint schema" }
        val base = RunConfig(str("target"), int("duration"), long("tick"), long("settle"), long("stall"), long("maxSteps"),
            int("maxRecovery"), int("maxPages"), int("maxKeys"), items("labels"), items("ids"))
        val c = if (schema == 4) base else base.copy(
            aiEnabled = bool("aiEnabled"), aiEndpoint = str("aiEndpoint"), aiModel = str("aiModel"),
            aiThinking = ThinkingLevel.parse(p.getProperty("aiThinking")),
            aiMinIntervalMs = long("aiMinInterval"), aiTimeoutMs = int("aiTimeout"),
            aiMaxRequests = int("aiMaxRequests"), visionConfidenceMin = str("aiConfidence").toDouble(),
            visionGesturesEnabled = bool("gestureEnabled"), visionMaxImageEdge = int("imageEdge"),
            visionJpegQuality = int("jpegQuality"), visionCacheTtlMs = long("visionTTL"),
            maxStorageMiB = int("maxStorageMiB"), checkpointMs = long("checkpointMs"),
            heartbeatMs = long("heartbeatMs"),
            maxCachedFrames = p.getProperty("maxCachedFrames", "2").toInt(),
            visionPixelDiffBits = p.getProperty("visionPixelDiffBits", "8").toInt(),
            gestureDurationMs = p.getProperty("gestureDurationMs", "90").toLong(),
            rulesText = dec(p.getProperty("rulesText", "")),
            ruleWaitTimeoutMs = p.getProperty("ruleWaitTimeoutMs", "60000").toLong(),
            perceptionMode = PerceptionMode.valueOf(p.getProperty("perceptionMode", "AUTO")),
            captureMaxAgeMs = p.getProperty("captureMaxAgeMs", "5000").toLong(),
            relaxedMode = p.getProperty("relaxedMode", "false").toBoolean(),
            agentMode = p.getProperty("agentMode", "false").toBoolean(),
            agentTrace = p.getProperty("agentTrace", "false").toBoolean(),
            typingPermission = runCatching { TypingPermission.valueOf(p.getProperty("typingPermission", "OFF")) }.getOrDefault(TypingPermission.OFF),
            extraPackages = p.getProperty("extraPackages", "").split(',').filter { it.isNotBlank() },
            askForApps = p.getProperty("askForApps", "false").toBoolean(),
            fullAccess = p.getProperty("fullAccess", "false").toBoolean(),
            executionMode = TaskExecution.Mode.valueOf(p.getProperty("executionMode", "UNTIL_DONE")),
            stopCondition = dec(p.getProperty("stopCondition", ""))
        )
        val s = SessionState(c, str("runId"), long("startElapsed"), long("startWall"), int("boot"))
        require(s.runId.matches(Regex("[A-Za-z0-9_-]{1,100}")))
        s.lastAccountMs = long("lastAccount"); s.lastProgressMs = long("lastProgress"); s.lastRelaunchMs = long("lastRelaunch")
        s.mode = str("mode"); s.paused = bool("paused"); s.finished = bool("finished"); s.endReason = str("endReason")
        s.attempts = long("attempts"); s.accepted = long("accepted"); s.verifiedTransitions = long("verified")
        s.unchangedActions = long("unchanged"); s.failedDispatches = long("failed"); s.recoveries = long("recoveries")
        s.recoveryStreak = int("recoveryStreak"); s.memoryEvictions = long("evictions"); s.lastPage = str("lastPage")
        if (schema == 5) {
            s.aiRequests = long("aiRequestsCount"); s.aiFailures = long("aiFailuresCount")
            require(s.aiRequests >= 0 && s.aiFailures >= 0)
            s.aiCacheHits = long("aiCacheHitsCount").also { require(it >= 0) }; s.visionGestureAttempts = long("visionGestureAttempts")
            s.visionObservedChanges = long("visionObservedChanges")
        }
        s.lastOriginKey = str("lastOrigin"); s.lastReason = str("lastReason"); s.lastContent = str("lastContent")
        require(s.lastAccountMs in s.startElapsedMs..s.deadlineMs && s.attempts >= 0 && s.recoveryStreak >= 0)
        for ((name, map, limit) in listOf(Triple("time", s.buckets, 32), Triple("pages", s.pages, c.maxPages),
            Triple("actions", s.actions, c.maxActionKeys), Triple("blocked", s.blockedEdges, c.maxActionKeys), Triple("edges", s.transitions, c.maxActionKeys))) {
            val keys = p.stringPropertyNames().filter { it.startsWith("$name.") }.sorted()
            require(keys.size <= limit) { "Checkpoint map limit exceeded" }
            for (k in keys) map[dec(k.removePrefix("$name."))] = str(k).toLong().also { require(it >= 0) }
        }
        return s
    }
}
