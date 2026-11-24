package com.lingshou.ai

import android.Manifest
import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.lingshou.ai.core.AppMatcher
import com.lingshou.ai.core.Capabilities
import com.lingshou.ai.core.Mcp
import com.lingshou.ai.core.PerceptionMode
import com.lingshou.ai.core.RunConfig
import com.lingshou.ai.core.Schedule
import com.lingshou.ai.core.ScheduleTimes
import com.lingshou.ai.core.Skills
import com.lingshou.ai.core.TaskExecution
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 会话页的状态与逻辑：当前会话、输入栏选择、发送与开始运行、助手的规划与等你确认的能力调用。
 *
 * 放在 ViewModel 里，屏幕旋转、深色模式切换、分屏等重建界面时，正在进行的助手请求和等待确认的卡片不会丢失，
 * 后台结果也不会回到已经销毁的页面。进程被系统回收时这些只在内存里的状态会丢失（助手对话本来就不落盘）。
 * 界面（ChatActivity）只负责显示和把用户的点击交给这里。
 */
class ChatViewModel(app: Application) : AndroidViewModel(app) {
    private val ctx: Context get() = getApplication()

    sealed class Event {
        data class Toast(val text: String) : Event()
        /** 需要通知权限（运行中要有可见的停止按钮）；只有 Activity 能弹出系统授权框。 */
        data object RequestNotifications : Event()
    }
    private val eventChannel = Channel<Event>(Channel.BUFFERED)
    val events = eventChannel.receiveAsFlow()
    private fun toast(text: String) { eventChannel.trySend(Event.Toast(text)) }

    /** 数据变化后让界面重新读取 ChatStore 等；界面每秒也会自增一次。 */
    var tick by mutableIntStateOf(0)

    // ───────── 当前会话与输入栏 ─────────
    // 沿用原 Activity.getPreferences 的文件名，升级后记住的会话不丢。
    private val prefs = ctx.getSharedPreferences("ChatActivity", Context.MODE_PRIVATE)
    var chatId by mutableStateOf(prefs.getString("chat", "").orEmpty().takeIf { ChatStore.load(ctx, it) != null }.orEmpty())
        private set
    /** 起点应用；空表示按目标自动选择。 */
    var target by mutableStateOf("")
    /** 跨应用任务：额外允许操作的应用（最多 RunConfig.MAX_EXTRA_APPS 个）。 */
    var extras by mutableStateOf(listOf<String>())
    /** 完全放开：用户在输入栏开启（需二次确认），记住选择。 */
    var fullAccess by mutableStateOf(AppConfig.fullAccess(ctx)); private set
    var assistantOn by mutableStateOf(AssistantPrefs.enabled(ctx, runCatching { AppConfig.load(ctx).aiEndpoint }.getOrDefault(""))); private set
    var assistantBusy by mutableStateOf(false); private set
    var followUpContext by mutableStateOf("")
    var showLiveScreen by mutableStateOf(prefs.getBoolean("liveScreen", true)); private set

    // ───────── 等你确认的卡片 ─────────
    var confirmFullAccess by mutableStateOf(false)
    var confirmAssistant by mutableStateOf(false)
    var pendingConsent by mutableStateOf<Pair<RunConfig, String>?>(null); private set
    /** 本次外发是否带上了本会话之前的对话（在同意框里说明）。 */
    var pendingHistory by mutableStateOf(false); private set

