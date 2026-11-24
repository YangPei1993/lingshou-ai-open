package com.lingshou.ai.core

/** Single-thread confined. No timers, Android calls, or network operations live in this class. */
class ExplorerEngine(val state: SessionState) {
    companion object {
        const val MAX_RECENT_FACTS = 6
        val UNCOUNTED_WAITS = setOf("RULE_AWAIT_MODEL", "RULE_STALE_DECISION")
        const val MAX_STEP_HISTORY = 12
        /** 同一页面同一目标最多点击次数；再点视为循环。 */
        const val MAX_SAME_CLICK = 2
        /** 连续无进展（重复、无变化、失败）达到该次数即停止并说明原因。 */
        const val MAX_STUCK = 4
        const val MAX_SCROLL_RUN = 3
    }
    /**
     * 通用步骤记忆（参考 Mika 的历史 + 卡住检测）：动作、目标文字、实际结果。
     * 目标文字本来就随界面发给已获同意的模型服务；这里只在内存中，不写入检查点、事件日志或报告。
     */
    private data class Step(val n: Int, val kind: ActionKind, val label: String, val clickKey: String = "", var result: String = "PENDING")
    private val steps = ArrayDeque<Step>()
    private var stepCount = 0
    private val clickVisits = linkedMapOf<String, Int>()
    private val visitedPages = linkedSetOf<String>()
    private var stuck = 0
    /** 已经“落空一次”的坐标点击（页面|目标键）；第二次落空才计入卡住。 */
    private val visionMisses = linkedSetOf<String>()
    private var scrollRun = 0
    private var advice = ""
    // 硬性重复拦截按“页面+目标”，避免误拦向导里每页都点的“下一步”。
    private fun clickKey(pageId: String, key: String) = "$pageId|$key"
    // 软提示用：本次任务打开过的目标键（不分页面），标注给模型，内容小变化后也能认出。
    private val openedTargets = linkedSetOf<String>()
    private fun stepResult(result: String) {
        val last = steps.lastOrNull()?.takeIf { it.result == "PENDING" || it.result == "DISPATCHED" }
        last?.result = result
        // 只有真正打开了东西的点击才计入“重复访问”；无变化的重试由失败账本管理。
        if (result == "CHANGED" && last != null && last.clickKey.isNotEmpty()) {
            if (!clickVisits.containsKey(last.clickKey) && clickVisits.size >= state.config.maxActionKeys) clickVisits.remove(clickVisits.keys.first())
            clickVisits[last.clickKey] = (clickVisits[last.clickKey] ?: 0) + 1
            if (openedTargets.size >= state.config.maxActionKeys) openedTargets.remove(openedTargets.first())
            openedTargets.add(last.clickKey.substringAfter('|'))
        }
        when (result) {
            // 坐标点击没反应多半是没点中：每个按钮第一次落空不算卡住，让模型对照截图重新瞄准（设备会吸附文字或放大确认）。
            "UNCHANGED" -> if (last != null && last.clickKey.substringAfter('|').startsWith("vision:") && visionMisses.add(last.clickKey)) {
                if (visionMisses.size > 256) visionMisses.remove(visionMisses.first())
                advice = "坐标点击「${last.label.take(30)}」后画面没有变化，可能没点中：对照截图找这个按钮的正中心再点一次（不要沿用上次的坐标），或换别的方法"
            } else { stuck++; advice = "上一步没有让界面变化，换一个目标或方法" }
            "DISPATCH_FAILED" -> advice = "上一步没有执行成功，换一个目标或方法"
            else -> advice = ""
        }
    }
    private var pending: PendingAction? = null
    private var pendingVision: PendingAction? = null
    private var current: Observation? = null
    private var ruleEpoch = state.lastAccountMs
    private var consumedCapture = -1L
    private var ruleWaitStarted = -1L
    // 等待模型回复（含请求间隔、退避）的时间不计入规则连续等待超时，只计模型要求的等待与无匹配。
    private var lastWaitTick = -1L
    private var lastWaitUncounted = false
    private var ruleWaitUntil = -1L
    // 当前条件等待及其起点；内容连续不变的起点供 STABLE 判定。
    private var waitCondition: WaitCondition? = null
    private var waitConditionRule = 0
    private var waitConditionPage = ""
    private var waitConditionContent = ""
    private var waitConditionStarted = -1L
    private var stableContent = ""
    private var stableSinceMs = -1L
    private var ruleWaitTimedOut = false
    private var ruleIssued: Action? = null
    private var ruleIndex = 0
    private var ruleResult = "NONE"
    private var lastRuleAction = "NONE"
    // 停滞周期内保留所有失败项；容量满时拒绝新键，不淘汰恢复额度。
    private val ruleFailures = linkedMapOf<String, Int>()
    // 近期动作事实：只含会话相对时间、动作类别、规则序号与结果码，不含规则、页面文字或目标键。
    private val recentFacts = ArrayDeque<String>()
    private fun fact(now: Long, kind: String, rule: Int, result: String) {
        if (recentFacts.size >= MAX_RECENT_FACTS) recentFacts.removeFirst()
        recentFacts.addLast("t=${(now - state.startElapsedMs).coerceAtLeast(0) / 1000}s:$kind#$rule=$result")
    }
    private fun fact(now: Long, a: Action, result: String) =
        fact(now, a.kind.name, a.reason.removePrefix("RULE_DECISION_").toIntOrNull() ?: 0, result)
    // BACK 没有目标执行语义，模型附带的任意键不得生成新的失败额度。
    private fun retryKey(a: Action): String {
        val target = when (a.kind) { ActionKind.BACK -> ""; ActionKind.OPEN_APP -> "app:" + a.text; else -> a.targetKey }
        return "${a.pageId}:${a.kind}:$target"
    }
    private fun recordRuleFailure(a: Action) {
        val key = retryKey(a)
        ruleFailures[key] = (ruleFailures[key] ?: 0) + 1
    }

