package com.lingshou.ai

import android.app.*
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.*
import android.provider.Settings
import com.lingshou.ai.core.*
import java.util.UUID
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/** User-started foreground session. No alarms, boot receiver, sticky resurrection, or hidden inputs. */
class RunService : Service() {
    companion object {
        const val START = "explorer.START"
        const val RESUME = "explorer.RESUME_CHECKPOINT"
        const val RESUME_RUN_ID = "explorer.RESUME_RUN_ID"
        /** 由会话界面发起时，执行过程写入这个会话。 */
        const val CHAT_ID = "explorer.CHAT_ID"
        @Volatile var chatId: String = ""; private set
        const val STOP = "explorer.STOP"
        const val TOGGLE_PAUSE = "explorer.TOGGLE_PAUSE"
        @Volatile var instance: RunService? = null; private set
        @Volatile var statusText = "未运行"
        @Volatile var active = false; private set
        @Volatile var targetPackage = ""; private set
        /** Structured, non-secret view of the running session for the console UI. */
        @Volatile var live: LiveStatus? = null; private set
        /** 最近的决策/动作/模型码值，供控制台时间线展示；不含规则或界面文字。 */
        val timeline = Timeline()
        /** 规则要求获取信息时模型给出的回答；只保存在内存中，不写入事件日志、检查点或报告。 */
        @Volatile var answer: String = ""; private set
        /** 这次回答算不算做完。模型用「未完成」开头，或卡住时由设备标成 false。 */
        @Volatile var answerComplete: Boolean = true; private set
        @Volatile var answerRunId: String = ""; private set
        /** 多步任务的计划与笔记（只在内存中），控制台用来显示进度。 */
        val task = TaskMemory()
    }
    data class LiveStatus(
        val target: String, val mode: String, val paused: Boolean, val finished: Boolean, val endReason: String,
        val remainingMs: Long, val durationMs: Long, val attempts: Long, val transitions: Long,
        val aiEnabled: Boolean, val aiRequests: Long, val aiMax: Int, val aiFailures: Long,
        val reason: String, val vision: String, val rulesMode: Boolean
    )
    private fun publish(e: ExplorerEngine, now: Long) {
        val s = e.state
        live = LiveStatus(s.config.targetPackage, s.mode, s.paused || pauseRequested.get(), s.finished, s.endReason,
            s.remainingMs(now), s.config.durationMs, s.attempts, s.verifiedTransitions,
            s.config.aiEnabled, s.aiRequests, s.config.aiMaxRequests, s.aiFailures,
            s.lastReason, vision?.statusCode.orEmpty(), s.config.rulesText.isNotBlank())
    }
    private val main = Handler(Looper.getMainLooper())
    private lateinit var thread: HandlerThread
    private lateinit var worker: Handler
    private lateinit var store: SessionStore
    private var engine: ExplorerEngine? = null // worker confined
    private var vision: VisionPipeline? = null
    private var visionDispatchPending = false
    private var pendingVisionAction: Action? = null
    private var visionDispatchAt = 0L
    private val cancelled = AtomicBoolean(false)
    private val pauseRequested = AtomicBoolean(false)
    private val epoch = AtomicLong(0)
    @Volatile private var stopReason = ""
    @Volatile private var lastBeat = 0L
    @Volatile private var starting = false
    private var lastCheckpoint = 0L
    private var lastReport = 0L
    private var errors = 0
    @Volatile private var finalized = false
    private var wakeLock: PowerManager.WakeLock? = null
    private var lastRejectNotice = -1L
    // 经验记忆（worker 线程）：本次任务参考了哪些经验、模型结束时总结的新经验、起始应用。
    private var memory: ExperienceMemory? = null
    private val usedLessons = linkedMapOf<String, ExperienceMemory.Lesson>()
    private val recalled = mutableMapOf<String, String>()
    private var modelLessons: List<String> = emptyList()
    private var memoryGoal = ""
    private var memoryStartApp = ""
    /** 本次运行的任务日志（同一应用里同一目标视为同一个长期任务）；null 表示不记录。 */
    private var journalGoal: String? = null
    private var journalResult: RuleDecision? = null
    private var visitedApps = mutableSetOf<String>()
    private val watchdog = object : Runnable {
        override fun run() {
            if (!active) return
            if (SystemClock.elapsedRealtime() - lastBeat > 30_000) {
                stopReason = "WATCHDOG_STALL"; cancelled.set(true)
                statusText = "工作线程超过 30 秒未响应；已禁止后续输入。请检查设备并手动恢复。"
                notifyStatus(statusText)
                // Never launch a second concurrent explorer to 'fix' a hung worker.
                stopSelf(); return
            }
            main.postDelayed(this, 5_000)
        }
    }
    override fun onCreate() {
        super.onCreate(); instance = this
        thread = HandlerThread("explorer-session").apply { start() }; worker = Handler(thread.looper)
        store = SessionStore(this)
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel("exploration", "UI 测试会话", NotificationManager.IMPORTANCE_LOW))
    }
    override fun onBind(intent: Intent?) = null
    fun pauseForUser() {
        pauseRequested.set(true); epoch.incrementAndGet()
        worker.post { vision?.invalidate(); visionDispatchPending = false; pendingVisionAction = null; engine?.setPaused(true, SystemClock.elapsedRealtime()) }
    }
    fun continueForUser() {
        epoch.incrementAndGet(); pauseRequested.set(false)
        worker.post { vision?.invalidate(); visionDispatchPending = false; pendingVisionAction = null; engine?.setPaused(false, SystemClock.elapsedRealtime()) }
    }
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            STOP -> { stopReason = "USER_STOP"; cancelled.set(true); epoch.incrementAndGet(); worker.post { finalizeSession("USER_STOP") } }
            TOGGLE_PAUSE -> if (pauseRequested.get()) continueForUser() else pauseForUser()
            START, RESUME -> if (!active) {
                active = true; live = null; starting = true; cancelled.set(false); epoch.incrementAndGet(); lastBeat = SystemClock.elapsedRealtime()
                try {
                    val notification = notification("正在启动测试会话")
                    if (Build.VERSION.SDK_INT >= 34) startForeground(42, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
                    else startForeground(42, notification)
                } catch (e: Exception) {
                    active = false; statusText = "前台服务启动失败：${e.javaClass.simpleName}"; stopSelf(); return START_NOT_STICKY
                }
                chatId = intent.getStringExtra(CHAT_ID).orEmpty()
                worker.post { initialize(intent.action == RESUME, intent.getStringExtra(RESUME_RUN_ID)) }
                main.postDelayed(watchdog, 5_000)
            }
            else -> if (!active) stopSelf()
        }
        return START_NOT_STICKY // recovery always requires the user's explicit action.
    }
    private var lastDispatchedKind: ActionKind? = null
    private var planningCandidatePackage = ""
    private var applicationPlanAttempts = 0

    /** 显式模型规划请求：先更新任务应用名单，当前执行上下文不变。 */
    private fun registerApplicationPlan(e: ExplorerEngine, d: RuleDecision, now: Long): Boolean {
        val accepted = d.applications.none { it.packageName == packageName } && e.registerApplicationPlan(d.applications, now)
        if (!accepted) {
            appNotice = ";lastError=APP_PLAN_REJECTED: the requested apps were not registered. Check installed names, task app capacity and app restrictions."
            return false
        }
        val roles = AgentProtocol.applicationPlan.associateByTo(linkedMapOf()) { it.packageName }
        d.applications.forEach { roles[it.packageName] = it }
        AgentProtocol.applicationPlan = roles.values.toList()
        AgentProtocol.appLabels = e.state.config.allowedPackages.associateWith { appName(it) }
        if (!fedGoal && d.plan.isNotBlank()) { fedGoal = true; lastFedThought = d.plan; feed("goal", d.plan) }
        else if (d.plan.isNotBlank() && d.plan != lastFedThought) { lastFedThought = d.plan; feed("thought", d.plan) }
        feed("status", "应用规划：" + AgentProtocol.applicationPlan.joinToString("；") {
            appName(it.packageName) + if (it.purpose.isBlank()) "" else " — ${it.purpose}" })
        appNotice = ";lastResult=APP_PLAN_ACCEPTED: applications registered for the SAME task; no app was opened."
        store.save(e.state)
        return true
    }

    /** 陌生前台仅提供本机包元数据给规划器；注册之前不读取其文字、截图，也不派发动作。 */
    private fun applicationPlanningTurn(e: ExplorerEngine, adapter: ExplorerService, candidate: ApplicationCandidate,
        turn: RequestGuard, now: Long): Boolean {
        if (!turn.isAllowed()) return true
        if (planningCandidatePackage != candidate.packageName) {
            planningCandidatePackage = candidate.packageName; applicationPlanAttempts = 0
            LiveScreen.clear()
            feed("status", "正在补充同一任务的应用规划：${candidate.label}")
        }
        val o = candidate.planningObservation(e.state.config.targetPackage)
        val evaluated = vision?.evaluation(o, now)
        if (evaluated != null) {
            vision?.consume(evaluated)
            val d = evaluated.hint.ruleDecision
            if (evaluated.frame.applicationCandidate == candidate && d?.action == ActionKind.WAIT && d.applications.isNotEmpty()) {
                task.admit(RuleEvaluation(d, o.pageId, o.contentId, evaluated.frame.capturedElapsedMs, evaluated.receivedElapsedMs))
                registerApplicationPlan(e, d, now)
                if (candidate.packageName in e.state.config.allowedPackages) {
                    planningCandidatePackage = ""; applicationPlanAttempts = 0
                    return false
                }
            } else if (d?.action == ActionKind.STOP && d.answer.startsWith("未完成")) {
                deliverAnswer(e, now, d.answer, complete = false)
                finalizeSession("APP_PLAN_DECLINED")
                return true
            }
            applicationPlanAttempts++
        }
        if (applicationPlanAttempts >= 3 || e.state.aiRequests >= e.state.config.aiMaxRequests || vision?.lockedCode != null) {
            deliverAnswer(e, now, "未完成：无法把当前应用纳入本次任务的应用规划，已停止。", complete = false)
            finalizeSession("APP_PLAN_UNAVAILABLE")
            return true
        }
        val wait = e.next(null, now, "APP_PLANNING")
        if (wait.kind == ActionKind.STOP || e.state.finished) { finalizeSession(e.state.endReason); return true }
        val context = listOf(rejectionHint().trimStart(';'), e.modelContext() + task.context()).filter(String::isNotEmpty).joinToString(";")
        vision?.requestIfNeeded(adapter, o, now, context, expectedEpoch = turn.epoch, applicationCandidate = candidate)
        if (vision?.shouldWait() == true) appNotice = ""
        if (now - lastReport >= e.state.config.heartbeatMs) {
            event(e.state, "heartbeat", "APP_PLANNING"); store.report(e.state, now); lastReport = now
        }
        return true
    }
    /** 本次运行是否已打开过目标应用；真正开始执行（第一次可执行的 tick）时才打开。 */
    @Volatile private var targetOpened = false
    private var leftAppSince = -1L
    private var leftAppNotice = false
    private fun event(s: SessionState, type: String, reason: String, action: Action? = null, accepted: Boolean? = null) {
        // 模型/网络类错误进入会话，便于用户看到为什么停顿。
        if (type == "vision" && (reason.startsWith("AI_HTTP") || reason.startsWith("AI_PROTOCOL") || reason.startsWith("AI_NETWORK") ||
                reason.startsWith("API_KEY") || reason == "AI_REQUEST_TIMEOUT")) feed("status", StatusLabels.reason(reason))
        if (type == "action" && action != null && accepted == true) lastDispatchedKind = action.kind
        if (type != "heartbeat") timeline.add(TimelineEntry(SystemClock.elapsedRealtime() - s.startElapsedMs, type, reason.take(80),
            action?.kind?.name.orEmpty(), action?.let { Timeline.ruleOf(it.reason) } ?: 0, accepted))
        store.event(s, type, reason, action, accepted)
    }
    private fun bootCount() = Settings.Global.getInt(contentResolver, Settings.Global.BOOT_COUNT, -1)
    private fun initialize(resume: Boolean, expectedRunId: String?) {
        try {
            val now = SystemClock.elapsedRealtime()
            val e = if (resume) {
                val saved = store.loadLatest() ?: error("没有可恢复的会话")
                check(saved.runId == expectedRunId) { "检查点已变更，请重新确认恢复配置" }
                ExplorerEngine(saved).also { it.restoreAfterInterruption(now, bootCount()) }
            } else {
                val config = AppConfig.load(this)
                val previous = store.loadLatest()
                // A new run supersedes an interrupted old run; preserve its report, don't erase it.
                if (previous != null && !previous.finished) {
                    ExplorerEngine(previous).finish("SUPERSEDED_BY_USER", previous.lastAccountMs)
                    store.save(previous); store.report(previous, previous.lastAccountMs)
                }
                ExplorerEngine(SessionState(config, "run-${UUID.randomUUID()}", now, System.currentTimeMillis(), bootCount()))
            }
            LiveScreen.begin()
            timeline.clear(); lastLoggedDecision = ""; answer = ""; answerComplete = true; answerRunId = ""; task.reset()
            lastFedThought = ""; lastFedStep = ""; lastAskedContent = ""; fedGoal = false
            // 无论从哪个页面启动，执行过程都记录到一个会话里；没有指定会话时自动新建。
            if (chatId.isEmpty() || ChatStore.load(this, chatId) == null) {
                val goal = e.state.config.rulesText.ifBlank { "自动探索" }
                chatId = runCatching { ChatStore.create(this, goal.lines().first(), e.state.config.targetPackage).id }.getOrDefault("")
                feed("user", goal)
            }
            // 跨应用任务：把允许的应用名告诉 Agent 协议（应用名不是秘密，只用于 open_app 工具说明）。
            AgentProtocol.appLabels = e.state.config.allowedPackages.associateWith { appName(it) }
            AgentProtocol.applicationPlan = e.state.config.allowedPackages.filterNot(PermissionPrompts::controller).map { PlannedApplication(it, "") }
            planningCandidatePackage = ""; applicationPlanAttempts = 0
            if (e.state.config.appsOnRequest) AppPicker.launchable(this).filter { it.pkg != packageName }.let { apps -> AgentProtocol.appResolver = { AppMatcher.resolve(it, apps) } }
            startMemory(e.state.config)
            feed("status", "开始执行 · " + e.state.config.allowedPackages.joinToString("、") { appName(it) }, ChatMarks.START)
            // 后台虚拟屏：用户开启且 Shizuku 可用时，目标应用在虚拟显示器上运行；失败则照常在前台运行。
            if (AppConfig.virtualScreen(this) && e.state.config.targetPackage != AppConfig.DEMO) {
                if (VirtualScreen.start(this)) feed("status", "在虚拟屏中运行，不占用你的屏幕；在会话里可以看到实时画面")
                else feed("status", "虚拟屏不可用（${VirtualScreen.lastError.take(80)}），改为在前台运行")
            }
            engine = e; targetPackage = e.state.config.targetPackage; publish(e, now)
            vision = if (e.state.config.aiEnabled) VisionPipeline(this, worker, e.state, { store.save(e.state) },
                { authorization(e) }, { code -> if (!finalized) event(e.state, "vision", code) }) else null
            store.save(e.state); event(e.state, if (resume) "manual_resume" else "start", "USER_INITIATED")
            val power = getSystemService(PowerManager::class.java)
            wakeLock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "aiexplorer:session").apply {
                setReferenceCounted(false); acquire(e.state.remainingMs(now) + 60_000)
            }
            starting = false; lastBeat = now
            if (e.state.finished) { finalizeSession(e.state.endReason); return }
            if (cancelled.get()) { finalizeSession(stopReason.ifEmpty { "USER_STOP" }); return }
            // 目标应用在第一次执行时（tick）才打开，而不是会话一启动就跳转。
            targetOpened = false
            worker.post(tick)
        } catch (e: Exception) {
            statusText = "启动失败：${e.javaClass.simpleName}：${e.message.orEmpty().take(120)}"
            starting = false; cancelled.set(true); finalizeSession("INITIALIZATION_ERROR")
        }
    }
    private fun environmentBlock(): String? {
        val power = getSystemService(PowerManager::class.java)
        if (!power.isInteractive || getSystemService(KeyguardManager::class.java).isKeyguardLocked) return "SCREEN_OFF_OR_LOCKED"
        if (Build.VERSION.SDK_INT >= 29 && power.currentThermalStatus >= PowerManager.THERMAL_STATUS_SEVERE) return "THERMAL_GUARD"
        val battery = getSystemService(BatteryManager::class.java)
        val level = battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        if (level in 0..14 && !battery.isCharging) return "LOW_BATTERY"
        if (ExplorerService.instance == null) return "ACCESSIBILITY_DISCONNECTED"
        return null
    }
    private fun authorization(e: ExplorerEngine): Long? = epoch.get().takeIf {
        !cancelled.get() && !pauseRequested.get() && !finalized && !e.state.finished &&
            SystemClock.elapsedRealtime() < e.state.deadlineMs && environmentBlock() == null
    }
    private val tick = object : Runnable {
        override fun run() {
            val e = engine ?: return
            if (cancelled.get()) { finalizeSession(stopReason.ifEmpty { "INTERRUPTED" }); return }
            var nextDelay = e.state.config.tickMs
            try {
                val turn = RequestGuard(epoch.get(), e.state.deadlineMs, { authorization(e) }, SystemClock::elapsedRealtime)
                val now = SystemClock.elapsedRealtime(); lastBeat = now
                if (e.state.paused != pauseRequested.get()) e.setPaused(pauseRequested.get(), now)
                val adapter = ExplorerService.instance
                val block = environmentBlock()
                if (epoch.get() != turn.epoch) { e.account(now); return }
                // 真正开始执行时才打开目标应用：未暂停、环境允许时只打开一次，之后由下面的逻辑跟随/重开。
                if (!targetOpened && !pauseRequested.get() && block == null && adapter != null) {
                    targetOpened = true
                    if (!adapter.launchTarget(e.state.config.targetPackage)) feed("status", "无法打开「${appName(e.state.config.targetPackage)}」，请手动打开它")
                }
                if (block == null && !pauseRequested.get() && adapter != null) {
                    val proof = adapter.detectPermissionPrompt(e.state.config)
                    if (proof != null && e.enterPermissionPrompt(proof.pkg, proof.activity, trustedSystem = true, now = now)) {
                        targetPackage = e.state.config.targetPackage; vision?.invalidate(); lastDispatchedKind = null
                        AgentProtocol.appLabels = e.state.config.allowedPackages.associateWith { appName(it) }
                        event(e.state, "decision", "PERMISSION_PROMPT_ENTERED")
                        feed("status", "完全放开：正在由模型判断系统权限弹窗")
                    }
                }
                val firstLook = if (block == null) adapter?.observe(e.state.config) else null
                if (firstLook != null && adapter != null && block == null && !pauseRequested.get() && !visionDispatchPending &&
                    e.state.config.fullAccess && e.state.config.agentMode && firstLook.packageName !in e.state.config.allowedPackages) {
                    val candidate = adapter.applicationPlanningCandidate(firstLook.packageName)
                    if (candidate != null) {
                        // 权限窗口已经关闭：先恢复任务上下文；不启动任何应用、不读取陌生应用 UI。
                        e.state.config.permissionPrompt?.ownerPackage?.let { owner ->
                            e.followApp(owner, now); vision?.invalidate()
                            targetPackage = e.state.config.targetPackage
                        }
                        if (applicationPlanningTurn(e, adapter, candidate, turn, now)) return
                    }
                }
                // 跨应用：前台是本次任务允许的另一个应用时，把它设为当前应用后重新读取界面。
                val switched = firstLook != null && !pauseRequested.get() && firstLook.packageName != e.state.config.targetPackage &&
                    firstLook.packageName in e.state.config.allowedPackages && e.followApp(firstLook.packageName, now)
                if (switched) {
                    targetPackage = e.state.config.targetPackage; vision?.invalidate(); leftAppSince = -1; lastDispatchedKind = null
                    event(e.state, "decision", "RULE_APP_SWITCHED")
                    feed("status", "切换到 ${appName(e.state.config.targetPackage)}")
                }
                val observed = if (switched) adapter?.observe(e.state.config) else firstLook
                val ownUi = observed?.packageName == packageName
                // 规则/Agent 模式下，若是我们自己的“返回”把目标应用退出了，约 2 秒后重新打开它并告诉模型。
                if (e.state.config.rulesText.isNotBlank() && observed != null && !ownUi && observed.packageName !in e.state.config.allowedPackages &&
                    lastDispatchedKind == ActionKind.BACK && !pauseRequested.get() && block == null) {
                    if (leftAppSince < 0) leftAppSince = now
                    else if (now - leftAppSince >= 2_000 && adapter?.launchTarget(e.state.config.targetPackage) == true) {
                        lastDispatchedKind = null; leftAppSince = -1; leftAppNotice = true
                        event(e.state, "decision", "RULE_REOPENED_AFTER_BACK")
                    }
                } else leftAppSince = -1
                val config = e.state.config
                val ruleMode = config.rulesText.isNotBlank()
                // 会话页的实时画面：只记录当前应用；不安全的页面（如付款页）不保留控件文字。
                if (observed != null && observed.packageName == config.targetPackage && GamePolicy.observationUsable(observed, config))
                    LiveScreen.observe(if (GamePolicy.pageSafe(observed, config)) observed else observed.copy(targets = emptyList()), now)
                val inference = if (observed != null) vision?.evaluation(observed, now)?.takeIf { it.epoch == turn.epoch } else null
                val routedRaw = observed?.let { RuleRouting.prepare(it, config, inference, vision?.blockedScene(it)) }
                // 坐标点击被视觉门禁拒绝：把原因告诉模型（下一次请求）和用户，每个模型回复只提示一次。
                routedRaw?.visualRejection?.takeIf { inference != null && inference.frame.capturedElapsedMs != lastRejectNotice }?.let { why ->
                    lastRejectNotice = inference!!.frame.capturedElapsedMs
                    appNotice += ";lastError=TAP_POINT_REJECTED:$why: " + when (why) {
                        "COORDINATE_TAPS_OFF" -> "coordinate taps are turned off by the user; only listed elements can be tapped. Finish and explain which button could not be reached."
                        "TOO_CLOSE_TO_EDGE_OR_BAD_SIZE" -> "the point is too close to the window edge; aim at the visual center of the button, or finish and explain."
                        "LABEL_BLOCKED_BY_FLOOR", "LABEL_NOT_IN_ALLOWLIST" -> "the device does not allow tapping a button with that text; do not retry it."
                        else -> "do not repeat the same tap; choose another approach."
                    }
                    feed("status", "坐标点击被拒：" + (mapOf("COORDINATE_TAPS_OFF" to "未开启「允许视觉坐标点击」", "TOO_CLOSE_TO_EDGE_OR_BAD_SIZE" to "位置太靠近屏幕边缘",
                        "LABEL_BLOCKED_BY_FLOOR" to "按钮文字属于不允许点的类型", "LABEL_NOT_IN_ALLOWLIST" to "按钮文字不在白名单", "LOW_CONFIDENCE" to "模型把握不足",
                        "UNSAFE_SCENE" to "页面被判为不安全")[why] ?: why))
                }
                // Agent 想打开本次任务尚未允许的应用：先在悬浮条上请用户确认，这条决策不交给引擎。
                val appPlan = routedRaw?.ruleEvaluation?.takeIf { it.decision.applications.isNotEmpty() }
                if (appPlan != null && turn.isAllowed()) {
                    task.admit(appPlan); registerApplicationPlan(e, appPlan.decision, now)
                    inference?.let { vision?.consume(it) }
                }
                val appRequest = routedRaw?.ruleEvaluation?.decision?.takeIf { d ->
                    config.appsOnRequest && d.action == ActionKind.OPEN_APP && d.text !in config.allowedPackages }
                if (appRequest != null) { inference?.let { vision?.consume(it) }; requestApp(e, appRequest.text, appRequest.plan, turn.epoch) }
                val routed = if (appRequest != null || appPlan != null) routedRaw?.copy(ruleEvaluation = null) else routedRaw
                val marker = routed?.marker
                val observation = routed?.observation
                val needsVision = observed != null && GamePolicy.observationUsable(observed, config) && observed.packageName == config.targetPackage &&
                    GamePolicy.pageSafe(observed, config) &&
                    (ruleMode || !observed.targets.any { GamePolicy.canExplore(it, config) }) &&
                    inference == null && marker == null && !pauseRequested.get() && block == null && !visionDispatchPending && !typingConfirmPending && !appConfirmPending
                // Never allow an ongoing screenshot / network call to race the input executor.
                val visionWait = if (!ruleMode && needsVision && adapter != null && turn.isAllowed()) vision?.requestIfNeeded(adapter, observed!!, now, expectedEpoch = turn.epoch) == true else false
                if (visionDispatchPending && now - visionDispatchAt > config.aiTimeoutMs + 7_000L) {
                    visionDispatchPending = false
                    pendingVisionAction?.let { e.onDispatched(it, false, now) }; pendingVisionAction = null
                    epoch.incrementAndGet(); vision?.invalidate()
                    event(e.state, "vision", "GESTURE_TIMEOUT")
                }
                val waitReason = block ?: if (ownUi) "CONTROLLER_IN_FOREGROUND"
                    else if (visionDispatchPending) "VISION_GESTURE_PENDING"
                    else if (visionWait) "AI_CLASSIFYING" else null
                if (epoch.get() != turn.epoch) { e.account(now); return }
                // 首次 STOP 先拦下，要求模型复核；复核后再次 STOP 才交给引擎结束。
                // 发布后在结果页复核，不能为了通用“回起始列表”检查退回编辑页而再次发布。
                val verifyHere = config.agentMode && (ContentReview.expectsPublication(config.primaryGoal) ||
                    observed?.let { ContentReview.isComposer(it) } == true)
                val admitted = routed?.ruleEvaluation?.takeIf { task.admit(it, observed?.layoutId.orEmpty(), returnToHub = !verifyHere) }
                if (routed?.ruleEvaluation != null && admitted == null) {
                    inference?.let { vision?.consume(it) }
                    event(e.state, "decision", "RULE_VERIFY_BEFORE_STOP")
                }
                val action = e.next(observation, now, waitReason, admitted)
                routed?.ruleEvaluation?.decision?.let { d ->
                    // 第一条思考是模型对目标的复述，作为“理解的目标”单独记录；之后的思考进入步骤时间线。
                    if (!fedGoal) {
                        val g = if (e.state.config.agentMode) d.plan else task.goal
                        if (g.isNotBlank()) { fedGoal = true; lastFedThought = d.plan; feed("goal", g) }
                    }
                    if (d.plan.isNotBlank() && d.plan != lastFedThought) { lastFedThought = d.plan; feed("thought", d.plan) }
                }
                if (routed?.ruleEvaluation != null && admitted == null) feed("status", "模型认为已完成，正在复核是否有遗漏")
                if (action.reason in setOf("RULE_TARGET_NOT_ALLOWED", "RULE_REPEATED_TARGET", "RULE_STUCK", "RULE_REOPENED_AFTER_BACK") ||
                    action.reason.startsWith("RULE_TYPING_DENIED"))
                    feed("status", StatusLabels.reason(action.reason))
                e.stepHistory().lastOrNull()?.takeIf { it != lastFedStep && !it.endsWith("PENDING") && !it.endsWith("DISPATCHED") }
                    ?.let { lastFedStep = it; feed("action", describeStep(it)) }
                if (config.agentTrace) routed?.ruleEvaluation?.takeIf { it.capturedElapsedMs != lastTracedCapture }?.let { ev ->
                    lastTracedCapture = ev.capturedElapsedMs
                    runCatching { traceStep(e, now, ev, observed, admitted != null, action) }
                }
                observed?.packageName?.takeIf { it.isNotEmpty() }?.let { if (visitedApps.size < 16) visitedApps.add(it) }
                admitted?.decision?.takeIf { action.kind == ActionKind.STOP && e.state.endReason == "RULE_REQUESTED_STOP" && it.action == ActionKind.STOP }
                    ?.also { if (it.lessons.isNotEmpty()) modelLessons = it.lessons; journalResult = it }
                    ?.let { task.finalAnswer(it) }?.takeIf { it.isNotBlank() }?.let { deliverAnswer(e, now, it, complete = !it.startsWith("未完成")) }
                if (e.state.finished && e.state.endReason == "RULE_STUCK" && answer.isBlank()) {
                    // 卡住时体面结束：给出已收集的部分结果，并标成未完成（不靠这句话的文字做判断）。
                    deliverAnswer(e, now, "未完成：多次重复或没有进展，已停止，可能有遗漏。" + task.notes.takeIf { it.isNotBlank() }?.let { "\n已收集到的信息：\n$it" }.orEmpty(), complete = false)
                }
                when (TickPolicy.afterDecision(e.state, action, epoch.get() == turn.epoch)) {
                    TickDisposition.FINALIZE -> { finalizeSession(e.state.endReason.ifEmpty { action.reason }); return }
                    TickDisposition.REVOKED -> { e.account(now); return }
                    TickDisposition.CONTINUE -> Unit
                }
                e.state.lastReason = action.reason
                // 决策原因变化时写入事件日志（只含码值），便于事后定位“为什么不动”；相同原因不重复写。
                if (!action.isInput && action.reason != lastLoggedDecision) { lastLoggedDecision = action.reason; event(e.state, "decision", action.reason) }
                if (ruleMode && inference != null && action.reason !in setOf("RULE_AWAIT_OBSERVATION", "RULE_AWAIT_DISPATCH", "RULE_WAIT_DURATION", "RULE_WAIT_CONDITION"))
                    vision?.consume(inference)
                if (ruleMode && action.reason == "RULE_WAIT_TIMEOUT") vision?.invalidate()
                if (ruleMode && needsVision && adapter != null && turn.isAllowed() && e.state.mode == "RULE_WAITING" && action.reason !in setOf("RULE_WAIT_DURATION", "RULE_WAIT_CONDITION")) {
                    val locked = vision?.lockedCode
                    if (e.state.aiRequests >= config.aiMaxRequests) {
                        e.state.mode = "RULE_BLOCKED"; e.state.lastReason = "RULE_AI_QUOTA_EXHAUSTED"
                    } else if (locked != null) {
                        e.state.mode = "RULE_BLOCKED"; e.state.lastReason = "RULE_AI_LOCKED:$locked"
                    } else if (screenSettled(e, now)) {
                        // 画面相对上次提问已变化且已稳定：可以提前问模型（自适应间隔）。
                        val fast = observed!!.contentId != lastAskedContent && e.stableForMs(now) >= 1_000
                        // 把拒绝原因放在历史前面，避免上下文达到上限时丢掉纠正提示。
                        val context = listOf(rejectionHint().trimStart(';'), e.modelContext() + task.context() + openedHint(e, observed))
                            .filter(String::isNotEmpty).joinToString(";")
                        vision?.requestIfNeeded(adapter, observed, now, context,
                            expectedEpoch = turn.epoch, fastTrack = fast, stuck = e.stuckCount > 0 || vision?.lastRejection.orEmpty().isNotEmpty())
                        if (vision?.shouldWait() == true) { lastAskedContent = observed.contentId; typingDenied = false; leftAppNotice = false; appNotice = "" }
                    }
                }
                if (action.isInput && turn.isAllowed()) {
                    val canAct = { turn.isAllowed() }
                    val coordinate = action.targetKey.startsWith("vision:")
                    val typeTarget = if (action.kind == ActionKind.TYPE) observed?.targets?.firstOrNull { it.key == action.targetKey } else null
                    val clickTarget = if (action.kind == ActionKind.CLICK && action.purpose == "rule") observed?.targets?.firstOrNull { it.key == action.targetKey } else null
                    // 需要用户确认的动作：逐次确认的输入，以及完全放开下的钱款类点击。
                    val askPrompt = when {
                        typeTarget != null && TypingPolicy.check(config, typeTarget, action.text) == TypingPolicy.Verdict.ASK ->
                            Triple("允许输入？", "「${action.text.take(30)}」→ ${typeTarget.hint.ifBlank { "输入框" }.take(20)}", "等待你在悬浮条上允许输入「${action.text.take(30)}」")
                        clickTarget != null && GamePolicy.clickVerdict(clickTarget, config) == GamePolicy.Verdict.ASK ->
                            Triple("允许点击「${clickTarget.label.take(16)}」？", "涉及钱款，需要你确认", "等待你在悬浮条上允许点击「${clickTarget.label.take(30)}」")
                        else -> null
                    }
                    fun dispatch(approved: Action) {
                        if (!RuleRouting.requiresWindowProof(approved, inference)) {
                            val accepted = adapter?.execute(approved, config, canAct) ?: false
                            if (accepted) markLive(approved, observed, null)
                            e.onDispatched(approved, accepted, SystemClock.elapsedRealtime())
                            event(e.state, "action", approved.reason, approved, accepted)
                            return
                        }
                        if (inference == null || inference.epoch != turn.epoch || adapter == null || visionDispatchPending || !canAct()) {
                            e.onDispatched(approved, false, SystemClock.elapsedRealtime())
                            event(e.state, "action", "VISION_STALE_OR_DISABLED", approved, false)
                        } else {
                            visionDispatchPending = true; visionDispatchAt = SystemClock.elapsedRealtime()
                            pendingVisionAction = approved
                            if (coordinate) e.state.visionGestureAttempts++
                            if (ruleMode || coordinate) vision?.consume(inference)
                            adapter.executeVision(approved, config, inference, canAct, Executor { worker.post(it) }) { accepted ->
                                worker.post {
                                    if (finalized || epoch.get() != turn.epoch) return@post
                                    visionDispatchPending = false
                                    pendingVisionAction = null
                                    val permittedResult = accepted && canAct()
                                    val failure = if (permittedResult) "" else adapter.visionDispatchFailure.ifBlank { "ACTION_PERMISSION_REVOKED" }
                                    if (failure.isNotEmpty()) appNotice = ";lastError=$failure;lastActionDispatched=false"
                                    if (permittedResult) markLive(approved, observed, inference)
                                    e.onDispatched(approved, permittedResult, SystemClock.elapsedRealtime())
                                    event(e.state, "action", if (permittedResult) "VISION_GESTURE" else "VISION_DISPATCH_REJECTED:$failure", approved, permittedResult)
                                    if (coordinate && permittedResult && !cancelled.get()) {
                                        worker.postDelayed({
                                            if (finalized || !canAct()) return@postDelayed
                                            val latest = adapter.observe(config)
                                            if (latest != null && latest.packageName == config.targetPackage &&
                                                GamePolicy.pageSafe(latest, config)) {
                                                adapter.captureVision(config, latest, Executor { worker.post(it) }) { after ->
                                                    if (finalized || !canAct() || after == null) return@captureVision
                                                    val current = adapter.observe(config) ?: return@captureVision
                                                    if (current.pageId == after.pageId && current.contentId == after.contentId &&
                                                        e.onVisualProgress(approved, current, inference.frame.perceptualHash,
                                                            after.perceptualHash, after.capturedElapsedMs, SystemClock.elapsedRealtime())) {
                                                        event(e.state, "vision", "POST_GESTURE_PIXEL_CHANGE")
                                                    }
                                                }
                                            }
                                        }, 1_000)
                                    }
                                }
                            }
                        }
                    }
                    if (askPrompt == null) dispatch(action) else {
                        val overlay = ExplorerService.instance?.overlay
                        if (overlay == null || observed == null) {
                            e.onDispatched(action, false, SystemClock.elapsedRealtime()); event(e.state, "action", "TYPING_CONFIRM_UNAVAILABLE", action, false)
                        } else {
                            typingConfirmPending = true
                            event(e.state, "decision", "TYPING_AWAIT_USER")
                            feed("status", askPrompt.third)
                            overlay.askAction(askPrompt.first, askPrompt.second) { ok ->
                                worker.post {
                                    typingConfirmPending = false
                                    if (finalized || epoch.get() != turn.epoch) return@post
                                    if (!ok) {
                                        if (action.kind == ActionKind.TYPE) typingDenied = true
                                        else appNotice = ";lastError=USER_DENIED: the user did not allow that payment-type tap; do not try it again, finish and explain"
                                        e.onDispatched(action, false, SystemClock.elapsedRealtime()); event(e.state, "action", "TYPING_DENIED_BY_USER", action, false)
                                        return@post
                                    }
                                    dispatch(action.copy(confirmed = true, confirmedContentId = observed.contentId))
                                }
                            }
                        }
                    }
                } else if (action.isInput) {
                    // 观察之后环境门禁可能改变；结束未派发动作，避免规则永远等待回执。
                    e.onDispatched(action, false, SystemClock.elapsedRealtime())
                    event(e.state, "action", "ACTION_PERMISSION_REVOKED", action, false)
                }
                if (now - lastCheckpoint >= e.state.config.checkpointMs) { store.save(e.state); lastCheckpoint = now }
                if (now - lastReport >= e.state.config.heartbeatMs) {
                    if (store.sizeBytes(e.state) > e.state.config.maxStorageMiB.toLong() * 1024 * 1024 || store.freeBytes() < 20L * 1024 * 1024) {
                        finalizeSession("STORAGE_QUOTA_OR_LOW_DISK"); return
                    }
                    event(e.state, "heartbeat", e.state.lastReason)
                    store.report(e.state, now); lastReport = now
                    statusText = "${e.state.mode} · 剩余 ${e.state.remainingMs(now) / 1000} 秒\n输入 ${e.state.attempts} · 变化 ${e.state.verifiedTransitions}\nAI ${e.state.aiRequests}/${e.state.config.aiMaxRequests} · 失败 ${e.state.aiFailures}\n${e.state.lastReason}\n${vision?.statusCode.orEmpty()}"
                    main.post { notifyStatus(statusText) }
                }
                notifyIfChanged(e, now)
                errors = 0
                // Finite remaining delay ensures the end does not wait for another accessibility event.
                nextDelay = minOf(nextDelay, e.state.remainingMs(SystemClock.elapsedRealtime()).coerceAtLeast(1))
            } catch (ex: Exception) {
                errors++
                runCatching { event(e.state, "exception", ex.javaClass.simpleName) }
                nextDelay = minOf(10_000, 1_000L shl errors.coerceAtMost(3))
                if (errors >= 3) { finalizeSession("REPEATED_RUNTIME_ERROR"); return }
            } finally {
                lastBeat = SystemClock.elapsedRealtime()
                runCatching { publish(e, lastBeat) }
                when (TickPolicy.onFinally(e.state, finalized, cancelled.get())) {
                    TickDisposition.FINALIZE -> finalizeSession(e.state.endReason)
                    TickDisposition.CONTINUE -> worker.postDelayed(this, nextDelay)
                    TickDisposition.REVOKED -> Unit
                }
            }
        }
    }
    private fun finalizeSession(reason: String) {
        if (finalized) return
        finalized = true; cancelled.set(true); epoch.incrementAndGet()
        vision?.close(); vision = null; visionDispatchPending = false; pendingVisionAction = null
        AgentProtocol.applicationPlan = emptyList(); AgentProtocol.appResolver = null
        LiveScreen.clear(); VirtualScreen.stop()
        val e = engine
        if (e != null) {
            try {
                if (reason == "SERVICE_DESTROYED" || reason == "INTERRUPTED") {
                    e.account(SystemClock.elapsedRealtime()); e.state.mode = "INTERRUPTED" // resumable checkpoint
                } else e.finish(reason, SystemClock.elapsedRealtime())
                event(e.state, "end_or_interrupt", reason); store.save(e.state)
                store.report(e.state, SystemClock.elapsedRealtime())
                publish(e, SystemClock.elapsedRealtime())
                statusText = "$reason · 已记录 ${e.state.attempts} 次输入，${e.state.verifiedTransitions} 次界面变化。可导出报告。"
            } catch (ex: Exception) { statusText = "$reason；报告写入失败：${ex.javaClass.simpleName}。已有检查点可能仍可用。" }
        }
        e?.let { finishMemory(it, reason) }
        val (endText, endMark) = ChatMarks.endStatus(reason, answerComplete)
        feed("status", endText, endMark)
        active = false
        main.post {
            main.removeCallbacks(watchdog)
            runCatching { if (wakeLock?.isHeld == true) wakeLock?.release() }
            stopForeground(STOP_FOREGROUND_REMOVE); stopSelf()
        }
    }
    private fun notification(text: String): Notification {
        fun command(action: String, request: Int) = PendingIntent.getService(this, request,
            Intent(this, RunService::class.java).setAction(action), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val open = PendingIntent.getActivity(this, 0, Intent(this, ChatActivity::class.java), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, "exploration").setSmallIcon(android.R.drawable.ic_menu_view)
            .setContentTitle("UI 持续测试正在运行").setContentText(text).setStyle(Notification.BigTextStyle().bigText(text))
            .setContentIntent(open).setOngoing(true).setOnlyAlertOnce(true)
            .addAction(Notification.Action.Builder(null, "暂停/继续", command(TOGGLE_PAUSE, 1)).build())
            .addAction(Notification.Action.Builder(null, "立即停止", command(STOP, 2)).build()).build()
    }
    private var lastLoggedDecision = ""
    /** 在实时画面上标出刚派发的点击/输入位置（坐标点击取模型框，其余取控件框）。 */
    private fun markLive(action: Action, observed: Observation?, inference: VisionEvaluation?) {
        if (action.kind != ActionKind.CLICK && action.kind != ActionKind.TYPE) return
        val target = observed?.targets?.firstOrNull { it.key == action.targetKey }
        val box = if (action.targetKey.startsWith("vision:")) inference?.hint?.box else target?.box?.let {
            if (inference?.frame?.fullDisplay == true) FrameChecks.imageBox(it, observed?.pixelBounds, inference.frame) else it
        }
        box ?: return
        val label = if (action.kind == ActionKind.TYPE) "输入" else target?.takeIf { !it.sensitive && !it.editable }?.label ?: inference?.hint?.label.orEmpty()
        LiveScreen.mark(box, label, SystemClock.elapsedRealtime())
    }
    private var lastFedThought = ""
    private var fedGoal = false
    private var lastFedStep = ""
    /** 写入当前会话的执行过程（只在本机）。 */
    private fun feed(role: String, text: String, code: String = "") {
        if (chatId.isNotEmpty()) runCatching { ChatStore.append(this, chatId, role, text, code) }
    }
    private fun appName(pkg: String): String = AppPicker.info(this, pkg)?.first ?: pkg
    private fun describeStep(step: String): String {
        // "#3 CLICK「搜索」→CHANGED" → "点击「搜索」· 页面已变化"
        val m = Regex("#\\d+ (\\w+)(「(.*)」)?→(\\w+)").matchEntire(step) ?: return step
        val verb = mapOf("CLICK" to "点击", "BACK" to "返回", "SCROLL_FORWARD" to "向下滚动", "SCROLL_BACKWARD" to "向上滚动", "TYPE" to "输入到", "OPEN_APP" to "打开")[m.groupValues[1]] ?: m.groupValues[1]
        val shown = if (m.groupValues[1] == "OPEN_APP") appName(m.groupValues[3]) else m.groupValues[3]
        val label = shown.takeIf { it.isNotBlank() }?.let { "「${it.take(30)}」" }.orEmpty()
        val result = mapOf("CHANGED" to "页面已变化", "UNCHANGED" to "页面没有变化", "DISPATCH_FAILED" to "没有执行成功", "TYPED" to "已输入")[m.groupValues[4]] ?: m.groupValues[4]
        return "$verb$label · $result"
    }
    @Volatile private var typingConfirmPending = false
    @Volatile private var appConfirmPending = false
    private var appNotice = ""
    /** 请用户确认一个新应用；允许后加入本次任务名单并打开，拒绝或 30 秒超时都不打开。 */
    private fun requestApp(e: ExplorerEngine, pkg: String, thought: String, epochAt: Long) {
        if (appConfirmPending || pauseRequested.get()) return
        val name = appName(pkg)
        if (thought.isNotBlank() && thought != lastFedThought) { lastFedThought = thought; feed("thought", thought) }
        // 完全放开：不再逐个确认，直接加入并打开（安装器、权限控制仍永不打开）。
        if (e.state.config.fullAccess) {
            if (e.authorizeApp(pkg)) {
                AgentProtocol.appLabels = e.state.config.allowedPackages.associateWith { appName(it) }
                event(e.state, "decision", "RULE_APP_APPROVED"); feed("status", "打开「$name」")
                appNotice = ";lastResult=APP_OPENED: $name was opened"
                ExplorerService.instance?.launchTarget(pkg)
            } else appNotice = ";lastError=APP_DENIED: $name cannot be opened in this task"
            return
        }
        val overlay = ExplorerService.instance?.overlay
        if (overlay == null) { appNotice = ";lastError=APP_DENIED: could not ask the user to allow $name"; return }
        appConfirmPending = true
        event(e.state, "decision", "APP_AWAIT_USER")
        feed("status", "等待你在悬浮条上允许打开「$name」")
        overlay.askApp(name) { ok ->
            worker.post {
                appConfirmPending = false
                if (finalized || epoch.get() != epochAt) return@post
                if (ok && e.authorizeApp(pkg)) {
                    AgentProtocol.appLabels = e.state.config.allowedPackages.associateWith { appName(it) }
                    event(e.state, "decision", "RULE_APP_APPROVED"); feed("status", "已允许打开「$name」")
                    appNotice = ";lastResult=APP_OPENED: the user allowed $name and it was opened"
                    ExplorerService.instance?.launchTarget(pkg)
                } else {
                    event(e.state, "decision", "RULE_APP_DENIED"); feed("status", "你没有允许打开「$name」")
                    appNotice = ";lastError=APP_DENIED: the user did not allow opening $name; reach the goal without it or finish and explain"
                }
            }
        }
    }
    private var typingDenied = false
    private var lastTracedCapture = -1L
    /** 一步一行：模型思考、调用、目标文字、引擎处理结果、上一步结果和当前屏幕的控件列表。 */
    private fun traceStep(e: ExplorerEngine, now: Long, ev: RuleEvaluation, o: Observation?, admitted: Boolean, action: Action) {
        val d = ev.decision
        val targets = o?.targets.orEmpty().take(VisionProtocol.MAX_TARGETS)
        val chosen = targets.indexOfFirst { it.key == d.targetKey }
        val screen = org.json.JSONArray()
        targets.take(40).forEachIndexed { i, t -> screen.put("e${i + 1}:" + t.label.take(60) + (if (t.scrollable) " [scroll]" else "") + (if (t.selected) " [selected]" else "")) }
        store.trace(e.state, org.json.JSONObject()
            .put("t", (now - e.state.startElapsedMs) / 1000.0).put("thought", d.plan).put("action", d.action.name)
            .put("target", if (chosen >= 0) "e${chosen + 1}:" + targets[chosen].label.take(60) else d.targetKey.take(16))
            .put("answer", d.answer.take(500)).put("heldForVerify", !admitted).put("engine", action.reason)
            .put("previous", e.stepHistory().lastOrNull().orEmpty()).put("goalUnderstood", task.goal)
            .put("layout", o?.layoutId.orEmpty().take(8)).put("screen", screen))
    }
    private var unsettledSince = -1L
    private var lastAskedContent = ""
    /** 当前控件列表中已打开过的条目编号（与 VisionProtocol 的 e1…e80 顺序一致）。 */
    private fun openedHint(e: ExplorerEngine, o: Observation): String {
        val opened = e.openedKeys()
        if (opened.isEmpty()) return ""
        val refs = VisionProtocol.sent(o).mapIndexedNotNull { i, t -> if (t.key in opened) "e${i + 1}" else null }
        return if (refs.isEmpty()) "" else ";opened=" + refs.joinToString(",") + " (already handled in this task; do not open again)"
    }
    /** 上一次回复被拒的原因，用通用说明告诉模型如何改正。 */
    // 一次性反馈只在请求真正发出后清除，避免在等待间隔的轮次里丢失。
    private fun rejectionHint(): String = appNotice + (if (typingDenied) ";lastError=TYPING_DENIED: the user refused that input; do not type the same text again" else "") +
        (if (leftAppNotice) ";lastError=LEFT_APP: your BACK left the app; it was reopened. Do not press BACK on the app's first screen." else "") + when (vision?.lastRejection.orEmpty()) {
        "" -> ""
        "TARGET_MISMATCH" -> ";lastError=TARGET_MISMATCH: your label did not match the target ref; set targetKey to the ref whose label you mean and copy that label exactly"
        "UNKNOWN_target" -> ";lastError=UNKNOWN_target: targetKey must be one of the listed refs (e1, e2, ...)"
        "NOT_EDITABLE" -> ";lastError=NOT_EDITABLE: nothing was typed. Use only a CURRENT editableRefs entry for type_text. If none, tap the intended input area first and inspect the new screen; do not reuse an old ref."
        "NOT_SCROLLABLE", "NO_SCROLLABLE" -> ";lastError=NOT_SCROLLABLE: nothing was scrolled. Use a CURRENT scrollableRefs entry or omit ref to choose the main scrollable list. If none, do not call scroll; use another listed control, back, or finish with 未完成 if blocked."
        "EMPTY_text" -> ";lastError=EMPTY_text: nothing was typed. Supply the complete non-empty field value in text; type_text replaces the field and never appends."
        "BAD_ruleIndex" -> ";lastError=BAD_ruleIndex: ruleIndex must be a listed rule line number, or 0 with WAIT"
        "NOT_JSON" -> ";lastError=NOT_JSON: reply with one JSON object only"
        "TYPE_arguments", "TYPE_tool_calls", "TYPE_tool" -> ";lastError=INVALID_TOOL_CALL: " + ModelWire.TOOL_ARGUMENTS_HINT
        ModelWire.OUTPUT_TRUNCATED -> ";lastError=OUTPUT_TRUNCATED: The previous reply was cut off and ignored. Be concise and send one complete response."
        "TEXT_TOO_LONG" -> ";lastError=TEXT_TOO_LONG: nothing was typed. type_text replaces the entire field, never appends. Keep all required content in one value within ${TypingPolicy.MAX_TEXT} UTF-16 code units (search boxes: ${TypingPolicy.MAX_SEARCH_TEXT}); if the requested content cannot fit, report 未完成 rather than publishing a shortened draft."
        "TYPE_text" -> ";lastError=TYPE_text: text must be a JSON string containing the complete field value."
        "CONTENT_REVIEW_REQUIRED", "CONTENT_INCOMPLETE" -> ";lastError=CONTENT_REVIEW_REQUIRED: publish was not dispatched. Verify every requested part in the current editor or preview, including the full body ending and required media/topics. Fix omissions, then include content_review with requirement, complete=true and observed evidence for EVERY item. If verification is unavailable, do not publish; finish with 未完成 and explain."
        "DRAFT_NOT_SUBMITTED" -> ";lastError=DRAFT_NOT_SUBMITTED: you are still in the editor, so publication is not complete. Verify and complete the draft before publishing, then observe explicit success or the resulting post. If blocked, finish with 未完成 and explain; do not claim success."
        "CONTINUOUS_TASK_PENDING" -> ";lastError=CONTINUOUS_TASK_PENDING: this continuous task is still active. An empty queue or one finished item is not completion. Wait and observe again. Only finish with stop_reason=stop_condition_met after observing the configured condition, or stop_reason=blocked and an answer beginning 未完成 when truly unable to proceed safely. The device enforces the time limit."
        "APP_NOT_FOUND" -> ";lastError=APP_NOT_FOUND: no installed app has that name; use the app's exact name, another app, or finish and explain"
        else -> ";lastError=" + vision?.lastRejection.orEmpty().take(40)
    }
    /** 界面内容连续约 1 秒不变再问模型，避免在动画/加载中判断；一直变化（视频、计时）超过 5 秒则照常询问。 */
    /** 任务开始：用户开启经验记忆时，按应用取出相关经验给模型参考（每个应用每次任务只取一次，保持提示稳定）。 */
    private fun startMemory(c: RunConfig) {
        memory = null; usedLessons.clear(); recalled.clear(); modelLessons = emptyList(); visitedApps = mutableSetOf(c.targetPackage)
        memoryGoal = c.rulesText.substringBefore(RunConfig.CONTEXT_MARK).lines().firstOrNull().orEmpty().trim()
        memoryStartApp = c.targetPackage
        VisionProtocol.memoryFor = null
        if (!c.aiEnabled || c.rulesText.isBlank() || c.targetPackage == AppConfig.DEMO || !MemoryStore.enabled(this)) return
        val m = runCatching { MemoryStore.load(this) }.getOrNull() ?: return
        memory = m
        VisionProtocol.memoryFor = { pkg ->
            synchronized(recalled) {
                recalled.getOrPut(pkg) {
                    val list = m.recall(pkg, memoryGoal)
                    list.forEach { usedLessons["${it.app}|${it.text}"] = it }
                    m.prompt(list)
                }
            }
        }
        m.recall(c.targetPackage, memoryGoal).size.takeIf { it > 0 }?.let { feed("status", "参考本应用之前的 $it 条经验") }
        startJournal(c)
    }
    /** 长期任务：同一应用里的同一目标再次运行时，把之前的计划与运行记录交给 Agent，让这一次接着做而不是从头重复。 */
    private fun startJournal(c: RunConfig) {
        AgentProtocol.journalFor = null; journalGoal = null; journalResult = null
        if (!c.agentMode) return
        val goal = TaskJournal.goalText(c.rulesText).takeIf { it.isNotBlank() } ?: return
        journalGoal = goal
        val text = runCatching { JournalStore.load(this).prompt(c.targetPackage, goal, System.currentTimeMillis()) }.getOrDefault("")
        if (text.isNotBlank()) {
            AgentProtocol.journalFor = { text }
            JournalStore.load(this).get(TaskJournal.key(c.targetPackage, goal))?.let { feed("status", "这是一个长期任务：参考之前 ${it.runs.size} 次运行的记录和计划，接着往下做") }
        }
    }
    /** 记下这次运行做了什么、下次接着做什么；没有完成时用已收集的笔记作为进度。 */
    private fun finishJournal(reason: String) {
        AgentProtocol.journalFor = null
        val goal = journalGoal ?: return
        val d = journalResult
        journalGoal = null; journalResult = null
        if (reason in setOf("SERVICE_DESTROYED", "INTERRUPTED", "INITIALIZATION_ERROR")) return
        val result = TaskJournal.result(reason, answerComplete)
        val done = d?.journalDone?.ifBlank { null } ?: if (result == TaskJournal.Result.DONE) answer.take(TaskJournal.MAX_DONE)
            else ("未完成（" + StatusLabels.reason(reason).ifBlank { reason } + "）" + task.notes.takeIf { it.isNotBlank() }?.let { "；已做到：$it" }.orEmpty()).take(TaskJournal.MAX_DONE)
        runCatching {
            var saved = false
            JournalStore.update(this) { j -> saved = j.record(memoryStartApp, goal, result, done, d?.journalNext.orEmpty(), d?.journalPlan.orEmpty(), System.currentTimeMillis()) }
            if (saved) feed("status", "已记下这次的进度，下次运行同一任务时会接着做")
        }
    }
    /** 任务结束：按结果给用到的经验加减分，并记下这次学到的（走通的路径、点了没反应的按钮、模型总结的经验）。 */
    private fun finishMemory(e: ExplorerEngine, reason: String) {
        VisionProtocol.memoryFor = null
        finishJournal(reason)
        val m = memory ?: return
        memory = null
        if (reason in setOf("SERVICE_DESTROYED", "INTERRUPTED", "INITIALIZATION_ERROR")) return
        runCatching {
            val outcome = ExperienceMemory.Outcome(memoryStartApp, memoryGoal, reason, answer, e.stepHistory(), modelLessons, answerComplete,
                crossApp = visitedApps.size > 1 || e.state.config.targetPackage != memoryStartApp)
            val used = synchronized(recalled) { usedLessons.values.toList() }
            var learned = 0
            MemoryStore.update(this) { fresh -> learned = fresh.learn(outcome, used, System.currentTimeMillis()) }
            if (learned > 0) feed("status", "记住了 $learned 条经验，下次在这个应用里会参考")
        }
    }
    private fun screenSettled(e: ExplorerEngine, now: Long): Boolean {
        if (e.stableForMs(now) >= 1_000) { unsettledSince = -1; return true }
        if (unsettledSince < 0) unsettledSince = now
        return now - unsettledSince >= 5_000
    }
    private fun deliverAnswer(e: ExplorerEngine, now: Long, text: String, complete: Boolean = true) {
        answer = text; answerComplete = complete; answerRunId = e.state.runId
        feed("answer", text, if (complete) "" else ChatMarks.INCOMPLETE)
        // 日志只记“有回答”这一事实，不记内容。
        event(e.state, "decision", "RULE_ANSWER")
        main.post {
            val open = PendingIntent.getActivity(this, 3, Intent(this, ChatActivity::class.java), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            getSystemService(NotificationManager::class.java).notify(43, Notification.Builder(this, "exploration")
                .setSmallIcon(android.R.drawable.ic_menu_info_details).setContentTitle("规则结果")
                .setContentText(text).setStyle(Notification.BigTextStyle().bigText(text))
                .setVisibility(Notification.VISIBILITY_PRIVATE).setContentIntent(open).setAutoCancel(true).build())
            // 由无障碍服务把控制台带到前台展示结果（会话此时已结束）。
            runCatching { ExplorerService.instance?.startActivity(Intent(this, ChatActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)) }
        }
    }
    private var lastNotice = ""
    private var lastNoticeMs = 0L
    /** 状态或原因变化时（至多每 3 秒）用中文更新通知，让用户在目标应用里也能看到进展或卡住的原因。 */
    private fun notifyIfChanged(e: ExplorerEngine, now: Long) {
        val s = e.state
        val doing = if (s.paused) "已暂停" else StatusLabels.mode(s.mode)
        val why = StatusLabels.reason(s.lastReason)
        val key = "$doing|$why"
        if (key == lastNotice || now - lastNoticeMs < 3_000) return
        lastNotice = key; lastNoticeMs = now
        val text = "$doing" + (if (why.isNotEmpty() && !s.paused) " · $why" else "") +
            "\n剩余 ${StatusLabels.duration(s.remainingMs(now))} · 输入 ${s.attempts} · 界面变化 ${s.verifiedTransitions}" +
            (if (s.config.aiEnabled) " · 模型 ${s.aiRequests}/${s.config.aiMaxRequests}" else "")
        main.post { notifyStatus(text) }
    }
    private fun notifyStatus(text: String) { if (active) getSystemService(NotificationManager::class.java).notify(42, notification(text)) }
    override fun onDestroy() {
        instance = null; main.removeCallbacks(watchdog)
        cancelled.set(true); epoch.incrementAndGet()
        if (!finalized) worker.post { finalizeSession(stopReason.ifEmpty { "SERVICE_DESTROYED" }) }
        worker.post { thread.quitSafely() }
        runCatching { if (wakeLock?.isHeld == true) wakeLock?.release() }
        super.onDestroy()
    }
}