    data class ScheduleProposal(val draft: Capabilities.ScheduleDraft, val packages: List<String>, val chat: String)
    var pendingSchedule by mutableStateOf<ScheduleProposal?>(null); private set
    data class DeleteProposal(val schedule: Schedule, val chat: String)
    var pendingDelete by mutableStateOf<DeleteProposal?>(null); private set
    /** 存入知识库：标题、内容、来源会话（助手提议或用户在结果上点“存入知识库”）。 */
    data class NoteProposal(val title: String, val content: String, val chat: String, val fromAssistant: Boolean)
    var pendingNote by mutableStateOf<NoteProposal?>(null); private set
    data class SkillProposal(val name: String, val description: String, val body: String, val chat: String)
    var pendingSkill by mutableStateOf<SkillProposal?>(null); private set
    /** 外部工具（MCP）调用：等你确认；确认后执行并带着结果接着规划。 */
    data class McpProposal(val cap: Capabilities.Capability, val args: org.json.JSONObject, val resume: AssistantClient.Resume?,
        val chat: String, val caps: List<Capabilities.Capability>, val config: RunConfig)
    var pendingMcp by mutableStateOf<McpProposal?>(null); private set
    /** 当前这条还在等你点确认（外发、定时任务、技能、知识库或外部工具），思考过程不能显示成已中断。 */
    fun awaitingUser() = pendingConsent != null || pendingSchedule != null || pendingDelete != null || pendingSkill != null ||
        pendingMcp != null || pendingNote?.fromAssistant == true
    /** 助手停下来等确认的本机能力（知识库、定时任务、技能）：确认、拒绝或参数出错后带着结果接着规划。 */
    private data class AssistantPending(val resume: AssistantClient.Resume, val chat: String, val caps: List<Capabilities.Capability>, val config: RunConfig)
    private var pendingResume: AssistantPending? = null

    // ───────── 模型快速设置（就绪引导卡片）─────────
    var setupBusy by mutableStateOf(false); private set
    var setupMessage by mutableStateOf<Pair<Boolean, String>?>(null); private set

    /** 创建模型客户端；测试里换成替身模型，不联网。 */
    internal var newClient: () -> AssistantClient = { AssistantClient(ctx) }

    fun appName(pkg: String) = AppPicker.label(ctx, pkg)

    fun selectChat(id: String) {
        chatId = id
        prefs.edit().apply { if (id.isEmpty()) remove("chat") else putString("chat", id) }.apply()
    }

    fun setLiveScreen(on: Boolean) { showLiveScreen = on; prefs.edit().putBoolean("liveScreen", on).apply() }

    /** 回到会话页时：完全放开可能因服务地址改变而失效；有任务在运行时切到它的会话。 */
    fun onResume() {
        fullAccess = AppConfig.fullAccess(ctx)
        if (RunService.active && RunService.chatId.isNotEmpty() && RunService.chatId != chatId) selectChat(RunService.chatId)
        AppPicker.clearCache(); tick++
    }

    fun deleteChat(id: String) {
        if (RunService.active && RunService.chatId == id) { toast("这个对话正在运行，请先停止"); return }
        ChatStore.delete(ctx, id); if (id == chatId) selectChat(""); tick++
    }

    fun newChat(runningHere: Boolean) { if (runningHere) toast("当前对话正在运行，请先停止") else selectChat("") }

    fun pickTarget(pkg: String) { target = pkg; extras = extras - pkg; tick++ }
    fun clearTarget() { target = ""; extras = emptyList(); tick++ }
    fun addExtra(pkg: String) { if (pkg != target && pkg !in extras) extras = extras + pkg; tick++ }
    fun removeExtra(pkg: String) { extras = extras - pkg }

    fun changeFullAccess(on: Boolean) {
        runCatching { AppConfig.setFullAccess(ctx, on, AppConfig.load(ctx).aiEndpoint) }
            .onSuccess { fullAccess = AppConfig.fullAccess(ctx) }.onFailure { toast("保存失败") }
    }

    fun setAssistant(on: Boolean) {
        if (!on) { runCatching { AssistantPrefs.setEnabled(ctx, false, "") }; assistantOn = false; return }
        val endpoint = AppConfig.load(ctx).aiEndpoint
        runCatching { AssistantPrefs.setEnabled(ctx, true, endpoint) }.onSuccess { assistantOn = true }.onFailure { toast("保存失败") }
    }

    /** 输入栏的发送按钮：助手开启时交给助手，否则直接作为屏幕任务。返回 true 表示已接收，可以清空输入框。 */
    fun submit(text: String): Boolean = if (assistantOn) ask(text) else send(text)