    /** 仅本次运行的非秘密动作结果，不含规则或页面文字。 */
    fun modelContext(): String = "action=$lastRuleAction;result=$ruleResult;rule=$ruleIndex;waitUntil=$ruleWaitUntil" +
        (if (steps.isEmpty()) (if (recentFacts.isEmpty()) "" else ";recent=" + recentFacts.joinToString(","))
         else ";history=" + steps.joinToString(" | ") { "#${it.n} ${it.kind}" + (if (it.label.isNotEmpty()) "「${it.label.take(40)}」" else "") + "→${it.result}" }) +
        (if (advice.isNotEmpty()) ";advice=$advice" else "")
    /** 本次任务的步骤记录（测试与界面用），格式同 modelContext 的 history。 */
    /** 当前界面内容已连续保持不变的时长（规则模式下每轮更新）。 */
    /** 本次任务中已成功打开过的目标键（用于在发给模型的控件列表里标注“已处理”）。 */
    fun openedKeys(): Set<String> = openedTargets.toSet()
    /** 连续无进展的次数（无变化、被拒、重复点击）；到达新页面或切换应用清零。用于卡住时的截图兜底。 */
    val stuckCount: Int get() = stuck
    fun stableForMs(now: Long): Long = if (stableSinceMs < 0) 0 else (now - stableSinceMs).coerceAtLeast(0)
    fun stepHistory(): List<String> = steps.map { "#${it.n} ${it.kind}「${it.label}」→${it.result}" }
    fun recentFacts(): List<String> = recentFacts.toList()

