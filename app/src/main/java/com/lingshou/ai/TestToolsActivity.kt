package com.lingshou.ai

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lingshou.ai.core.*
import kotlinx.coroutines.delay
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 测试工具（Compose）：规则模式 / 自动探索的配置、开始前确认、运行状态、运行记录与历史报告。
 * 与原测试页逻辑一致：表单只改目标、规则、时长和白名单，其余设置沿用「设置」里保存的值；每次开始都要重新勾选确认。
 */
class TestToolsActivity : ComponentActivity() {
    // ── 表单（只在本页面内，开始或保存时写入配置）──
    private var target by mutableStateOf("")
    private var manualTarget by mutableStateOf(false)
    private var rules by mutableStateOf("")
    private var agent by mutableStateOf(false)
    private var minutes by mutableStateOf("120")
    private var labels by mutableStateOf("")
    private var ids by mutableStateOf("")
    private var consent by mutableStateOf(false)
    private var cloudConsent by mutableStateOf(false)
    private var tick by mutableIntStateOf(0)
    private var dialog by mutableStateOf<(@Composable () -> Unit)?>(null)
    private var pendingExportRun: String? = null
    private val exporting = AtomicBoolean(false)
    private var lastSession: SessionState? = null
    private var wasActive = false

    override fun onCreate(savedInstanceState: Bundle?) {
        // 键盘弹出时只由 Compose 的 imePadding 让出位置（窗口不再整体上推），避免空白和标题栏被推出屏幕。
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        val c = config()
        target = c.targetPackage; rules = c.rulesText; agent = c.agentMode; minutes = c.durationMinutes.toString()
        labels = c.allowLabels.sorted().joinToString("\n"); ids = c.allowResourceIds.sorted().joinToString("\n")
        lastSession = runCatching { SessionStore(this).loadLatest() }.getOrNull()
        setContent { AppTheme { Screen() } }
    }

    override fun onResume() {
        super.onResume()
        if (!VirtualScreen.active) RunService.instance?.pauseForUser() // 在控制器自己的界面上时暂停，避免误操作
        AppPicker.clearCache()
        ExplorerService.instance?.overlay?.cancelCapture()
        if (!RunService.active) lastSession = runCatching { SessionStore(this).loadLatest() }.getOrNull()
        handleCapture()
        tick++
    }