    // ───────── 运行 ─────────

    /**
     * 定时任务到点：用户创建时已确认外发同意（记录了服务地址），这里核对后直接开始，不再弹同意框。
     * 每次都新建一个会话，运行中照常显示可见的停止按钮；所有策略与手动开始相同。
     */
    fun startScheduled(token: String) {
        try {
            val launch = ScheduleRunner.takeLaunch(ctx, token) ?: return
            val s = launch.schedule
            check(Readiness.ready(ctx)) { "准备未完成，定时任务没有运行" }
            check(!RunService.active && RunService.instance == null) { "已有任务在运行" }
            val saved = AppConfig.load(ctx)
            check(saved.aiEnabled && s.consentValid(saved.aiEndpoint)) { "模型服务已变更，请在设置里重新确认定时任务" }
            check(launchable(s.targetPackage)) { "目标应用无法打开" }
            val others = s.extraPackages.filter { it != s.targetPackage && launchable(it) }.take(RunConfig.MAX_EXTRA_APPS)
            val c = s.execution.apply(saved).copy(targetPackage = s.targetPackage, extraPackages = others, askForApps = true, fullAccess = AppConfig.fullAccess(ctx), rulesText = s.goal,
                agentMode = true, perceptionMode = if (saved.perceptionMode == PerceptionMode.WINDOW_ONLY) PerceptionMode.HYBRID else saved.perceptionMode,
                maxSteps = saved.maxSteps)
            check(Build.VERSION.SDK_INT >= 34 || c.perceptionMode in setOf(PerceptionMode.AUTO, PerceptionMode.TEXT_ONLY)) { "混合方式需要 Android 14+" }
            selectChat(ChatStore.create(ctx, "定时 · " + s.goal.lines().first(), s.targetPackage).id)
            val trigger = if (launch.manual) "手动开始" else "自动开始"
            ChatStore.append(ctx, chatId, "status", "定时任务（${ScheduleTimes.describe(s)}）$trigger，${s.execution.describe(c.durationMinutes)}，已确认外发到 ${s.consentEndpoint}")
            start(c, s.goal)
        } catch (e: Exception) { toast("定时任务：" + (e.message ?: e.javaClass.simpleName)) }
    }

    private fun launchable(pkg: String) = ctx.packageManager.getLaunchIntentForPackage(pkg) != null