    private fun clearRules(now: Long) {
        ruleEpoch = now + 1; consumedCapture = maxOf(consumedCapture, now)
        ruleWaitStarted = -1; ruleWaitUntil = -1; ruleWaitTimedOut = false; ruleIssued = null
        lastWaitTick = -1; lastWaitUncounted = false
        waitCondition = null; stableContent = ""; stableSinceMs = -1
        ruleIndex = 0; ruleResult = "RESET"; lastRuleAction = "NONE"; ruleFailures.clear(); recentFacts.clear()
        steps.clear(); stepCount = 0; clickVisits.clear(); openedTargets.clear(); visitedPages.clear(); stuck = 0; visionMisses.clear(); scrollRun = 0; advice = ""
    }
    private fun ruleWait(now: Long, reason: String): Action {
        if (ruleWaitStarted < 0) ruleWaitStarted = now
        lastWaitUncounted = reason in UNCOUNTED_WAITS
        if (now - ruleWaitStarted >= state.config.ruleWaitTimeoutMs) ruleWaitTimedOut = true
        if (ruleWaitTimedOut) {
            ruleIssued = null
            ruleResult = "WAIT_TIMEOUT"
            return wait("RULE_WAIT_TIMEOUT", "RULE_BLOCKED")
        }
        return wait(reason, "RULE_WAITING")
    }
    private fun nextRule(o: Observation?, now: Long, evaluation: RuleEvaluation?): Action {
        val c = state.config
        if (ruleWaitStarted >= 0 && lastWaitTick >= 0 && lastWaitUncounted && !ruleWaitTimedOut)
            ruleWaitStarted = minOf(now, ruleWaitStarted + (now - lastWaitTick).coerceAtLeast(0))
        lastWaitTick = now; lastWaitUncounted = false
        // 等待截止必须先于处理新响应，避免迟到的有效点击越过硬截止。
        if (ruleWaitTimedOut || ruleWaitStarted >= 0 && now - ruleWaitStarted >= c.ruleWaitTimeoutMs)
            return ruleWait(now, "RULE_WAIT_TIMEOUT")
        if (o == null) return ruleWait(now, "RULE_NO_UI_ROOT")
        if (o.packageName != c.targetPackage) return ruleWait(now, "RULE_EXTERNAL_PACKAGE")
        if (!GamePolicy.observationUsable(o, c)) return wait("RULE_INCOMPLETE_OBSERVATION", "RULE_BLOCKED")
        GamePolicy.ruleBlock(o, c)?.let { return wait(it, "RULE_BLOCKED") }
        if (state.lastContent.isNotEmpty() && (state.lastContent != o.contentId || state.lastPage != o.pageId))
            ruleFailures.clear()
        if (state.lastPage != o.pageId) state.mark(state.pages, o.pageId, c.maxPages)
        state.lastPage = o.pageId; state.lastContent = o.contentId
        if (o.contentId != stableContent) { stableContent = o.contentId; stableSinceMs = now }
        pending?.let { p ->
            // 输入框内容不读取，界面摘要不会因输入而变化；已执行的输入直接记为完成，不计失败。
            if (p.action.kind == ActionKind.TYPE) {
                ruleResult = "TYPED"; fact(now, p.action, ruleResult); stepResult("TYPED"); state.lastProgressMs = now; pending = null
            } else if (o.contentId != p.beforeContent) {
                state.verifiedTransitions++; state.lastProgressMs = now
                state.mark(state.transitions, "${p.action.pageId}>${o.pageId}:${p.action.kind}", c.maxActionKeys)
                ruleResult = "OBSERVED_CHANGE"; ruleFailures.clear(); fact(now, p.action, ruleResult)
                stepResult("CHANGED")
                // 到达本次任务没见过的页面才算真正进展。
                if (visitedPages.add(o.pageId)) stuck = 0
                pending = null
            } else if (now - p.sentAt < c.settleMs) return wait("RULE_AWAIT_OBSERVATION", "RULE_VERIFYING")
            else { state.unchangedActions++; recordRuleFailure(p.action); ruleResult = "UNCHANGED"; fact(now, p.action, ruleResult); stepResult("UNCHANGED"); pending = null }
        }
        if (ruleIssued != null) return ruleWait(now, "RULE_AWAIT_DISPATCH")
        waitCondition?.let { w ->
            val met = WaitConditions.satisfied(w, o, waitConditionPage, waitConditionContent,
                waitConditionStarted, stableSinceMs, now, c.settleMs)
            if (met || now >= ruleWaitUntil) {
                // 条件满足只结束等待并重新询问模型，不直接产生输入。
                ruleResult = if (met) "CONDITION_MET" else "CONDITION_TIMEOUT"
                fact(now, "WAIT", waitConditionRule, ruleResult)
                waitCondition = null; ruleWaitUntil = -1
                consumedCapture = maxOf(consumedCapture, now)
            } else return ruleWait(now, "RULE_WAIT_CONDITION")
        }
        if (now < ruleWaitUntil) return ruleWait(now, "RULE_WAIT_DURATION")
        val v = evaluation ?: return ruleWait(now, "RULE_AWAIT_MODEL")
        if (v.capturedElapsedMs < ruleEpoch || v.capturedElapsedMs <= consumedCapture ||
            !DecisionTiming.usable(c, v.capturedElapsedMs, v.receivedElapsedMs, now) || v.pageId != o.pageId || v.contentId != o.contentId)
            return ruleWait(now, "RULE_STALE_DECISION")
        consumedCapture = v.capturedElapsedMs
        val d = v.decision
        val lines = c.rulesText.lines()
        if (!d.confidence.isFinite() || d.confidence < c.visionConfidenceMin || d.confidence > 1.0 ||
            (d.ruleIndex !in 1..lines.size || lines[d.ruleIndex - 1].isBlank()) && !(d.action == ActionKind.WAIT && d.ruleIndex == 0) ||
            d.waitMs !in 0..c.ruleWaitTimeoutMs || d.action == ActionKind.RELAUNCH ||
            d.waitFor != null && (d.action != ActionKind.WAIT || !d.waitFor.valid || d.waitMs <= 0)) {
            fact(now, d.action.name, d.ruleIndex.coerceIn(0, lines.size), "INVALID_DECISION")
            return ruleWait(now, "RULE_INVALID_DECISION")
        }
        ruleIndex = d.ruleIndex
        lastRuleAction = d.action.name
        if (d.action == ActionKind.WAIT) {
            ruleWaitUntil = now + d.waitMs
            d.waitFor?.let { w ->
                waitCondition = w; waitConditionRule = d.ruleIndex; waitConditionStarted = now
                waitConditionPage = o.pageId; waitConditionContent = o.contentId
                ruleResult = "WAIT_CONDITION_${w.kind}"
                return ruleWait(now, "RULE_WAIT_CONDITION")
            }
            ruleResult = if (d.ruleIndex == 0) "NO_MATCH" else "WAIT"
            return ruleWait(now, "RULE_${ruleResult}")
        }
        if (d.action == ActionKind.STOP) return finish("RULE_REQUESTED_STOP", now)
        val targetKey = if (d.action == ActionKind.BACK || d.action == ActionKind.OPEN_APP) "" else d.targetKey
        val a = Action(d.action, "RULE_DECISION_${d.ruleIndex}", targetKey, o.pageId, "rule",
            text = if (d.action == ActionKind.TYPE || d.action == ActionKind.OPEN_APP) d.text else "", submit = d.action == ActionKind.TYPE && d.submit)
        if (!GamePolicy.permits(a, o, c)) {
            // 被拒也算没有进展；给出具体原因，避免模型盲目重试。
            stuck++
            val target = o.targets.firstOrNull { it.key == a.targetKey }
            val why = if (a.kind == ActionKind.TYPE && target != null) TypingPolicy.denial(c, target, a.text) ?: "NOT_ALLOWED" else "NOT_ALLOWED"
            // 输入框从不点击：明确告诉模型改用输入工具，避免它以为这个框整个不能用而跳过。
            val field = if (a.kind == ActionKind.CLICK && target?.editable == true) target.hint.take(30).let { if (it.isBlank()) "" else "「$it」" } else null
            advice = if (field != null) {
                if (c.agentMode && c.effectiveTyping != TypingPermission.OFF) "这是输入框$field，输入框不能点击；不用先点，直接用 type_text 把文字填进同一个 ref"
                else "这是输入框$field，输入框不能点击，当前也没有开放文字输入，换别的方法或结束并说明"
            } else if (a.kind == ActionKind.CLICK && target != null && target.label.isBlank() && !target.editable) {
                if (c.relaxed) "这个控件没有文字，而当前页面上有付款、发送、删除、登录、授权、安装或广告类文字，无法确认它是什么，所以不点；换一个有文字的入口，或结束并说明"
                else "这个控件没有文字，普通模式下只能点有文字的按钮；换一个有文字的入口，或结束并说明（宽松模式或完全放开下，安全页面上的无字控件可以点）"
            } else when (a.kind) {
                ActionKind.TYPE -> "输入被拒绝（$why），不要重复同样的输入，换别的方法或结束"
                ActionKind.OPEN_APP -> "只能打开本次任务允许的其他应用：${c.extraPackages.joinToString("、").ifEmpty { "无" }}"
                else -> "这个动作不被允许，不要再试同一个目标，换别的方法" }
            fact(now, a, "TARGET_NOT_ALLOWED")
            if (stuck >= MAX_STUCK) return finish("RULE_STUCK", now)
            return ruleWait(now, if (a.kind == ActionKind.TYPE) "RULE_TYPING_DENIED:$why" else "RULE_TARGET_NOT_ALLOWED")
        }
        val retryKey = retryKey(a)
        if ((ruleFailures[retryKey] ?: 0) >= c.maxRecoveryAttempts) {
            fact(now, a, "RETRY_EXHAUSTED")
            return wait("RULE_UNCHANGED_RETRY_EXHAUSTED", "RULE_BLOCKED")
        }
        if (!ruleFailures.containsKey(retryKey) && ruleFailures.size >= c.maxActionKeys)
            return wait("RULE_RETRY_CAPACITY_EXHAUSTED", "RULE_BLOCKED")
        val label = if (a.kind == ActionKind.OPEN_APP) a.text else o.targets.firstOrNull { it.key == a.targetKey }?.label.orEmpty()
        if (stuck >= MAX_STUCK) return finish("RULE_STUCK", now)
        if (a.kind == ActionKind.CLICK && (clickVisits[clickKey(o.pageId, a.targetKey)] ?: 0) >= MAX_SAME_CLICK) {
            stuck++; advice = "「${label.take(40)}」在这个页面已经点过 $MAX_SAME_CLICK 次，不要再点它，换下一个目标；都处理完就结束"
            fact(now, a, "TARGET_REPEATED")
            return if (stuck >= MAX_STUCK) finish("RULE_STUCK", now) else ruleWait(now, "RULE_REPEATED_TARGET")
        }
        ruleFailures.putIfAbsent(retryKey, 0)
        ruleWaitStarted = -1; ruleWaitUntil = -1; lastWaitUncounted = false; ruleResult = "SELECTED"
        ruleIssued = a; state.mode = "RULE_EXECUTING"; state.lastReason = a.reason
        visitedPages.add(o.pageId)
        // 连续滚动提醒：多屏都没有要处理的内容时应结束而不是一直滚。
        scrollRun = if (a.kind == ActionKind.SCROLL_FORWARD || a.kind == ActionKind.SCROLL_BACKWARD) scrollRun + 1 else 0
        if (scrollRun >= MAX_SCROLL_RUN) advice = "已连续滚动 $scrollRun 次，如果没有新的需要处理的内容，就不要再滚动，按目标结束"
        if (steps.size >= MAX_STEP_HISTORY) steps.removeFirst()
        steps.addLast(Step(++stepCount, a.kind, label, if (a.kind == ActionKind.CLICK) clickKey(o.pageId, a.targetKey) else ""))
        return a
    }