    private fun config(): RunConfig = runCatching { AppConfig.load(this) }.getOrElse { RunConfig(AppConfig.DEMO) }
    private fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_LONG).show()
    private fun guard(action: () -> Unit) { try { action() } catch (e: Exception) { toast(e.message ?: e.javaClass.simpleName) } }
    private fun appName(pkg: String) = when { pkg.isBlank() -> "尚未选择应用"; pkg == AppConfig.DEMO -> "内置离线沙盒"; else -> AppPicker.info(this, pkg)?.first ?: "未找到该应用" }
    private fun lines(text: String) = text.lines().map { it.trim() }.filter { it.isNotEmpty() }

    private fun openTarget(pkg: String) {
        val launch = packageManager.getLaunchIntentForPackage(pkg) ?: run { toast("找不到目标应用的启动入口，请确认已安装"); return }
        try { startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (e: Exception) { toast("无法打开目标应用，请手动打开它") }
    }

    // ───────── 校验与动作（与原测试页一致）─────────
    private fun validated(requireConsent: Boolean): RunConfig {
        val saved = config()
        check(!requireConsent || consent) { "请在「开始前确认」中勾选授权" }
        check(rules.isBlank() || saved.aiEnabled) { "填写了处理规则时需要在「设置 › 模型」里启用模型" }
        check(!agent || rules.isNotBlank()) { "Agent 模式请填写要完成的目标" }
        check(!requireConsent || !saved.aiEnabled || cloudConsent) { "启用模型时须勾选数据外发同意" }
        val m = minutes.trim().toIntOrNull() ?: error("「运行时长」请填写分钟数")
        val c = runCatching {
            // 测试页的运行是单应用：清除对话里设置的跨应用和完全放开。
            saved.copy(targetPackage = target.trim(), rulesText = rules.trim(), agentMode = agent, durationMinutes = m,
                allowLabels = lines(labels).toSet(), allowResourceIds = lines(ids).toSet(),
                extraPackages = emptyList(), askForApps = false, fullAccess = false,
                executionMode = com.lingshou.ai.core.TaskExecution.Mode.UNTIL_DONE, stopCondition = "")
        }.getOrElse { throw IllegalStateException(it.message ?: "配置无效") }
        check(c.targetPackage != packageName) { "不能将控制器自己设为目标" }
        check(packageManager.getLaunchIntentForPackage(c.targetPackage) != null) { "该应用没有可见启动入口，请确认已安装且包名正确" }
        check(!c.aiEnabled || Build.VERSION.SDK_INT >= 34 || c.perceptionMode in setOf(PerceptionMode.AUTO, PerceptionMode.TEXT_ONLY)) {
            "窗口图像和混合模式需 Android 14+，请在「设置 › 感知与速度」改用自动或仅文本" }
        check(c.rulesText.isBlank() || c.aiMaxRequests > 0) { "规则模式的模型请求数必须大于 0（设置 › 感知与速度）" }
        check(!c.agentMode || c.perceptionMode != PerceptionMode.WINDOW_ONLY) { "Agent 模式需要控件列表，请把感知方式改为自动、仅文本或混合" }
        check(!c.aiEnabled || SecretStore.hasKey(this, c.aiEndpoint)) { "请先在「设置 › 模型」为当前服务保存 API Key" }
        return c
    }

    private fun prerequisites() {
        check(ExplorerService.instance != null) { "请先开启无障碍服务" }
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 9)
            error("请允许通知后再开始：运行中必须有可见的停止按钮")
        }
    }

    private fun save() = guard {
        check(!RunService.active) { "运行中不能修改当前会话设置" }
        AppConfig.save(this, validated(requireConsent = false)); toast("配置已保存，下次启动生效")
    }

    private fun start() = guard {
        check(!exporting.get() && !RunService.active && RunService.instance == null) { "已有会话正在运行或停止中" }
        val c = validated(requireConsent = true); prerequisites()
        AppConfig.save(this, c)
        startForegroundService(Intent(this, RunService::class.java).setAction(RunService.START))
        cloudConsent = false
        // 由前台界面打开目标：部分系统会拦截后台服务拉起其他应用。
        openTarget(c.targetPackage)
        toast("会话已启动，正在打开目标应用")
    }

    private fun resume() = guard {
        check(!RunService.active && RunService.instance == null) { "已有会话正在运行" }
        check(consent) { "请在「开始前确认」中勾选授权" }
        prerequisites()
        val s = SessionStore(this).loadLatest() ?: error("未找到检查点")
        check(!s.finished) { "该会话已结束：${StatusLabels.reason(s.endReason)}" }
        check(s.config.targetPackage == target.trim()) { "检查点的目标是 ${s.config.targetPackage}，请先选择该应用" }
        check(!s.config.aiEnabled || (cloudConsent && SecretStore.hasKey(this, s.config.aiEndpoint))) { "恢复带模型的会话需勾选外发同意，并保留 API Key" }
        check(!s.config.aiEnabled || Build.VERSION.SDK_INT >= 34 || s.config.perceptionMode in setOf(PerceptionMode.AUTO, PerceptionMode.TEXT_ONLY)) { "该检查点的图像模式需要 Android 14+" }
        val c = s.config
        val summary = "目标　${appName(c.targetPackage)}\n" +
            "模型　${if (c.aiEnabled) "${c.aiModel} · ${c.perceptionMode}" else "未启用"}\n" + (if (c.aiEnabled) "服务　${c.aiEndpoint}\n" else "") +
            "时效　响应 ${c.visionCacheTtlMs}ms · 观察 ${c.captureMaxAgeMs}ms\n" + (if (c.relaxed) "模式　宽松模式（不按页面阻塞）\n" else "") +
            "规则　${c.rulesText.ifBlank { "自动探索模式" }}\n\n将使用检查点里的配置，表单中未保存的修改不会生效。"
        dialog = {
            AlertDialog(onDismissRequest = { dialog = null }, title = { Text("恢复中断的会话") }, text = { Text(summary) },
                confirmButton = { Button(onClick = { dialog = null; guard {
                    check(!RunService.active && RunService.instance == null) { "已有会话运行或正在停止" }
                    check(!s.config.aiEnabled || SecretStore.hasKey(this, s.config.aiEndpoint)) { "恢复配置与当前 Key 的服务不匹配" }
                    startForegroundService(Intent(this, RunService::class.java).setAction(RunService.RESUME).putExtra(RunService.RESUME_RUN_ID, s.runId))
                    cloudConsent = false
                } }) { Text("确认恢复") } },
                dismissButton = { TextButton(onClick = { dialog = null }) { Text("取消") } })
        }
    }

    private fun confirmStop() {
        dialog = {
            AlertDialog(onDismissRequest = { dialog = null }, title = { Text("停止测试？") }, text = { Text("将立即停止输入并保存报告，之后可以导出。") },
                confirmButton = { Button(onClick = { dialog = null
                    if (RunService.active) startService(Intent(this, RunService::class.java).setAction(RunService.STOP)) },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)) { Text("停止并保存") } },
                dismissButton = { TextButton(onClick = { dialog = null }) { Text("取消") } })
        }
    }

    private fun writeExport(uri: Uri) {
        if (RunService.active) { toast("运行中不能导出，请先停止"); return }
        if (!exporting.compareAndSet(false, true)) return
        val run = pendingExportRun
        Thread {
            val result = runCatching {
                val out = contentResolver.openOutputStream(uri) ?: error("无法打开目标文件")
                out.use { if (run != null) SessionStore(this).export(run, it) else SessionStore(this).exportLatest(it) }
            }
            exporting.set(false); pendingExportRun = null
            runOnUiThread { toast(if (result.isSuccess) "报告已导出" else "导出失败：${result.exceptionOrNull()?.javaClass?.simpleName}") }
        }.start()
    }

    /** 多选确认；只返回用户勾选的项。 */
    private fun chooseItems(title: String, note: String?, items: List<String>, preChecked: Boolean, onDone: (List<String>) -> Unit) {
        if (items.isEmpty()) { toast(note ?: "没有可加入的项目"); return }
        dialog = {
            val checked = remember { mutableStateListOf(*Array(items.size) { preChecked }) }
            AlertDialog(onDismissRequest = { dialog = null }, title = { Text(title) },
                text = {
                    Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                        note?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary, modifier = Modifier.padding(bottom = 8.dp)) }
                        items.forEachIndexed { i, item ->
                            Row(Modifier.fillMaxWidth().clickable { checked[i] = !checked[i] }, verticalAlignment = Alignment.CenterVertically) {
                                Checkbox(checked[i], { checked[i] = it }); Text(item, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                },
                confirmButton = { Button(onClick = { dialog = null
                    val picked = items.filterIndexed { i, _ -> checked[i] }
                    if (picked.isEmpty()) toast("未选择任何项目") else onDone(picked) }) { Text("加入") } },
                dismissButton = { TextButton(onClick = { dialog = null }) { Text("取消") } })
        }
    }

    private fun addAllowed(newLabels: List<String>, newIds: List<String>) {
        fun merge(current: String, add: List<String>): Pair<String, Int> {
            val have = lines(current)
            val extra = add.map { it.trim() }.filter { it.isNotEmpty() && it !in have }.distinct()
            return (have + extra).joinToString("\n") to extra.size
        }
        val (l, a) = merge(labels, newLabels); val (i, b) = merge(ids, newIds)
        labels = l; ids = i
        toast(if (a + b > 0) "已加入 ${a + b} 项，保存或开始测试后生效" else "所选项目已在白名单中")
    }

    private fun extractFromRules() = guard {
        val quoted = RuleHints.quotedLabels(rules)
        check(quoted.isNotEmpty()) { "规则里没有加引号的按钮文字，例如：点击“下一关”" }
        val hints = RuleHints.missingFrom(lines(labels), quoted)
        check(hints.isNotEmpty()) { "规则里的按钮文字都已在白名单中" }
        val risky = hints.filter { it.risky }.map { it.label }
        chooseItems("加入白名单", risky.takeIf { it.isNotEmpty() }?.let { "含风险词，已排除：${it.joinToString("、")}" },
            hints.filter { !it.risky }.map { it.label }, preChecked = true) { addAllowed(it, emptyList()) }
    }

    private fun beginCapture() = guard {
        check(!RunService.active) { "运行中不能采集，请先停止会话" }
        val service = ExplorerService.instance ?: error("请先开启无障碍服务")
        val pkg = target.trim()
        check(pkg.isNotEmpty() && packageManager.getLaunchIntentForPackage(pkg) != null) { "请先选择可启动的目标应用" }
        service.overlay?.beginCapture(pkg) ?: error("无障碍服务未就绪")
        check(service.launchTarget(pkg)) { "无法打开目标应用" }
    }

    /** 悬浮条采集结果回到本页后，由用户逐项选择加入白名单（默认不勾选）。 */
    private fun handleCapture() {
        val captured = ScreenCapture.pending ?: return
        ScreenCapture.pending = null
        val safe = captured.filter { !it.risky }
        val risky = captured.filter { it.risky }.map { it.label }
        val items = safe.map { if (it.label.isNotBlank()) it.label else "ID：${it.resourceId}" }
        val note = listOfNotNull("采集到 ${captured.size} 个可点击控件".takeIf { captured.isNotEmpty() },
            "已排除风险项：${risky.joinToString("、")}".takeIf { risky.isNotEmpty() },
            "该页面像是广告/支付/登录等风险场景".takeIf { ScreenCapture.riskyScene }).joinToString("；").ifEmpty { null }
        if (items.isEmpty()) { toast(note ?: "当前页面没有可加入的可点击控件"); return }
        chooseItems("加入白名单", note, items, preChecked = false) { picked ->
            val chosen = safe.filterIndexed { i, _ -> items[i] in picked }
            addAllowed(chosen.filter { it.label.isNotBlank() }.map { it.label }, chosen.filter { it.label.isBlank() }.map { it.resourceId })
        }
    }

    private fun templates() {
        val mine = RuleTemplates.load(this)
        val all = RuleTemplates.builtIns + mine
        fun apply(t: RuleTemplates.Template) {
            rules = t.rules
            val safe = t.labels.filter { !GamePolicy.dangerous(it) }
            if (safe.isNotEmpty()) addAllowed(safe, emptyList()) else toast("已套用「${t.name}」")
        }
        dialog = {
            AlertDialog(onDismissRequest = { dialog = null }, title = { Text("套用规则模板") },
                text = {
                    Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                        all.forEach { t ->
                            Row(Modifier.fillMaxWidth().clickable {
                                if (rules.isBlank()) { dialog = null; apply(t) }
                                else dialog = {
                                    AlertDialog(onDismissRequest = { dialog = null }, title = { Text("替换当前规则？") },
                                        text = { Text("当前规则将被「${t.name}」替换，模板中的按钮文字会加入白名单。") },
                                        confirmButton = { Button(onClick = { dialog = null; apply(t) }) { Text("替换") } },
                                        dismissButton = { TextButton(onClick = { dialog = null }) { Text("取消") } })
                                }
                            }.padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text((if (t.builtIn) "示例 · " else "") + t.name, Modifier.weight(1f))
                                if (!t.builtIn) TextButton(onClick = {
                                    guard { RuleTemplates.save(this@TestToolsActivity, RuleTemplates.load(this@TestToolsActivity).filter { it.name != t.name }) }
                                    dialog = null; toast("已删除「${t.name}」")
                                }) { Text("删除", color = MaterialTheme.colorScheme.error) }
                            }
                        }
                    }
                },
                confirmButton = { TextButton(onClick = { dialog = null }) { Text("关闭") } })
        }
    }

    private fun saveTemplate() = guard {
        check(rules.isNotBlank()) { "请先填写规则" }
        dialog = {
            var name by remember { mutableStateOf("") }
            AlertDialog(onDismissRequest = { dialog = null }, title = { Text("保存规则模板") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("保存当前规则和按钮白名单，不包含 API Key 或模型设置。", style = MaterialTheme.typography.bodySmall)
                        OutlinedTextField(name, { name = it }, singleLine = true, label = { Text("模板名称，例如：某游戏闯关") })
                    }
                },
                confirmButton = { Button(onClick = { guard {
                    RuleTemplates.save(this, RuleTemplates.upsert(RuleTemplates.load(this), RuleTemplates.Template(name.trim(), rules.trim(), lines(labels))))
                    dialog = null; toast("模板已保存")
                } }) { Text("保存") } },
                dismissButton = { TextButton(onClick = { dialog = null }) { Text("取消") } })
        }
    }

    // ───────── 界面 ─────────
    @OptIn(ExperimentalMaterial3Api::class)
    @Composable
    private fun Screen() {
        LaunchedEffect(Unit) { while (true) { delay(1_000); tick++ } }
        val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri -> uri?.let { writeExport(it) } }
        fun export(runId: String?, name: String) = guard {
            check(!RunService.active) { "请先停止当前会话" }
            check(runId != null || SessionStore(this).loadLatest() != null) { "还没有报告" }
            pendingExportRun = runId; exportLauncher.launch(name)
        }
        val active = RunService.active
        if (wasActive && !active) lastSession = runCatching { SessionStore(this).loadLatest() }.getOrNull()
        wasActive = active
        Scaffold(topBar = {
            TopAppBar(title = { Text("测试工具") }, navigationIcon = {
                IconButton(onClick = { finish() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回") }
            })
        }, bottomBar = { BottomActions(active) }) { pad ->
            Column(Modifier.padding(pad).fillMaxSize().imePadding().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                StatusCard(active, tick) { export(null, "UIExplorer-report.zip") }
                TimelineCard(tick)
                HistoryCard { s -> export(s.runId, "UIExplorer-report-${java.text.SimpleDateFormat("MMddHHmm", java.util.Locale.getDefault()).format(java.util.Date(s.startWallMs))}.zip") }
                Header("测试配置")
                TargetCard(); RulesCard(); DurationCard(); AllowCard(); ConfirmCard()
                Text("不会自动确认真实支付、提现、推广安装或反复观看广告。截图可能包含个人信息。",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp))
                Spacer(Modifier.height(16.dp))
            }
        }
        dialog?.invoke()
    }

    @Composable
    private fun Header(text: String) = Text(text, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 4.dp, top = 4.dp))

    @Composable
    private fun Section(title: String, subtitle: String? = null, trailing: (@Composable () -> Unit)? = null, content: @Composable ColumnScope.() -> Unit) {
        Card(shape = RoundedCornerShape(16.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(title, style = MaterialTheme.typography.titleMedium)
                        subtitle?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    }
                    trailing?.invoke()
                }
                content()
            }
        }
    }

    @Composable
    private fun StatusCard(active: Boolean, @Suppress("UNUSED_PARAMETER") refresh: Int, onExport: () -> Unit) {
        val live = RunService.live
        val s = lastSession
        val tone = when {
            active && live != null && live.target == RunService.targetPackage -> StatusLabels.tone(live, true)
            active -> StatusLabels.Tone.RUNNING
            s == null -> StatusLabels.Tone.IDLE
            s.finished -> StatusLabels.Tone.DONE
            else -> StatusLabels.Tone.WARN
        }
        val scheme = MaterialTheme.colorScheme
        val (pill, color) = when (tone) {
            StatusLabels.Tone.IDLE -> "未运行" to scheme.onSurfaceVariant
            StatusLabels.Tone.RUNNING -> "运行中" to Color(0xFF16A34A)
            StatusLabels.Tone.PAUSED -> "已暂停" to scheme.tertiary
            StatusLabels.Tone.WARN -> (if (active) "需要注意" else "已中断") to scheme.tertiary
            StatusLabels.Tone.DONE -> "已结束" to scheme.primary
        }
        Card(shape = RoundedCornerShape(20.dp)) {
            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("● $pill", color = color, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.weight(1f))
                    Text(when { active -> appName(live?.target ?: RunService.targetPackage); s != null -> appName(s.config.targetPackage); else -> "" },
                        style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                val (big, caption) = when {
                    active && live != null -> StatusLabels.duration(live.remainingMs) to "剩余时间 · 共 ${StatusLabels.duration(live.durationMs)}" + if (live.paused) " · 暂停中计时不停止" else ""
                    active -> "--:--" to "正在启动会话…"
                    s == null -> "准备就绪" to "完成下方设置后点击「开始测试」"
                    s.finished -> "上次会话已结束" to StatusLabels.reason(s.endReason)
                    else -> "上次会话已中断" to "可从检查点恢复，或开始新会话"
                }
                Text(big, fontSize = if (active) 40.sp else 26.sp, fontWeight = FontWeight.Bold)
                Text(caption, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
                if (active && live != null && live.durationMs > 0)
                    LinearProgressIndicator(progress = { ((live.durationMs - live.remainingMs).toFloat() / live.durationMs).coerceIn(0f, 1f) }, Modifier.fillMaxWidth(),
                        color = if (live.paused) scheme.tertiary else scheme.primary)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val stats = when {
                        active && live != null -> listOf(live.attempts.toString(), live.transitions.toString(), if (live.aiEnabled) "${live.aiRequests}/${live.aiMax}" else "关闭")
                        !active && s != null -> listOf(s.attempts.toString(), s.verifiedTransitions.toString(), if (s.config.aiEnabled) "${s.aiRequests}/${s.config.aiMaxRequests}" else "关闭")
                        else -> listOf("–", "–", "–")
                    }
                    listOf("输入次数", "界面变化", "模型请求").forEachIndexed { i, name ->
                        Surface(shape = RoundedCornerShape(12.dp), color = scheme.surfaceContainerHighest, modifier = Modifier.weight(1f)) {
                            Column(Modifier.padding(10.dp)) { Text(stats[i], fontWeight = FontWeight.Bold, fontSize = 18.sp); Text(name, style = MaterialTheme.typography.bodySmall) }
                        }
                    }
                }
                if (active && live != null) {
                    val doing = if (live.paused) "已暂停：返回目标应用前请点「继续运行」" else StatusLabels.mode(live.mode)
                    val why = StatusLabels.reason(live.reason)
                    Text(if (why.isNotEmpty() && !live.paused) "$doing · $why" else doing, style = MaterialTheme.typography.bodyMedium)
                    Text(listOfNotNull(live.mode, live.reason.takeIf { it.isNotBlank() }, live.vision.takeIf { live.aiEnabled && it.isNotBlank() },
                        if (live.aiFailures > 0) "AI失败 ${live.aiFailures}" else null).joinToString(" · "),
                        fontFamily = FontFamily.Monospace, fontSize = 11.sp, color = scheme.onSurfaceVariant)
                } else if (active) Text(RunService.statusText, style = MaterialTheme.typography.bodyMedium)
                else if (s != null) Text(listOf(s.mode, s.endReason).filter { it.isNotBlank() }.distinct().joinToString(" · "),
                    fontFamily = FontFamily.Monospace, fontSize = 11.sp, color = scheme.onSurfaceVariant)
                // 规则/Agent 结果：本次进程内最近一次会话的回答，只在内存中。
                val answer = RunService.answer.takeIf { it.isNotBlank() && (active || s?.runId == RunService.answerRunId) }
                val plan = RunService.task.let { t -> t.plan.ifBlank { if (t.goal.isNotBlank()) "（规划中）" else "" } }.takeIf { active && it.isNotBlank() }
                if (answer != null || plan != null) Surface(shape = RoundedCornerShape(12.dp), color = scheme.secondaryContainer) {
                    Text(if (answer != null) "结果\n$answer" else RunService.task.goal.takeIf { it.isNotBlank() }?.let { "理解的目标：$it\n\n" }.orEmpty() +
                        (if (RunService.task.verifying) "正在复核是否完成\n" else "接下来\n") + plan, Modifier.padding(12.dp).fillMaxWidth())
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (active && live != null && !live.paused) Button(onClick = { openTarget(live.target) }) { Text("打开目标应用") }
                    if (!active && s != null) {
                        if (!s.finished) OutlinedButton(onClick = { resume() }) { Text("恢复会话") }
                        OutlinedButton(onClick = onExport) { Text("导出报告") }
                    }
                }
            }
        }
    }

    @Composable
    private fun TimelineCard(@Suppress("UNUSED_PARAMETER") refresh: Int) {
        val items = RunService.timeline.snapshot().takeLast(15).asReversed()
        if (items.isEmpty()) return
        Section("运行记录", "最近的决策与动作，只记录码值，不含界面文字") {
            items.forEach { e ->
                val action = mapOf("CLICK" to "点击", "BACK" to "返回", "SCROLL_FORWARD" to "向下滚动", "SCROLL_BACKWARD" to "向上滚动", "RELAUNCH" to "重启目标")[e.action]
                val head = when (e.kind) {
                    "action" -> (action ?: "动作") + (if (e.rule > 0) " · 规则 ${e.rule}" else "") + when (e.accepted) { true -> " · 已派发"; false -> " · 未执行"; null -> "" }
                    "vision" -> "模型"; "decision" -> "判断"; else -> "会话"
                }
                val why = if (e.kind == "action" && e.code.startsWith("RULE_DECISION_")) "" else StatusLabels.reason(e.code)
                val warn = e.accepted == false || e.code.contains("BLOCKED") || e.code.contains("REJECTED") || e.code.contains("EXHAUSTED")
                Text("${StatusLabels.duration(e.elapsedMs)}  $head" + if (why.isNotEmpty()) " · $why" else "", maxLines = 2,
                    style = MaterialTheme.typography.bodySmall, color = if (warn) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.onSurface)
            }
        }
    }

    @Composable
    private fun HistoryCard(onExport: (SessionState) -> Unit) {
        val runs = remember(lastSession?.runId, lastSession?.finished) { runCatching { SessionStore(this).runs() }.getOrDefault(emptyList()) }
        val fmt = remember { java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.getDefault()) }
        Section("历史报告", "最近的测试运行；可逐个导出（只含报告文件，不含截图与会话记录）") {
            if (runs.isEmpty()) Text("还没有测试运行。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            runs.take(10).forEach { s ->
                val mode = when { s.config.rulesText.isBlank() -> "自动探索"; s.config.agentMode -> "Agent"; else -> "规则" }
                val result = if (s.finished) StatusLabels.reason(s.endReason).take(14) else "已中断"
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("${fmt.format(java.util.Date(s.startWallMs))} · ${appName(s.config.targetPackage)}", maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text("$mode · $result · ${s.attempts} 次输入 · ${s.verifiedTransitions} 次变化", style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    TextButton(onClick = { onExport(s) }) { Text("导出") }
                }
            }
        }
    }

    @Composable
    private fun TargetCard() {
        Section("目标应用", "只选择你有权测试的 App") {
            val known = target.isBlank() || target == AppConfig.DEMO || AppPicker.info(this@TestToolsActivity, target) != null
            Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surfaceContainerHighest,
                modifier = Modifier.fillMaxWidth().clickable { AppPicker.show(this@TestToolsActivity, Ui(this@TestToolsActivity), { toast(it) }) { target = it } }) {
                Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(appName(target), fontWeight = FontWeight.SemiBold, color = if (known) Color.Unspecified else MaterialTheme.colorScheme.tertiary)
                        Text(target.ifEmpty { "点击从已安装应用中选择" }, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Text("更换", color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold)
                }
            }
            if (manualTarget) OutlinedTextField(target, { target = it.trim() }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("包名，例如 com.example.game") })
            Row {
                TextButton(onClick = { target = AppConfig.DEMO }) { Text("使用离线沙盒") }
                TextButton(onClick = { manualTarget = !manualTarget }) { Text(if (manualTarget) "收起包名输入" else "手动输入包名") }
            }
        }
    }

    @Composable
    private fun RulesCard() {
        val mode = when { rules.isBlank() -> "探索模式"; agent -> "Agent 模式"; else -> "规则模式" }
        Section("处理规则", "每行一条自然语言规则，按顺序优先", trailing = {
            AssistChip(onClick = {}, label = { Text(mode) })
        }) {
            OutlinedTextField(rules, { rules = it }, Modifier.fillMaxWidth(), minLines = 4, maxLines = 10,
                placeholder = { Text("例如：\n同时有“开始游戏”和“查看详情”时，点击“开始游戏”\n出现“下一关”时点击“下一关”") })
            Text("留空则使用自动探索模式。规则模式需要启用模型，且不能越过白名单和安全限制；不要在规则里写账号、密码或密钥。",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.clickable { agent = !agent }) {
                Column(Modifier.weight(1f)) {
                    Text("Agent 模式（按目标多步执行）")
                    Text("把上面的文字当作一个目标：模型边看边想、每步调用一个动作，完成后给出结果。默认按运行时长限制，仍受已设置的输入次数和请求额度约束。",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Switch(agent, { agent = it })
            }
            Row {
                TextButton(onClick = { templates() }) { Text("规则模板") }
                TextButton(onClick = { saveTemplate() }) { Text("保存为模板") }
            }
        }
    }

    @Composable
    private fun DurationCard() {
        Section("运行时长", "默认 2 小时；请连接电源并保持亮屏") {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(30 to "30 分钟", 60 to "1 小时", 120 to "2 小时", 240 to "4 小时").forEach { (v, name) ->
                    FilterChip(selected = minutes.trim() == v.toString(), onClick = { minutes = v.toString() }, label = { Text(name) })
                }
            }
            OutlinedTextField(minutes, { minutes = it.filter { c -> c.isDigit() }.take(4) }, Modifier.fillMaxWidth(), singleLine = true,
                label = { Text("自定义") }, suffix = { Text("分钟") }, isError = minutes.toIntOrNull()?.let { it in 1..1440 } != true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
            // 模型请求上限：自动计算时随时长变化；手动设置时提示能撑多久。
            val c = remember(tick) { runCatching { AppConfig.load(this@TestToolsActivity) }.getOrNull() }
            val m = minutes.toIntOrNull()?.takeIf { it in 1..1440 }
            if (c != null && c.aiEnabled && m != null) {
                val auto = AppConfig.quotaAuto(this@TestToolsActivity)
                val quota = if (auto) com.lingshou.ai.core.RequestQuota.forDuration(m, c.aiMinIntervalMs) else c.aiMaxRequests
                val lastsMin = quota.toLong() * c.aiMinIntervalMs / 60_000
                Text("模型请求上限 $quota 次（" + (if (auto) "随时长自动计算" else "手动设置") + "，最短间隔 ${c.aiMinIntervalMs / 1000} 秒）" +
                    (if (!auto && lastsMin < m) "：约 $lastsMin 分钟后用完，之后会停下等待。可在「设置 → 高级 → 感知与速度」调整。" else "。"),
                    style = MaterialTheme.typography.bodySmall,
                    color = if (!auto && lastsMin < m) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }

    @Composable
    private fun AllowCard() {
        Section("安全白名单", "只有完全匹配的控件才会被点击") {
            OutlinedTextField(labels, { labels = it }, Modifier.fillMaxWidth(), minLines = 3, maxLines = 8, label = { Text("允许的按钮文字（每行一个）") },
                supportingText = { Text("支付、奖励、安装等风险按钮即使在名单中也会被过滤。") })
            OutlinedTextField(ids, { ids = it }, Modifier.fillMaxWidth(), minLines = 2, maxLines = 6, label = { Text("允许的资源 ID（可选）") },
                placeholder = { Text("com.example.game:id/start") })
            Row {
                TextButton(onClick = { extractFromRules() }) { Text("从规则提取") }
                TextButton(onClick = { beginCapture() }) { Text("从目标界面采集") }
            }
            Text("宽松模式、文字输入等权限在「设置 › 权限与安全」。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }

    @Composable
    private fun ConfirmCard() {
        val aiEnabled = remember(tick) { config().aiEnabled }
        Section("开始前确认", "每次启动或恢复都需要重新勾选") {
            CheckRow(consent, "已确认有权在该应用上执行；不进行真实资金、安装或刷广告操作") { consent = it }
            if (aiEnabled) CheckRow(cloudConsent, "同意向「设置 › 模型」里的服务发送本次规则、必要的界面文字、本机记下的该应用经验（开启经验记忆时），以及需要时的完整屏幕截图（含键盘；未授权应用区域遮蔽）") { cloudConsent = it }
        }
    }

    @Composable
    private fun CheckRow(checked: Boolean, text: String, onChange: (Boolean) -> Unit) {
        Row(Modifier.fillMaxWidth().clickable { onChange(!checked) }, verticalAlignment = Alignment.CenterVertically) {
            Checkbox(checked, onChange); Text(text, style = MaterialTheme.typography.bodyMedium)
        }
    }

    @Composable
    private fun BottomActions(active: Boolean) {
        val paused = RunService.live?.paused == true
        Surface(tonalElevation = 3.dp) {
            Row(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 16.dp, vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                when {
                    !active -> {
                        OutlinedButton(onClick = { save() }, Modifier.weight(1f)) { Text("保存设置") }
                        Button(onClick = { start() }, Modifier.weight(1.6f)) { Text("开始测试") }
                    }
                    paused -> {
                        OutlinedButton(onClick = { confirmStop() }, Modifier.weight(1f)) { Text("停止", color = MaterialTheme.colorScheme.error) }
                        Button(onClick = { guard {
                            check(RunService.active) { "没有正在运行的会话" }
                            RunService.instance?.continueForUser(); openTarget(RunService.targetPackage)
                        } }, Modifier.weight(1.6f)) { Text("继续运行") }
                    }
                    else -> {
                        OutlinedButton(onClick = { confirmStop() }, Modifier.weight(1f)) { Text("停止", color = MaterialTheme.colorScheme.error) }
                        FilledTonalButton(onClick = { RunService.instance?.pauseForUser() }, Modifier.weight(1.6f)) { Text("暂停") }
                    }
                }
            }
        }
    }
}