    /** 发起屏幕任务：选定应用、拼好目标；标准权限下先弹外发同意，完全放开时直接开始。 */
    fun send(goalInput: String, retry: Boolean = false, execution: TaskExecution.Draft = TaskExecution.Draft()): Boolean {
        val goal = goalInput.trim()
        if (!Readiness.ready(ctx)) { toast("还差几步准备，请按上方的引导完成"); return false }
        try {
            check(goal.isNotEmpty()) { "先写下要完成的目标" }
            check(!RunService.active && RunService.instance == null) { "已有任务在运行，请先停止" }
            val chat = chatId.takeIf { it.isNotEmpty() }?.let { ChatStore.load(ctx, it) }
            val history = ChatHistory.forTask(chat, dropLast = retry)
            // 规划用到的应用（本机匹配，应用列表不外发）：手动指定 > 本条提到的 > 本会话之前用的 > 之前对话里提到的。
            val installed = if (target == AppConfig.DEMO) emptyList() else AppPicker.launchable(ctx)
            val mentioned = AppMatcher.inGoal(goal, installed)
            val earlier = AppMatcher.inGoal(history, installed)
            val chatApp = chat?.target?.takeIf { it.isNotBlank() && it != ctx.packageName && launchable(it) }
            val start = target.ifBlank { mentioned.firstOrNull() ?: chatApp ?: earlier.firstOrNull().orEmpty() }
            check(start.isNotBlank()) { "没看出要用哪个应用，请在目标里写上应用名，或点「自动选择应用」选一个起点" }
            check(start != ctx.packageName && launchable(start)) { "先选择一个可以打开的应用" }
            val others = (extras + mentioned + earlier).filter { it != start && it != ctx.packageName && launchable(it) }.distinct()
                .take(RunConfig.MAX_EXTRA_APPS)
            if (Build.VERSION.SDK_INT >= 33 && ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                eventChannel.trySend(Event.RequestNotifications); error("请允许通知：运行中需要可见的停止按钮")
            }
            val saved = AppConfig.load(ctx)
            // 继续追问：把上一轮结果作为上下文放进目标（仍是本次发送给模型的内容，同样经过外发同意）。
            // 第一行始终是本条目标；之前的对话附在后面供理解上下文。没有历史时沿用“继续追问”带上的上一轮结果。
            val followUp = if (retry) "" else followUpContext
            val fullGoal = when {
                history.isNotBlank() -> "$goal\n\n（以下是本会话之前的对话，只用来理解上面这句里的指代和省略；只做上面这句要求的事）\n$history"
                followUp.isNotBlank() -> "$goal\n\n（上一轮结果，供参考）${followUp.take(1500).replace('\n', ' ')}"
                else -> goal
            }
            pendingHistory = history.isNotBlank() || followUp.isNotBlank()
            check(fullGoal.length <= 4000 && fullGoal.lines().size <= 40) { "目标太长了，精简一下再发" }
            val c = execution.apply(saved).copy(targetPackage = start, extraPackages = others, askForApps = start != AppConfig.DEMO, fullAccess = fullAccess && start != AppConfig.DEMO, rulesText = fullGoal, agentMode = true,
                perceptionMode = if (saved.perceptionMode == PerceptionMode.WINDOW_ONLY) PerceptionMode.HYBRID else saved.perceptionMode,
                maxSteps = saved.maxSteps)
            check(Build.VERSION.SDK_INT >= 34 || c.perceptionMode in setOf(PerceptionMode.AUTO, PerceptionMode.TEXT_ONLY)) { "混合方式需要 Android 14+，请在设置里改成自动或仅文本" }
            // 完全放开开启时已经确认过外发同意（绑定服务地址），直接开始；否则每次开始前确认。
            if (c.fullAccess) start(c, goal) else pendingConsent = c to goal
            return true
        } catch (e: Exception) { toast(e.message ?: e.javaClass.simpleName); return false }
    }

    fun answerConsent(agree: Boolean) {
        val p = pendingConsent ?: return
        pendingConsent = null
        if (agree) start(p.first, p.second)
    }

    private fun start(c: RunConfig, goal: String) {
        try {
            check(!RunService.active && RunService.instance == null) { "已有任务在运行" }
            AppConfig.save(ctx, c)
            if (chatId.isEmpty() || ChatStore.load(ctx, chatId) == null) selectChat(ChatStore.create(ctx, goal.lines().first(), c.targetPackage).id)
            ChatStore.append(ctx, chatId, "user", goal)
            ChatStore.append(ctx, chatId, "status", TaskExecution.Draft(c.executionMode, c.durationMinutes, c.stopCondition).describe(c.durationMinutes) +
                if (c.maxSteps > 0) "；步骤上限 ${c.maxSteps}" else "")
            followUpContext = ""
            ctx.startForegroundService(Intent(ctx, RunService::class.java).setAction(RunService.START).putExtra(RunService.CHAT_ID, chatId))
            // 不在这里跳转：运行服务准备好、真正开始执行第一步时才打开目标应用（虚拟屏可用时在虚拟屏上打开，手机屏幕留在会话页）。
            tick++
        } catch (e: Exception) { toast(e.message ?: e.javaClass.simpleName) }
    }