    /**
     * 跨应用：前台变成本次任务允许的另一个应用（模型的 OPEN_APP，或应用自己跳转）时，把它设为当前应用。
     * 只在规则/Agent 模式、且包名精确在 extraPackages 中时切换；作废切换前采集的模型决策。
     */
    fun followApp(pkg: String, now: Long): Boolean {
        val c = state.config
        if (state.finished || state.paused || c.rulesText.isBlank()) return false
        val next = c.switchedTo(pkg) ?: return false
        state.config = next
        ruleEpoch = maxOf(ruleEpoch, now + 1); consumedCapture = maxOf(consumedCapture, now)
        ruleFailures.clear(); waitCondition = null; ruleWaitUntil = -1; ruleWaitStarted = -1; ruleWaitTimedOut = false
        stableContent = ""; stableSinceMs = -1
        val p = pending
        if (p != null && p.action.kind != ActionKind.TYPE) {
            state.verifiedTransitions++; state.lastProgressMs = now
            ruleResult = "APP_SWITCHED"; fact(now, p.action, ruleResult); stepResult("CHANGED"); stuck = 0
            pending = null
        } else { ruleResult = "APP_SWITCHED"; fact(now, "APP", 0, ruleResult) }
        // 切换前发出的点击若尚未确认派发，不再在新应用里执行。
        ruleIssued = null
        if (state.mode !in setOf("PAUSED", "FINISHED")) state.mode = "RULE_WAITING"
        return true
    }