    fun togglePause() {
        val s = RunService.instance ?: return
        if (RunService.live?.paused == true) {
            s.continueForUser()
            if (!VirtualScreen.active) ctx.packageManager.getLaunchIntentForPackage(RunService.targetPackage)
                ?.let { ctx.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        } else s.pauseForUser()
    }

    fun stop() { if (RunService.active) ctx.startService(Intent(ctx, RunService::class.java).setAction(RunService.STOP)) }

    // ───────── 助手：理解、规划、调用能力 ─────────

    private fun ask(input: String): Boolean {
        val text = input.trim()
        try {
            check(text.isNotEmpty()) { "先写下要做什么" }
            check(Readiness.ready(ctx)) { "还差几步准备，请按上方的引导完成" }
            check(!assistantBusy) { "助手还在想上一条" }
            check(!RunService.active && RunService.instance == null) { "已有任务在运行，请先停止" }
            val config = AppConfig.load(ctx)
            check(config.aiEnabled && AssistantPrefs.enabled(ctx, config.aiEndpoint)) { "助手未开启或模型服务已变更，请重新开启助手" }
            if (chatId.isEmpty() || ChatStore.load(ctx, chatId) == null) selectChat(ChatStore.create(ctx, text.lines().first(), target).id)
            val history = ChatHistory.forAssistant(ChatStore.load(ctx, chatId))
            val id = chatId
            ChatStore.append(ctx, id, "user", text)
            val hint = (if (target.isNotBlank() && target != AppConfig.DEMO) "\n（我在输入栏选了应用：${appName(target)}）" else "") +
                // 当前权限和已有定时任务：每轮由设备报告，覆盖会话里过时的说法。
                Capabilities.deviceState(AppConfig.fullAccess(ctx), ScheduleStore.list(ctx).map { s ->
                    "${ScheduleTimes.describe(s)} ${appName(s.targetPackage)}${if (s.enabled) "" else "（停用）"}：${s.goal.lines().first()}" }, config.durationMinutes, config.maxSteps)
            val caps = Capabilities.enabled(AssistantPrefs.disabled(ctx)) + Mcp.capabilities(McpStore.list(ctx))
            pendingResume = null
            runAssistant(id, caps, config) {
                newClient().turn(config, caps, history, text + hint, java.time.LocalDate.now().toString(),
                    Skills.catalog(SkillStore.list(ctx)), AppConfig.fullAccess(ctx)) { cap, args -> AssistantTools.read(ctx, cap, args, caps) }
            }
            return true
        } catch (e: Exception) { toast(e.message ?: e.javaClass.simpleName); return false }
    }

    /** 在后台调用模型，回到主线程处理结果。[before] 在处理结果前执行（例如写一条状态）。 */
    private fun runAssistant(chat: String, caps: List<Capabilities.Capability>, config: RunConfig, before: () -> Unit = {},
                             call: () -> AssistantClient.Outcome) {
        assistantBusy = true; tick++
        viewModelScope.launch {
            val out = withContext(Dispatchers.IO) { runCatching(call).getOrElse { AssistantClient.Outcome.Failed(it.javaClass.simpleName) } }
            assistantBusy = false
            before()
            handleOutcome(out, chat, caps, config); tick++
        }
    }

    /** 处理一次模型结果：回答写进会话；提议的能力在完全放开时直接执行，否则生成确认卡。测试也从这里进入。 */
    internal fun handleOutcome(out: AssistantClient.Outcome, id: String, caps: List<Capabilities.Capability>, config: RunConfig) {
        when (out) {
            is AssistantClient.Outcome.Answer -> ChatStore.append(ctx, id, "answer", out.text)
            is AssistantClient.Outcome.Failed -> ChatStore.append(ctx, id, "status", "助手出错：" + StatusLabels.reason(out.code))
            is AssistantClient.Outcome.Propose -> {
                if (out.text.isNotBlank()) ChatStore.append(ctx, id, "thought", out.text)
                // 完全放开：所有能放开的都不再逐项确认，直接执行并把做了什么写进会话；底线由设备照常强制。
                val auto = AppConfig.fullAccess(ctx)
                if (out.capability.risk == Capabilities.Risk.EXTERNAL) {
                    val p = McpProposal(out.capability, out.args, out.resume, id, caps, config)
                    if (auto) {
                        ChatStore.append(ctx, id, "status", "完全放开：调用外部工具 ${out.capability.title}（${AssistantTools.mcpHost(ctx, out.capability) ?: "?"}），参数：" + out.args.toString().take(500))
                        answerMcp(p, true)
                    } else pendingMcp = p
                    return
                }
                val args = out.args
                val apps = runCatching { AppPicker.launchable(ctx) }.getOrDefault(emptyList())
                // 执行手机任务会开始一次运行，本轮到此结束；其他本机能力在你决定后接着规划。
                pendingResume = out.resume?.let { AssistantPending(it, id, caps, config) }
                /** 参数不对时告诉你，也把原因交回助手让它改正后再提。 */
                fun invalid(note: String) { ChatStore.append(ctx, id, "status", note); resumeAssistant("ERROR: $note") }
                fun finished(note: String, statusText: String = note) { ChatStore.append(ctx, id, "status", statusText); resumeAssistant(done(note)) }
                when (out.capability.name) {
                    Capabilities.RUN_TASK -> {
                        val execution = TaskExecution.draft(args.optString("execution_mode"), args.optString("duration_minutes"), args.optString("stop_condition"))
                            .getOrElse { invalid("执行参数不对：${it.message}"); return }
                        val goal = args.optString("goal").trim()
                        val pkg = args.optString("app").takeIf { it.isNotBlank() }?.let { AppMatcher.resolve(it, apps) }
                            ?: AppMatcher.inGoal(goal, apps).firstOrNull()
                        if (goal.isEmpty() || pkg == null || pkg == ctx.packageName) { invalid("没认出要用哪个应用，请在目标里写上应用名"); return }
                        ChatStore.append(ctx, id, "status", "准备执行：$goal")
                        selectChat(id); target = pkg
                        if (send(goal, execution = execution)) pendingResume = null
                        else invalid("屏幕任务未启动，请检查就绪状态或参数")
                    }
                    Capabilities.CREATE_SCHEDULE -> {
                        val draft = Capabilities.scheduleDraft(args.optString("goal"), args.optString("time"), args.optString("days"),
                            args.optString("kind"), args.optString("interval"), args.optString("unit"), args.optString("date"))
                            .getOrElse { invalid("定时任务参数不对：${it.message}"); return }
                            .copy(execution = TaskExecution.draft(args.optString("execution_mode"), args.optString("duration_minutes"), args.optString("stop_condition"))
                                .getOrElse { invalid("单轮执行参数不对：${it.message}"); return })
                        val pkgs = AppMatcher.inGoal(draft.goal, apps).filter { it != ctx.packageName }
                        if (pkgs.isEmpty()) { invalid("定时任务的目标里没认出应用，请写上应用名"); return }
                        if (auto) runCatching { AssistantTools.createSchedule(ctx, draft, pkgs) }
                            .onSuccess { finished(it) }.onFailure { invalid("创建失败：${it.message}") }
                        else pendingSchedule = ScheduleProposal(draft, pkgs, id)
                    }
                    Capabilities.DELETE_SCHEDULE -> {
                        val s = ScheduleStore.get(ctx, args.optString("id")) ?: run { invalid("没有这个定时任务"); return }
                        if (auto) finished(AssistantTools.deleteSchedule(ctx, s)) else pendingDelete = DeleteProposal(s, id)
                    }
                    Capabilities.ADD_KNOWLEDGE -> {
                        val content = args.optString("content").trim().take(5000)
                        if (content.isEmpty()) { invalid("没有要保存的内容"); return }
                        val title = args.optString("title").trim().take(60).ifBlank { content.lines().first().take(30) }
                        // 完全放开时直接保存，全文显示在会话里，可在「设置 → 知识库」修改或删除。
                        if (auto) runCatching { AssistantTools.addKnowledge(ctx, title, content, id) }
                            .onSuccess { finished("已存入知识库：$it", "已存入知识库：$it（可在「设置 → 知识库」修改或删除）\n$content") }
                            .onFailure { invalid("保存失败：${it.message}") }
                        else pendingNote = NoteProposal(title, content, id, true)
                    }
                    Capabilities.CREATE_SKILL -> {
                        val name = args.optString("name").trim(); val desc = args.optString("description").trim(); val body = args.optString("body").trim()
                        if (name.isEmpty() || body.isEmpty()) { invalid("技能缺少名字或步骤"); return }
                        val sp = SkillProposal(name.take(Skills.MAX_NAME), desc.take(Skills.MAX_DESCRIPTION), body.take(Skills.MAX_BODY), id)
                        if (auto) runCatching { AssistantTools.saveSkill(ctx, sp.name, sp.description.ifBlank { sp.name }, sp.body) }
                            .onSuccess { saved ->
                                val warn = Skills.warnings("${sp.name}\n${sp.description}\n${sp.body}")
                                finished("已保存技能：$saved", "已保存技能：$saved（可在「设置 → 技能」查看、停用或删除）" + warn.joinToString("") { "\n⚠ $it" } + "\n" + sp.body)
                            }.onFailure { invalid("保存技能失败：${it.message}") }
                        else pendingSkill = sp
                    }
                    else -> invalid("这个能力还不能使用")
                }
            }
        }
    }

    /** 本机能力确认卡关闭后：把结果（已完成 / 你没同意 / 出错）交回助手，让它接着做计划里剩下的步骤。 */
    private fun resumeAssistant(result: String) {
        val p = pendingResume ?: return
        pendingResume = null
        runAssistant(p.chat, p.caps, p.config) {
            newClient().resume(p.config, p.caps, p.resume, result, AppConfig.fullAccess(ctx)) { cap, args -> AssistantTools.read(ctx, cap, args, p.caps) }
        }
    }
    private fun done(note: String) = "DONE: $note"
    private fun declined(note: String) = "USER_DECLINED: $note. Do not propose the same thing again; continue with the rest of the plan if it does not depend on it, otherwise answer."
    /** 写一条状态，并把结果交回助手。 */
    private fun closeCard(chat: String, note: String, ok: Boolean) { ChatStore.append(ctx, chat, "status", note); tick++; resumeAssistant(if (ok) done(note) else declined(note)) }

    // ───────── 确认卡的回答 ─────────

    /** 外部工具：允许或拒绝后在后台执行，再带着结果让助手接着规划。 */
    fun answerMcp(p: McpProposal, allowed: Boolean) {
        pendingMcp = null
        val r = p.resume ?: run { ChatStore.append(ctx, p.chat, "status", if (allowed) "已调用" else "没有调用外部工具"); tick++; return }
        runAssistant(p.chat, p.caps, p.config,
            before = { ChatStore.append(ctx, p.chat, "status", if (allowed) "已调用外部工具：${p.cap.title}" else "没有调用外部工具：${p.cap.title}") }) {
            val result = if (allowed) AssistantTools.callMcp(ctx, p.cap, p.args) else "USER_DECLINED: the user did not allow this call; do not try it again, answer without it."
            newClient().resume(p.config, p.caps, r, result, AppConfig.fullAccess(ctx)) { cap, args -> AssistantTools.read(ctx, cap, args, p.caps) }
        }
    }

    fun answerSchedule(allow: Boolean) {
        val p = pendingSchedule ?: return
        pendingSchedule = null
        if (!allow) { closeCard(p.chat, "没有创建定时任务", false); return }
        runCatching { AssistantTools.createSchedule(ctx, p.draft, p.packages) }
            .onSuccess { closeCard(p.chat, it, true) }
            .onFailure { ChatStore.append(ctx, p.chat, "status", "创建失败：${it.message}"); tick++; resumeAssistant("ERROR: 创建失败：${it.message}") }
    }

    fun answerDelete(allow: Boolean) {
        val p = pendingDelete ?: return
        pendingDelete = null
        if (allow) closeCard(p.chat, AssistantTools.deleteSchedule(ctx, p.schedule), true) else closeCard(p.chat, "没有删除", false)
    }

    /** 用户在某次结果上点“存入知识库”。 */
    fun proposeNote(title: String, content: String) { pendingNote = NoteProposal(title, content, chatId, false) }

    /** 知识库：[title]/[content] 是用户可能改过的内容；null 表示取消。保存失败时卡片保留，可以改了再试。 */
    fun answerNote(title: String?, content: String?) {
        val p = pendingNote ?: return
        if (title == null || content == null) {
            pendingNote = null; tick++
            if (p.fromAssistant) closeCard(p.chat, "没有存入知识库", false)
            return
        }
        runCatching { AssistantTools.addKnowledge(ctx, title, content, p.chat) }
            .onSuccess { saved ->
                pendingNote = null
                if (p.fromAssistant) closeCard(p.chat, "已存入知识库：$saved", true) else { ChatStore.append(ctx, p.chat, "status", "已存入知识库：$saved"); tick++ }
            }.onFailure { toast(it.message ?: "保存失败") }
    }

    /** 技能：参数为用户可能改过的内容；null 表示不要。保存失败时卡片保留。 */
    fun answerSkill(name: String?, description: String?, body: String?) {
        val p = pendingSkill ?: return
        if (name == null || description == null || body == null) { pendingSkill = null; closeCard(p.chat, "没有保存技能", false); return }
        runCatching { AssistantTools.saveSkill(ctx, name, description, body) }
            .onSuccess { pendingSkill = null; closeCard(p.chat, "已保存技能：$it", true) }
            .onFailure { toast(it.message ?: "保存失败") }
    }

    // ───────── 模型快速设置 ─────────

    /** 选了服务商、填了 Key：保存并做一次连接测试。 */
    fun quickSetup(preset: com.lingshou.ai.core.ModelPreset, key: String): Boolean = runCatching {
        check(!RunService.active) { "有任务在运行，请先停止" }
        val url = ModelEndpointInput.normalize(preset.endpoint)
        val cur = AppConfig.load(ctx)
        AppConfig.save(ctx, cur.copy(aiEnabled = true, aiEndpoint = url, aiModel = preset.model,
            aiThinking = if (com.lingshou.ai.core.ThinkingLevel.supported(url, preset.model)) cur.aiThinking else com.lingshou.ai.core.ThinkingLevel.OFF,
            perceptionMode = if (!preset.supportsImages) PerceptionMode.TEXT_ONLY else if (cur.perceptionMode == PerceptionMode.WINDOW_ONLY) PerceptionMode.HYBRID else cur.perceptionMode))
        SecretStore.setKey(ctx, key, url)
        tick++
        probe(url, preset.model, key)
    }.onFailure { toast(it.message ?: "无法保存") }.isSuccess

    /** 用已保存的地址、模型和 Key 测试连接。 */
    fun probeSaved() {
        val c = AppConfig.load(ctx)
        val k = SecretStore.getKey(ctx, c.aiEndpoint)
        if (k == null) toast("请先保存 API Key") else probe(c.aiEndpoint, c.aiModel, k)
    }

    /** 连接测试在后台；成功只记录“地址+模型测试通过”，不记录 Key 或回复内容。 */
    private fun probe(url: String, model: String, key: String) {
        val thinking = AppConfig.load(ctx).aiThinking
        setupBusy = true; setupMessage = null
        viewModelScope.launch {
            val r = withContext(Dispatchers.IO) { runCatching { ModelProbe.run(url, model, key, false, thinking = thinking) }.getOrElse { ModelProbe.Result(false, "AI_REQUEST_FAILED", 0) } }
            setupBusy = false
            if (r.ok) Readiness.recordProbe(ctx, url, model)
            setupMessage = r.ok to (if (r.ok) "连接成功 · %.1f 秒".format(r.latencyMs / 1000.0) else StatusLabels.reason(r.code))
            tick++
        }
    }
}