    /** 系统应用身份与活动/窗口绑定由 Android 适配层每次重新证明，模型不能调用此授权入口。 */
    fun enterPermissionPrompt(pkg: String, activity: String, trustedSystem: Boolean, now: Long): Boolean {
        val c = state.config
        if (state.finished || state.paused || !trustedSystem || !c.fullAccess || !c.agentMode ||
            c.permissionPrompt != null || !PermissionPrompts.recognized(pkg, activity) || pkg in c.allowedPackages) return false
        state.config = c.copy(targetPackage = pkg, permissionPrompt = PermissionPrompts.Scope(c.targetPackage, activity))
        clearRules(now); pending = null; pendingVision = null
        state.mode = "RULE_WAITING"; state.lastReason = "PERMISSION_PROMPT_ENTERED"
        return true
    }

    /** 权限页关闭后只接续已经规划授权的应用；陌生应用仍须先由模型规划。 */
    fun followPermissionResult(pkg: String, normalLaunchableApp: Boolean, now: Long): Boolean {
        val c = state.config
        if (state.finished || state.paused || c.permissionPrompt == null || !c.fullAccess || !normalLaunchableApp ||
            AppMatcher.blocked(pkg)) return false
        return pkg in c.allowedPackages && followApp(pkg, now)
    }

    /** 注册显式多应用规划，新增包原子加入精确名单；不改变目标、当前应用或历史。 */
    fun registerApplicationPlan(applications: List<PlannedApplication>, now: Long): Boolean {
        val c = state.config
        if (state.finished || state.paused || now >= state.deadlineMs || !c.fullAccess || !c.agentMode || c.permissionPrompt != null ||
            applications.size !in 1..RunConfig.MAX_EXTRA_APPS + 1 || applications.map { it.packageName }.distinct().size != applications.size ||
            applications.any { AppMatcher.blocked(it.packageName) || it.purpose.isBlank() || it.purpose.length > 160 }) return false
        val additions = applications.map { it.packageName }.filter { it !in c.allowedPackages }
        val updated = runCatching { c.copy(extraPackages = c.extraPackages + additions) }.getOrNull() ?: return false
        state.config = updated // 不改变当前执行应用，也不清空任务目标、计划、笔记或历史。
        return true
    }

    /** 用户在设备上确认后，把一个新应用加入本次任务的允许名单（只在 askForApps 时、有上限）。 */
    fun authorizeApp(pkg: String): Boolean {
        val c = state.config
        if (state.finished || c.permissionPrompt != null || !c.appsOnRequest || pkg in c.allowedPackages || c.extraPackages.size >= RunConfig.MAX_EXTRA_APPS ||
            AppMatcher.blocked(pkg)) return false
        state.config = runCatching { c.copy(extraPackages = c.extraPackages + pkg) }.getOrNull() ?: return false
        return true
    }

    fun account(now: Long) {
        val end = now.coerceIn(state.startElapsedMs, state.deadlineMs)
        val delta = (end - state.lastAccountMs).coerceAtLeast(0)
        // An unobserved long scheduling gap is NOT credited as effective UI exploration.
        val observed = delta.coerceAtMost(state.config.tickMs * 2)
        state.buckets[state.mode] = (state.buckets[state.mode] ?: 0L) + observed
        if (delta > observed) state.buckets["UNOBSERVED"] = (state.buckets["UNOBSERVED"] ?: 0L) + delta - observed
        state.lastAccountMs = maxOf(state.lastAccountMs, end)
    }
    fun setPaused(value: Boolean, now: Long) {
        account(now); clearRules(now); state.paused = value; state.mode = if (value) "PAUSED" else "STARTING"; pending = null; pendingVision = null
        if (!value) { state.lastProgressMs = now; state.recoveryStreak = 0 }
    }
    fun finish(reason: String, now: Long): Action {
        if (!state.finished) { account(now); state.finished = true; state.endReason = reason; state.mode = "FINISHED"; state.lastReason = reason; pending = null; pendingVision = null; clearRules(now) }
        return Action(ActionKind.STOP, state.endReason)
    }
    fun restoreAfterInterruption(now: Long, bootCount: Int): Boolean {
        if (state.finished) return false
        if (bootCount < 0 || bootCount != state.bootCount || now < state.startElapsedMs) {
            finish("DEVICE_REBOOT_OR_CLOCK_UNKNOWN", state.lastAccountMs); return false
        }
        val end = minOf(now, state.deadlineMs)
        val gap = (end - state.lastAccountMs).coerceAtLeast(0)
        state.buckets["UNOBSERVED"] = (state.buckets["UNOBSERVED"] ?: 0L) + gap
        state.lastAccountMs = end
        clearRules(now)
        pending = null // NEVER replay an in-flight click after process death.
        pendingVision = null
        state.paused = false; state.mode = "STARTING"; state.lastProgressMs = now; state.recoveryStreak = 0
        if (now >= state.deadlineMs) { finish("DURATION_REACHED", now); return false }
        return true
    }
    private fun wait(reason: String, mode: String): Action {
        state.mode = mode; state.lastReason = reason
        return Action(ActionKind.WAIT, reason)
    }
    private fun recover(o: Observation?, now: Long, reason: String): Action {
        if (state.recoveryStreak >= state.config.maxRecoveryAttempts) return wait("RECOVERY_EXHAUSTED:$reason", "BLOCKED")
        val sameApp = o?.packageName == state.config.targetPackage
        val back = sameApp && state.recoveryStreak < 2
        if (!back && state.lastRelaunchMs >= 0 && now - state.lastRelaunchMs < 60_000) return wait("RELAUNCH_COOLDOWN", "RECOVERING")
        state.mode = "RECOVERING"
        return Action(if (back) ActionKind.BACK else ActionKind.RELAUNCH, reason, purpose = "recovery")
    }
    fun next(o: Observation?, now: Long, environmentBlock: String? = null, ruleEvaluation: RuleEvaluation? = null): Action {
        if (state.finished) return Action(ActionKind.STOP, state.endReason)
        account(now)
        if (now >= state.deadlineMs) return finish("DURATION_REACHED", now)
        if (state.config.maxSteps > 0 && state.attempts >= state.config.maxSteps) return finish("STEP_LIMIT", now)
        if (state.paused) return wait("USER_PAUSED", "PAUSED")
        if (environmentBlock != null) return wait(environmentBlock, "UNAVAILABLE")
        current = o
        if (state.config.rulesText.isNotBlank()) return nextRule(o, now, ruleEvaluation)
        if (o != null && !o.complete) return wait("INCOMPLETE_OBSERVATION", "BLOCKED")
        if (o == null) {
            return if (now - state.lastProgressMs >= state.config.stallMs) recover(null, now, "NO_UI_ROOT")
            else wait("NO_UI_ROOT", "UNAVAILABLE")
        }
        if (o.packageName != state.config.targetPackage) {
            // Never click, grant permissions, install, or issue global-back in a foreign package.
            return if (now - state.lastProgressMs >= 8_000) recover(o, now, "EXTERNAL_PACKAGE")
            else wait("EXTERNAL_PACKAGE", "UNAVAILABLE")
        }
        if (state.lastPage != o.pageId) state.mark(state.pages, o.pageId, state.config.maxPages)
        state.lastPage = o.pageId
        val scene = GamePolicy.scene(o)
        pending?.let { p ->
            if (o.contentId != p.beforeContent) {
                state.verifiedTransitions++ // Means observed UI change, not business correctness.
                state.mark(state.transitions, "${p.action.pageId}>${o.pageId}:${p.action.kind}", state.config.maxActionKeys)
                if (scene == GamePolicy.Scene.NORMAL) { state.lastProgressMs = now; state.recoveryStreak = 0 }
                pending = null
            } else if (now - p.sentAt < state.config.settleMs) {
                return wait("AWAIT_OBSERVATION", if (scene == GamePolicy.Scene.NORMAL) "EXPLORING" else "BLOCKED")
            } else { state.unchangedActions++; pending = null }
        }
        // A manually repaired/unavailable screen can become usable without a pending input.
        // This resets the recovery episode, but is not counted as a verified action result.
        if (scene == GamePolicy.Scene.NORMAL && o.contentId != state.lastContent &&
            state.mode in setOf("STARTING", "BLOCKED", "UNAVAILABLE", "RECOVERING") &&
            o.targets.any { GamePolicy.canExplore(it, state.config) }) {
            state.lastProgressMs = now; state.recoveryStreak = 0
        }
        state.lastContent = o.contentId
        if (scene != GamePolicy.Scene.NORMAL) {
            if (state.lastOriginKey.isNotEmpty()) state.putBounded(state.blockedEdges, state.lastOriginKey, 1, state.config.maxActionKeys)
            if (state.recoveryStreak >= state.config.maxRecoveryAttempts) return wait("BLOCKED_${scene.name}", "BLOCKED")
            val dismiss = o.targets.firstOrNull { GamePolicy.safeDismiss(it) }
            if (dismiss != null) {
                state.mode = "RECOVERING"
                return Action(ActionKind.CLICK, "DISMISS_${scene.name}", dismiss.key, o.pageId, "dismiss")
            }
            return recover(o, now, "BLOCKED_${scene.name}")
        }
        if (now - state.lastProgressMs >= state.config.stallMs) return recover(o, now, "NO_VERIFIED_PROGRESS")
        val candidates = o.targets.filter { GamePolicy.canExplore(it, state.config) }
            .filterNot { state.blockedEdges.containsKey("${o.pageId}:${it.key}") }
        val target = candidates.minWithOrNull(compareBy<Target> { state.actions["${o.pageId}:${it.key}"] ?: 0L }.thenBy { it.key })
        if (target != null) {
            state.mode = "EXPLORING"
            return Action(ActionKind.CLICK, "LEAST_VISITED_ALLOWED_CONTROL", target.key, o.pageId)
        }
        val scroll = o.targets.firstOrNull { it.scrollable && it.enabled && !it.sensitive }
        if (scroll != null) {
            val count = state.actions["${o.pageId}:${scroll.key}"] ?: 0L
            state.mode = "EXPLORING"
            return Action(if (count % 4 < 3) ActionKind.SCROLL_FORWARD else ActionKind.SCROLL_BACKWARD,
                "EXPLORE_SCROLL", scroll.key, o.pageId)
        }
        return recover(o, now, "NO_ALLOWED_CONTROL")
    }
    fun onDispatched(a: Action, accepted: Boolean, now: Long) {
        if (!a.isInput || state.finished) return
        if (state.paused || now >= state.deadlineMs) return
        if (state.config.rulesText.isNotBlank()) {
            if (a != ruleIssued) return
            ruleIssued = null
            ruleEpoch = now + 1
            ruleResult = if (accepted) "DISPATCHED" else "DISPATCH_FAILED"
            if (!accepted) { recordRuleFailure(a); fact(now, a, ruleResult); stepResult("DISPATCH_FAILED") }
            else steps.lastOrNull()?.takeIf { it.result == "PENDING" }?.result = "DISPATCHED"
        }
        pendingVision = null
        state.attempts++
        if (accepted) state.accepted++ else state.failedDispatches++
        if (a.purpose in setOf("recovery", "dismiss")) {
            state.recoveries++; state.recoveryStreak++
            if (a.kind == ActionKind.RELAUNCH) state.lastRelaunchMs = now
        }
        if (a.targetKey.isNotEmpty()) {
            val key = "${a.pageId}:${a.targetKey}"
            state.mark(state.actions, key, state.config.maxActionKeys)
            if (a.purpose == "explore") state.lastOriginKey = key
        }
        if (accepted) {
            val before = current
            pending = PendingAction(a.copy(pageId = before?.pageId ?: state.lastPage), before?.contentId ?: "", now)
            if (a.kind == ActionKind.CLICK && a.targetKey.startsWith("vision:")) pendingVision = pending
        }
    }

    /** 像素变化只解除停滞，不作为业务断言或 UI 树转换计数。每次成功派发仅接受一次反馈。 */
    fun onVisualProgress(action: Action, observation: Observation, beforeHash: Long, afterHash: Long,
        capturedAt: Long, now: Long): Boolean {
        val p = pendingVision ?: return false
        val c = state.config
        if (state.finished || state.paused || now >= state.deadlineMs || !c.aiEnabled || !c.visionGesturesEnabled ||
            action != p.action || action.purpose !in setOf("explore", "rule") ||
            capturedAt < p.sentAt || capturedAt > now || now - p.sentAt > maxOf(c.settleMs, 5_000L) ||
            now - capturedAt > c.visionCacheTtlMs || observation.packageName != c.targetPackage ||
            !GamePolicy.observationUsable(observation, c) || !GamePolicy.pageSafe(observation, c) ||
            java.lang.Long.bitCount(beforeHash xor afterHash) <= c.visionPixelDiffBits) return false
        if (action.purpose == "rule") {
            // 像素确认也建立新决策世代，禁止复用变化确认之前采集的响应。
            ruleEpoch = maxOf(ruleEpoch, now + 1)
            consumedCapture = maxOf(consumedCapture, now)
            pending = null; ruleFailures.clear(); ruleResult = "OBSERVED_PIXEL_CHANGE"; fact(now, action, ruleResult)
            stepResult("CHANGED")
        }
        state.visionObservedChanges++
        state.lastProgressMs = now
        state.recoveryStreak = 0
        pendingVision = null
        return true
    }
}
