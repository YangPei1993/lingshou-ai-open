package com.lingshou.ai

import android.Manifest
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.horizontalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import com.lingshou.ai.core.ModelPresets
import com.lingshou.ai.core.ModelCatalog
import com.lingshou.ai.core.RequestQuota
import com.lingshou.ai.core.ParameterProfile
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.lingshou.ai.core.PerceptionMode
import com.lingshou.ai.core.RunConfig
import com.lingshou.ai.core.ThinkingLevel
import com.lingshou.ai.core.TypingPermission
import com.lingshou.ai.core.ExperienceMemory
import com.lingshou.ai.core.TaskJournal
import com.lingshou.ai.core.AppMatcher
import com.lingshou.ai.core.Schedule
import com.lingshou.ai.core.ScheduleTimes
import com.lingshou.ai.core.Capabilities
import com.lingshou.ai.core.KnowledgeBase
import com.lingshou.ai.core.Skill
import com.lingshou.ai.core.Skills
import com.lingshou.ai.core.Mcp
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * 设置（Compose）：首页 = 就绪状态 + 分组入口。「权限与安全」「数据与隐私」已改为 Compose 页面，
 * 直接读写 AppConfig（RunConfig 的校验照常生效）；其余分组暂时打开原设置页对应分组（单独打开，返回即回到这里）。
 */
class SettingsActivity : ComponentActivity() {
    companion object { const val EXTRA_PAGE = "settings.page" }
    private var page by mutableStateOf("home")
    private var tick by mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        // 键盘弹出时只由 Compose 的 imePadding 让出位置（窗口不再整体上推），避免空白和标题栏被推出屏幕。
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE) // 含 API Key 输入，禁止截图
        intent.getStringExtra(EXTRA_PAGE)?.takeIf { it in setOf("model", "perm", "data", "speed", "schedule", "memory", "caps", "knowledge", "skills", "mcp") }?.let { page = it }
        setContent { AppTheme { Screen() } }
    }

    override fun onResume() { super.onResume(); if (!VirtualScreen.active) RunService.instance?.pauseForUser(); tick++ }

    private fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_LONG).show()
    private fun config(): RunConfig = runCatching { AppConfig.load(this) }.getOrElse { RunConfig(AppConfig.DEMO) }

    /** 修改后整体保存；RunConfig 的约束（如坐标点击需要启用模型）不满足时提示且不保存。 */
    private fun update(change: (RunConfig) -> RunConfig): Boolean {
        if (RunService.active) { toast("有任务在运行，请先停止再修改设置"); return false }
        return runCatching { AppConfig.save(this, change(config())) }.onFailure { toast(it.message ?: "无法保存") }.isSuccess.also { tick++ }
    }

    private fun stepAction(step: Readiness.Step) = when (step) {
        Readiness.Step.ACCESSIBILITY -> Readiness.openAccessibility(this)
        Readiness.Step.NOTIFICATION -> if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 9) else Unit
        Readiness.Step.MODEL, Readiness.Step.PROBE -> page = "model"
    }

    @OptIn(ExperimentalMaterial3Api::class)
    @Composable
    private fun Screen() {
        BackHandler(enabled = page != "home") { leave() }
        val title = mapOf("home" to "设置", "perm" to "权限与安全", "data" to "数据与隐私", "memory" to "经验记忆", "schedule" to "定时任务", "caps" to "助手与能力", "knowledge" to "知识库", "skills" to "技能", "mcp" to "MCP 服务器", "model" to "模型", "speed" to "感知与速度")[page] ?: "设置"
        Scaffold(topBar = {
            TopAppBar(title = { Text(title) }, navigationIcon = {
                IconButton(onClick = { if (page == "home") finish() else leave() }) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                }
            })
        }) { pad ->
            // 模型页：表单可滚动，「测试连接」「保存」固定在底部。
            if (page == "model") { key(tick) { ModelPage(pad) }; return@Scaffold }
            if (page == "speed") { key(tick) { SpeedPage(pad) }; return@Scaffold }
            Column(Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                key(tick) {
                    when (page) {
                        "perm" -> PermPage()
                        "data" -> DataPage()
                        "memory" -> MemoryPage()
                        "schedule" -> SchedulePage()
                        "caps" -> CapabilityPage()
                        "knowledge" -> KnowledgePage()
                        "skills" -> SkillPage()
                        "mcp" -> McpPage()
                        else -> Home()
                    }
                }
                Spacer(Modifier.height(24.dp))
            }
        }
        if (askDiscard) AlertDialog(onDismissRequest = { askDiscard = false }, title = { Text("放弃未保存的修改？") },
            confirmButton = { TextButton(onClick = { askDiscard = false; formDirty = false; page = "home" }) { Text("放弃") } },
            dismissButton = { TextButton(onClick = { askDiscard = false }) { Text("继续编辑") } })
    }

    private var formDirty by mutableStateOf(false)
    private var askDiscard by mutableStateOf(false)
    private fun leave() { if (page in setOf("model", "speed") && formDirty) askDiscard = true else { formDirty = false; page = "home" } }

    // ───────── 感知与速度 ─────────
    /** 一个数值参数：名称、范围说明、单位、读写配置。 */
    private class Num(val key: String, val title: String, val hint: String, val unit: String,
        val get: (RunConfig) -> Long, val set: (RunConfig, Long) -> RunConfig)
    private val basicNums = listOf(
        Num("minutes", "单次任务最长时长", "1 – 1440", "分钟", { it.durationMinutes.toLong() }, { c, v -> c.copy(durationMinutes = v.toInt()) }),
        Num("interval", "最短调用间隔", "≥ 5000；画面变化后会提前到约 3 秒", "ms", { it.aiMinIntervalMs }, { c, v -> c.copy(aiMinIntervalMs = v) }),
        Num("quota", "单次任务最大请求数", "0 = 不调用模型", "次", { it.aiMaxRequests.toLong() }, { c, v -> c.copy(aiMaxRequests = v.toInt()) }),
        Num("edge", "图片最长边", "256 – 1536，小角标需要足够清晰", "px", { it.visionMaxImageEdge.toLong() }, { c, v -> c.copy(visionMaxImageEdge = v.toInt()) }))
    private val advancedNums = listOf(
        "运行控制" to listOf(
            Num("maxSteps", "最大输入次数", "0 表示不限制输入次数，仍受单轮时长限制", "次", { it.maxSteps }, { c, v -> c.copy(maxSteps = v) }),
            Num("tick", "页面轮询间隔", "500 – 30000", "ms", { it.tickMs }, { c, v -> c.copy(tickMs = v) }),
            Num("settle", "点击后验证窗口", "500 – 30000", "ms", { it.settleMs }, { c, v -> c.copy(settleMs = v) }),
            Num("ruleWait", "连续等待超时", "1000 – 600000，超时后需手动继续", "ms", { it.ruleWaitTimeoutMs }, { c, v -> c.copy(ruleWaitTimeoutMs = v) }),
            Num("stall", "探索无进展恢复阈值", "10000 – 300000", "ms", { it.stallMs }, { c, v -> c.copy(stallMs = v) }),
            Num("recoveries", "每轮最大恢复次数", "1 – 5", "次", { it.maxRecoveryAttempts.toLong() }, { c, v -> c.copy(maxRecoveryAttempts = v.toInt()) }),
            Num("maxPages", "页面指纹记忆上限", "16 – 4096", "", { it.maxPages.toLong() }, { c, v -> c.copy(maxPages = v.toInt()) }),
            Num("maxKeys", "操作/转移记忆上限", "32 – 16384", "", { it.maxActionKeys.toLong() }, { c, v -> c.copy(maxActionKeys = v.toInt()) })),
        "模型调用" to listOf(
            Num("timeout", "单次推理总超时", "2000 – 60000，含截图和网络", "ms", { it.aiTimeoutMs.toLong() }, { c, v -> c.copy(aiTimeoutMs = v.toInt()) }),
            Num("confidence", "动作最低置信度", "50 – 100", "%", { (it.visionConfidenceMin * 100).toLong() }, { c, v -> c.copy(visionConfidenceMin = v / 100.0) })),
        "截图与时效" to listOf(
            Num("ttl", "模型响应有效期", "1000 – 30000，从收到回复起算", "ms", { it.visionCacheTtlMs }, { c, v -> c.copy(visionCacheTtlMs = v) }),
            Num("captureAge", "观察最大年龄", "500 – 10000，请求前及执行前", "ms", { it.captureMaxAgeMs }, { c, v -> c.copy(captureMaxAgeMs = v) }),
            Num("quality", "JPEG 质量", "30 – 90", "", { it.visionJpegQuality.toLong() }, { c, v -> c.copy(visionJpegQuality = v.toInt()) }),
            Num("frames", "历史帧数上限", "1 – 3", "帧", { it.maxCachedFrames.toLong() }, { c, v -> c.copy(maxCachedFrames = v.toInt()) }),
            Num("pixelDiff", "像素哈希容差", "0 – 24，越小越严格", "", { it.visionPixelDiffBits.toLong() }, { c, v -> c.copy(visionPixelDiffBits = v.toInt()) }),
            Num("gestureMs", "手势点击时长", "40 – 400", "ms", { it.gestureDurationMs }, { c, v -> c.copy(gestureDurationMs = v) })),
        "日志与存储" to listOf(
            Num("storage", "报告磁盘上限", "10 – 1024", "MiB", { it.maxStorageMiB.toLong() }, { c, v -> c.copy(maxStorageMiB = v.toInt()) }),
            Num("checkpoint", "检查点间隔", "2000 – 300000", "ms", { it.checkpointMs }, { c, v -> c.copy(checkpointMs = v) }),
            Num("heartbeat", "报告/心跳间隔", "5000 – 300000", "ms", { it.heartbeatMs }, { c, v -> c.copy(heartbeatMs = v) })))
    private val allNums get() = basicNums + advancedNums.flatMap { it.second }

    /** 用表单里的文字重建配置；数字无效或越界时抛出带参数名的错误（越界由 RunConfig 校验）。 */
    private fun fromForm(base: RunConfig, values: Map<String, String>): RunConfig = allNums.fold(base) { c, n ->
        val v = values[n.key].orEmpty().trim().toLongOrNull() ?: error("「${n.title}」请填写数字")
        runCatching { n.set(c, v) }.getOrElse { error("「${n.title}」超出范围（${n.hint}）") }
    }

    @OptIn(ExperimentalLayoutApi::class)
    @Composable
    private fun SpeedPage(pad: PaddingValues) {
        val saved = remember { config() }
        val values = remember { mutableStateMapOf<String, String>().apply { allNums.forEach { put(it.key, it.get(saved).toString()) } } }
        var perception by remember { mutableStateOf(saved.perceptionMode) }
        var showAdvanced by remember { mutableStateOf(false) }
        var quotaAuto by remember { mutableStateOf(AppConfig.quotaAuto(this@SettingsActivity)) }
        // 自动计算时，上限随表单里的时长和间隔实时更新。
        val minutesText = values["minutes"]; val intervalText = values["interval"]
        LaunchedEffect(quotaAuto, minutesText, intervalText) {
            if (quotaAuto) { val m = minutesText?.toIntOrNull(); val i = intervalText?.toLongOrNull()
                if (m != null && i != null) values["quota"] = RequestQuota.forDuration(m, i).toString() }
        }
        val formConfig = runCatching { fromForm(saved, values).copy(perceptionMode = perception) }.getOrNull()
        val profile = formConfig?.let { ParameterProfile.detect(it) }
        fun applyProfile(p: ParameterProfile) {
            val c = p.apply(formConfig ?: saved)
            allNums.forEach { values[it.key] = it.get(c).toString() }; formDirty = true
            if (p == ParameterProfile.SAVER) toast("省额度：降低调用频率和图片尺寸")
        }
        Column(Modifier.padding(pad).fillMaxSize().imePadding()) {
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("感知方式", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(start = 4.dp))
                Group {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            perceptionNames.forEach { (m, name) ->
                                FilterChip(selected = perception == m, label = { Text(name) }, onClick = { perception = m; formDirty = true },
                                    enabled = Build.VERSION.SDK_INT >= 34 || m == PerceptionMode.AUTO || m == PerceptionMode.TEXT_ONLY)
                            }
                        }
                        Text(perceptionHelp[perception].orEmpty(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                Text("参数档位", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(start = 4.dp, top = 4.dp))
                Group {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            ParameterProfile.values().forEach { p -> FilterChip(selected = p == profile, label = { Text(p.title) }, onClick = { applyProfile(p) }) }
                        }
                        Text(profile?.help ?: "自定义参数", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        formConfig?.let { c ->
                            val n = ParameterProfile.estimatedRequests(c.durationMinutes, c.aiMinIntervalMs, c.aiMaxRequests)
                            val runsOut = c.aiMaxRequests.toLong() * c.aiMinIntervalMs < c.durationMinutes * 60_000L
                            Text(if (n == 0) "模型请求额度为 0，Agent 和规则模式无法运行" else "单次任务最多约 $n 次模型请求" +
                                (if (runsOut) "，约 ${c.aiMaxRequests * c.aiMinIntervalMs / 60_000} 分钟后额度用完" else "，按最短间隔足够覆盖全程") +
                                "。画面变化后会提前调用（约 3 秒），任务很活跃时可能提前用完。",
                                style = MaterialTheme.typography.bodySmall,
                                color = if (n == 0 || runsOut) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
                Group { Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    basicNums.forEach { n ->
                        if (n.key == "quota") {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text("请求上限随时长自动计算", style = MaterialTheme.typography.bodyLarge)
                                    Text("上限 = 时长 ÷ 最短间隔 + 1，时长改了自动跟着变；关闭后可以自己填一个更低的上限来控制费用。",
                                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                Switch(checked = quotaAuto, onCheckedChange = { quotaAuto = it; formDirty = true })
                            }
                            NumField(n, values, enabled = !quotaAuto)
                        } else NumField(n, values)
                    }
                } }
                TextButton(onClick = { showAdvanced = !showAdvanced }) { Text(if (showAdvanced) "收起高级参数" else "展开高级参数（一般无需修改）") }
                if (showAdvanced) advancedNums.forEach { (section, nums) ->
                    Text(section, style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(start = 4.dp))
                    Group { Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) { nums.forEach { NumField(it, values) } } }
                }
                Note("截图只在内存中用于本次判断，不保存到磁盘，也不导出。")
                Spacer(Modifier.height(8.dp))
            }
            Surface(tonalElevation = 3.dp) {
                Row(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 16.dp, vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { applyProfile(ParameterProfile.STANDARD) }, modifier = Modifier.weight(1f)) { Text("恢复标准") }
                    Button(onClick = {
                        runCatching {
                            check(!RunService.active) { "有任务在运行，请先停止再修改设置" }
                            val next = fromForm(config(), values).copy(perceptionMode = perception).let { if (quotaAuto) RequestQuota.of(it) else it }
                            check(next.rulesText.isBlank() || next.aiMaxRequests > 0) { "规则模式的模型请求数必须大于 0" }
                            AppConfig.setQuotaAuto(this@SettingsActivity, quotaAuto)
                            AppConfig.save(this@SettingsActivity, next)
                        }.onSuccess { formDirty = false; toast("已保存") }.onFailure { toast(it.message ?: "无法保存") }
                    }, modifier = Modifier.weight(1f)) { Text("保存") }
                }
            }
        }
    }

    @Composable
    private fun NumField(n: Num, values: MutableMap<String, String>, enabled: Boolean = true) {
        val text = values[n.key].orEmpty()
        OutlinedTextField(text, { values[n.key] = it.filter { ch -> ch.isDigit() }.take(9); formDirty = true }, Modifier.fillMaxWidth(), enabled = enabled,
            label = { Text(n.title) }, singleLine = true, isError = text.toLongOrNull() == null,
            suffix = if (n.unit.isNotEmpty()) ({ Text(n.unit) }) else null,
            supportingText = { Text(n.hint) }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
    }

    // ───────── 模型 ─────────
    private val perceptionNames = listOf(PerceptionMode.AUTO to "自动", PerceptionMode.TEXT_ONLY to "仅文本",
        PerceptionMode.WINDOW_ONLY to "窗口图像", PerceptionMode.HYBRID to "混合")
    private val perceptionHelp = mapOf(
        PerceptionMode.AUTO to "有可操作控件时只发文字；没有可操作控件，或有无文字的图标、游戏画布、上一步卡住没有进展时附带完整屏幕图像。适合大多数页面。",
        PerceptionMode.TEXT_ONLY to "从不截图，只发送控件文字。控件树不可读时会阻塞。",
        PerceptionMode.WINDOW_ONLY to "只发送完整屏幕图像，不附带控件文字；Agent 对话会自动改用混合。需 Android 14+。",
        PerceptionMode.HYBRID to "控件文字 + 完整屏幕图像，适合部分内容是绘制出来的页面。需 Android 14+。")

    @OptIn(ExperimentalLayoutApi::class)
    @Composable
    private fun ModelPage(pad: PaddingValues) {
        val saved = remember { config() }
        var enabled by remember { mutableStateOf(saved.aiEnabled) }
        var endpoint by remember { mutableStateOf(saved.aiEndpoint) }
        var model by remember { mutableStateOf(saved.aiModel) }
        var thinking by remember { mutableStateOf(saved.aiThinking) }
        var providerId by remember { mutableStateOf(ModelPresets.match(saved.aiEndpoint)?.id ?: "custom") }
        var perception by remember { mutableStateOf(saved.perceptionMode) }
        // Key 只在内存里：不用 rememberSaveable，避免进入保存的实例状态。
        var key by remember { mutableStateOf("") }
        var probe by remember { mutableStateOf<Pair<Boolean, String>?>(null) }
        var probing by remember { mutableStateOf(false) }
        var probeProgress by remember { mutableStateOf("正在测试…") }
        val probeAllowed = remember { java.util.concurrent.atomic.AtomicBoolean(true) }
        DisposableEffect(Unit) { onDispose { probeAllowed.set(false) } }
        var askEnable by remember { mutableStateOf(false) }
        var askProbe by remember { mutableStateOf(false) }
        var keyTick by remember { mutableIntStateOf(0) }
        var refreshTick by remember { mutableIntStateOf(0) }
        fun dirty() { formDirty = true }
        val normalized = runCatching { ModelEndpointInput.normalize(endpoint) }.getOrNull()
        val preset = ModelPresets.all.firstOrNull { it.id == providerId }
        val hasKey = remember(normalized, keyTick) { normalized != null && runCatching { SecretStore.hasKey(this, normalized) }.getOrDefault(false) }
        fun beginProbe(withImage: Boolean) {
            val url = normalized ?: return
            val selected = model
            val selectedThinking = thinking
            val typedKey = key
            probeProgress = "正在测试…"
            runProbe(url, selected, typedKey, withImage, selectedThinking, { probing = it }, { probeProgress = it }, {
                probeAllowed.get() && !isFinishing && !isDestroyed && !RunService.active && model == selected && key == typedKey &&
                    thinking == selectedThinking &&
                    runCatching { ModelEndpointInput.normalize(endpoint) }.getOrNull() == url
            }) { ok, text -> probe = ok to text }
        }
        var models by remember(normalized) { mutableStateOf(ModelCatalog.fallback(normalized.orEmpty(),
            if (normalized == saved.aiEndpoint) saved.aiModel else "")) }
        var loadingModels by remember { mutableStateOf(false) }
        var catalogNote by remember(normalized) { mutableStateOf("常用模型；填写 Key 后自动更新服务商列表") }
        val thinkingSupported = ThinkingLevel.supported(normalized.orEmpty(), model)
        LaunchedEffect(normalized, model) {
            if (!thinkingSupported && thinking != ThinkingLevel.OFF) { thinking = ThinkingLevel.OFF; probe = null; dirty() }
        }
        fun chooseModel(id: String) {
            model = id; probe = null; dirty()
            if (models.firstOrNull { it.id == id }?.images == false && perception != PerceptionMode.TEXT_ONLY) {
                perception = PerceptionMode.TEXT_ONLY; toast("该模型仅支持文本，已切换为「仅文本」")
            }
        }
        // Key 不进入保存状态或缓存。切换地址/Key 时取消旧请求的 UI 回调，旧供应商的结果不能覆盖当前列表。
        LaunchedEffect(normalized, key, keyTick, refreshTick) {
            loadingModels = false
            if (normalized == null || RunService.active) return@LaunchedEffect
            if (key.isBlank() && !hasKey) {
                catalogNote = if (models.isEmpty()) "填写 API Key 后自动获取模型列表" else "常用模型，可先选择；填写 Key 后自动更新列表"
                return@LaunchedEffect
            }
            delay(700)
            loadingModels = true
            catalogNote = "正在获取模型列表…"
            val typedKey = key
            val result = withContext(Dispatchers.IO) {
                val credential = typedKey.takeIf { it.isNotBlank() }
                    ?: runCatching { SecretStore.getKey(this@SettingsActivity, normalized) }.getOrNull().orEmpty()
                ModelCatalogClient().load(normalized, credential)
            }
            loadingModels = false
            if (result.ok) {
                models = result.models
                if (models.none { it.id == model }) {
                    model = ""; dirty()
                    catalogNote = "已获取 ${models.size} 个模型；原选项不在列表中，请重新选择"
                } else {
                    catalogNote = "已更新 ${models.size} 个模型；能否调用以连接测试为准"
                    if (models.firstOrNull { it.id == model }?.images == false && perception != PerceptionMode.TEXT_ONLY) {
                        perception = PerceptionMode.TEXT_ONLY; dirty()
                    }
                }
            } else catalogNote = ModelCatalogClient.message(result.code)
        }

        Column(Modifier.padding(pad).fillMaxSize().imePadding()) {
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Group {
            SwitchEntry("启用模型", "Agent 对话和规则模式都需要；会产生调用费用。", enabled) { on ->
                if (on) askEnable = true else { enabled = false; dirty() }
            }
        }
        Text("供应商与模型", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(start = 4.dp, top = 4.dp))
        Group {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                ModelDropdown("供应商", providerId, ModelPresets.all.map { it.id to it.name } + ("custom" to "自定义兼容服务")) { id ->
                    if (id != providerId) {
                        key = ""; probe = null; providerId = id; dirty()
                        ModelPresets.all.firstOrNull { it.id == id }?.let { p ->
                            endpoint = p.endpoint
                            model = if (p.endpoint == saved.aiEndpoint) saved.aiModel else p.model
                            if (ModelCatalog.fallback(p.endpoint).firstOrNull { it.id == model }?.images == false && perception != PerceptionMode.TEXT_ONLY) {
                                perception = PerceptionMode.TEXT_ONLY; toast("该模型仅支持文本，已切换为「仅文本」")
                            }
                        }
                    }
                }
                Text(preset?.let { "${it.note} · ${java.net.URI(it.endpoint).host}" } ?: "填写兼容服务地址，再通过模型列表选择。",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (providerId == "custom") OutlinedTextField(endpoint, {
                    endpoint = it.trim(); key = ""; model = ""; probe = null; dirty()
                }, Modifier.fillMaxWidth(), label = { Text("服务地址（HTTPS）") }, singleLine = true,
                    isError = normalized == null, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    supportingText = { Text(if (normalized == null) "须为 HTTPS 地址，不能含用户名、密码或查询参数" else "基础地址会自动补全；模型从该服务的列表选择") })
                ModelDropdown("模型", model, models.map { option -> option.id to (option.title + when (option.images) {
                    true -> " · 支持图像"; false -> " · 仅文本"; null -> ""
                }) }, searchable = true, enabled = !loadingModels && models.isNotEmpty()) { chooseModel(it) }
                ModelDropdown("思考强度", if (thinkingSupported) thinking.name else "unsupported",
                    if (thinkingSupported) ThinkingLevel.entries.map { it.name to it.label } else listOf("unsupported" to "不支持调节"),
                    enabled = thinkingSupported && !probing && !RunService.active) {
                    thinking = ThinkingLevel.valueOf(it); probe = null; dirty()
                }
                Text(if (thinkingSupported) "关闭响应更快；低、中、高逐步增加思考投入，可能增加耗时和费用。连接测试也会使用此选项。"
                    else "当前仅支持 DeepSeek 新模型的思考强度调节；此模型暂不支持。",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(catalogNote, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f))
                    TextButton(onClick = { refreshTick++ }, enabled = !loadingModels && !RunService.active && normalized != null && (hasKey || key.isNotBlank())) {
                        Text(if (loadingModels) "获取中…" else "刷新列表")
                    }
                }
            }
        }
        Text("API Key", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(start = 4.dp, top = 4.dp))
        Group {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    AssistChip(onClick = {}, label = { Text(if (hasKey) "已加密保存" else "未保存") },
                        leadingIcon = { Icon(if (hasKey) Icons.Filled.CheckCircle else Icons.Filled.Warning, null, Modifier.size(16.dp)) })
                    Spacer(Modifier.weight(1f))
                    if (hasKey) TextButton(onClick = {
                        if (RunService.active) toast("请先停止当前任务") else { SecretStore.clearKey(this@SettingsActivity); keyTick++; toast("已清空本地保存的 API Key") }
                    }) { Text("删除", color = MaterialTheme.colorScheme.error) }
                }
                OutlinedTextField(key, { key = it.trim(); probe = null; dirty() }, Modifier.fillMaxWidth(), singleLine = true,
                    label = { Text(if (hasKey) "输入新的 Key（留空不更改）" else "输入 API Key") },
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrect = false))
                Text("密钥只用 Android Keystore 加密保存在本机，不回显、不导出。", style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        // 仅文本模型只会收紧感知；选择视觉模型不自动开启截图发送。
        Text("感知方式：${perceptionNames.toMap()[perception]}。选择仅文本模型时会自动改为「仅文本」；要修改请到「设置 → 高级 → 感知与速度」。",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 4.dp))
        probe?.let { (ok, text) ->
            Text(text, color = if (ok) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(horizontal = 4.dp))
        }
        Spacer(Modifier.height(8.dp))
        }
        Surface(tonalElevation = 3.dp) {
        Row(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 16.dp, vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { askProbe = true }, enabled = !probing && !loadingModels && normalized != null && model.isNotBlank() && (hasKey || key.isNotBlank()),
                modifier = Modifier.weight(1f)) { Text(if (probing) probeProgress else "测试连接") }
            Button(onClick = {
                val result = runCatching { ModelSettings.save(this@SettingsActivity, enabled, endpoint, model, perception, key, thinking) }
                result.onSuccess { url -> endpoint = url; key = ""; formDirty = false; keyTick++; toast("已保存") }
                    .onFailure { toast(it.message ?: "无法保存") }
            }, enabled = !probing && !loadingModels && models.any { it.id == model }, modifier = Modifier.weight(1f)) { Text("保存") }
        }
        }
        }
        if (askEnable) AlertDialog(onDismissRequest = { askEnable = false }, title = { Text("启用模型？") },
            text = { Text("启用后，每次开始任务前都会再请你确认；确认后会把目标、目标应用的界面文字以及需要时的完整屏幕截图（含键盘；未授权应用区域遮蔽）发送到上面的服务地址，可能产生费用。") },
            confirmButton = { Button(onClick = { askEnable = false; enabled = true; dirty() }) { Text("启用") } },
            dismissButton = { TextButton(onClick = { askEnable = false }) { Text("取消") } })
        if (askProbe) AlertDialog(onDismissRequest = { askProbe = false }, title = { Text("测试模型连接") },
            text = { Text("将向 ${normalized.orEmpty()} 发送固定测试消息，必要时自动重试，可能产生少量费用。不含目标、界面内容或真实截图。\n\n「测试图像」会附带一张程序生成的测试图（一红一蓝两个方块），验证模型能否识别。") },
            confirmButton = {
                Row {
                    TextButton(onClick = { askProbe = false; beginProbe(true) }) { Text("测试图像") }
                    Button(onClick = { askProbe = false; beginProbe(false) }) { Text("测试文字") }
                }
            },
            dismissButton = { TextButton(onClick = { askProbe = false }) { Text("取消") } })
    }

    /** 连接测试在后台线程执行；只记录“地址+模型测试通过”，不记录 Key 或回复内容。 */
    private fun runProbe(url: String, model: String, typedKey: String, withImage: Boolean, thinking: ThinkingLevel, busy: (Boolean) -> Unit,
        progress: (String) -> Unit, mayContinue: () -> Boolean, done: (Boolean, String) -> Unit) {
        if (RunService.active) { toast("运行中不能测试连接"); return }
        val key = typedKey.takeIf { it.isNotBlank() } ?: SecretStore.getKey(this, url) ?: run { toast("请先为该服务填写 API Key"); return }
        busy(true)
        Thread {
            val r = runCatching { ModelProbe.run(url, model, key, withImage, thinking = thinking, mayContinue = mayContinue,
                onRetry = { attempt -> runOnUiThread { if (mayContinue()) progress("正在自动重试（$attempt/3）") } }) }
                .getOrElse { ModelProbe.Result(false, "AI_REQUEST_FAILED", 0) }
            runOnUiThread {
                busy(false)
                if (!mayContinue()) return@runOnUiThread
                if (r.ok) Readiness.recordProbe(this, url, model)
                val secs = "%.1f 秒".format(r.latencyMs / 1000.0)
                done(r.ok, if (r.ok) "✓ 连接成功 · $secs" + (if (withImage) " · 能看懂图片" else "") + (if (typedKey.isNotBlank()) "。记得点「保存」保存 Key" else "")
                    else "✗ ${StatusLabels.reason(r.code)}" + (if (withImage && r.code == "AI_HTTP_REQUEST_REJECTED") "。服务拒绝了图像请求，请检查所选模型和接口是否支持图像" else ""))
            }
        }.start()
    }

    // ───────── 首页 ─────────
    @Composable
    private fun Home() {
        val c = config()
        val missing = Readiness.missing(this)
        val ready = missing.none { it.required }
        Card(colors = CardDefaults.cardColors(containerColor = if (ready) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.errorContainer)) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(if (ready) Icons.Filled.CheckCircle else Icons.Filled.Warning, null)
                    Spacer(Modifier.width(8.dp))
                    Text(if (ready) "已就绪，可以开始对话" else "还差几步才能开始", fontWeight = FontWeight.SemiBold)
                }
                missing.forEach { step ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(step.title, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                        TextButton(onClick = { stepAction(step) }) { Text(step.action) }
                    }
                }
                val screenOn = AppConfig.keepScreenOnRun(this@SettingsActivity)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f).padding(end = 8.dp)) {
                        Text("执行中保持屏幕常亮", style = MaterialTheme.typography.bodyMedium)
                        Text("只在任务执行期间不让屏幕自动熄灭，结束或关掉后按系统原来的锁屏时间。不改系统设置，也不解锁。",
                            style = MaterialTheme.typography.bodySmall)
                    }
                    Switch(checked = screenOn, onCheckedChange = { AppConfig.setKeepScreenOnRun(this@SettingsActivity, it); tick++ })
                }
            }
        }
        val keyOk = runCatching { SecretStore.hasKey(this, c.aiEndpoint) }.getOrDefault(false)
        val perception = mapOf(PerceptionMode.AUTO to "自动", PerceptionMode.TEXT_ONLY to "仅文本",
            PerceptionMode.WINDOW_ONLY to "窗口图像", PerceptionMode.HYBRID to "混合")[c.perceptionMode]
        SectionTitle("基础")
        Group {
            Entry(Icons.Filled.Star, "模型", if (c.aiEnabled) "${c.aiModel} · ${if (keyOk) "Key 已保存" else "未保存 Key"}" else "未启用") { page = "model" }
            Entry(Icons.Filled.Lock, "权限与安全", (if (AppConfig.fullAccess(this@SettingsActivity)) "完全放开已开启" else
                "完全放开未开启 · 宽松模式${if (c.relaxedMode) "开" else "关"} · 文字输入：${c.typingPermission.title}") +
                (if (c.visionGesturesEnabled) " · 坐标点击开" else "") + (if (c.agentTrace) " · 排查记录开" else "")) { page = "perm" }
            Entry(Icons.Filled.DateRange, "定时任务", ScheduleStore.list(this@SettingsActivity).let { l ->
                if (l.isEmpty()) "按周期、间隔或到点自动跑一个目标" else "${l.count { it.enabled }} 个已开启 · 共 ${l.size} 个" }) { page = "schedule" }
        }
        SectionTitle("助手")
        Group {
            Entry(Icons.Filled.Face, "助手与能力", (if (AssistantPrefs.enabled(this@SettingsActivity, c.aiEndpoint)) "助手已开启" else "助手未开启") +
                " · ${Capabilities.enabled(AssistantPrefs.disabled(this@SettingsActivity)).size} 项能力") { page = "caps" }
            Entry(Icons.Filled.Share, "MCP 服务器", McpStore.list(this@SettingsActivity).let { l ->
                if (l.isEmpty()) "连接外部工具（远程 MCP）" else "${l.count { it.enabled }} 个已启用 · ${l.sumOf { it.tools.size }} 个工具" }) { page = "mcp" }
            Entry(Icons.Filled.Build, "技能", SkillStore.list(this@SettingsActivity).let { l -> "${l.count { it.enabled }} 个已启用 · 共 ${l.size} 个" }) { page = "skills" }
            Entry(Icons.Filled.Info, "知识库", KnowledgeStore.base(this@SettingsActivity).all.let { d ->
                if (d.isEmpty()) "导入文件或写笔记，助手需要时会查" else "${d.size} 篇，只在本机" }) { page = "knowledge" }
        }
        SectionTitle("数据")
        Group {
            Entry(Icons.Filled.Favorite, "经验记忆", if (MemoryStore.enabled(this@SettingsActivity))
                "已开启 · ${runCatching { MemoryStore.load(this@SettingsActivity).all.size }.getOrDefault(0)} 条经验，只在本机" else "已关闭") { page = "memory" }
            Entry(Icons.Filled.Delete, "数据与隐私", "会话 ${ChatStore.list(this@SettingsActivity).size} 个，只在本机") { page = "data" }
        }
        SectionTitle("高级", "一般不需要修改")
        Group {
            Entry(Icons.Filled.Refresh, "感知与速度", "感知方式：$perception · 请求间隔 ${c.aiMinIntervalMs / 1000} 秒 · 参数档位") { page = "speed" }
            Entry(Icons.Filled.Build, "测试工具", "规则模式、自动探索、历史报告") { startActivity(Intent(this@SettingsActivity, TestToolsActivity::class.java)) }
        }
        Group {
            Entry(Icons.Filled.Info, "关于灵手AI", "版本 ${runCatching { packageManager.getPackageInfo(packageName, 0).versionName }.getOrNull() ?: ""} · 配置与会话只保存在本机") {}
        }
    }

    /** 分组标题；[hint] 是标题旁的一句说明。 */
    @Composable
    private fun SectionTitle(title: String, hint: String? = null) {
        Row(Modifier.padding(start = 4.dp, top = 6.dp), verticalAlignment = Alignment.Bottom) {
            Text(title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
            hint?.let { Text("  $it", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
    }

    @Composable
    private fun Group(content: @Composable ColumnScope.() -> Unit) {
        Card(shape = RoundedCornerShape(16.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
            Column(content = content)
        }
    }

    @Composable
    private fun Entry(icon: ImageVector, title: String, summary: String, onClick: () -> Unit) {
        ListItem(headlineContent = { Text(title) }, supportingContent = { Text(summary, maxLines = 2) },
            leadingContent = { Icon(icon, null, tint = MaterialTheme.colorScheme.primary) },
            trailingContent = { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null) },
            colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
            modifier = Modifier.fillMaxWidth().clickable(onClick = onClick))
    }

    // ───────── 权限与安全 ─────────
    private data class Confirm(val title: String, val text: String, val onYes: () -> Unit)

    @Composable
    private fun PermPage() {
        val c = config()
        var confirm by remember { mutableStateOf<Confirm?>(null) }
        Note("放开前都会请你确认；安全底线在任何设置下都不变。")
        // 完全放开是唯一的权限开关，放在最上面；下面的分项只在它关闭时起作用。
        Group {
            ListItem(headlineContent = { Text("完全放开") }, colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                supportingContent = { Text((if (AppConfig.fullAccess(this@SettingsActivity)) "已开启。" else "未开启。") +
                    "唯一的权限开关，在会话输入栏开启或关闭。开启后任务、助手和定时任务都不再逐项确认；只有让钱转出去的按钮会先问你，密码、验证码、卡号、证件号永不输入，不点激励广告。") })
        }
        SectionTitle("未开启完全放开时")
        if (AppConfig.fullAccess(this@SettingsActivity))
            Note("完全放开已开启：会话里的任务不受下面两项限制，按完全放开执行；测试工具里的规则模式仍按这里的设置。")
        Group {
            SwitchEntry("宽松模式（个人 App）", "规则/Agent 模式不因页面文字或输入框整页阻塞，模型可点击白名单外的按钮；付款、转账、红包、发送、删除、登录、授权、安装类按钮仍不点击。", c.relaxedMode) { on ->
                if (!on) update { it.copy(relaxedMode = false) }
                else confirm = Confirm("开启宽松模式？", "开启后，规则模式不再按页面关键词、输入框和白名单阻塞，模型可以点击页面上大多数按钮。\n\n" +
                    "· 模型判断可能出错，可能打开不想打开的页面或会话\n· 目标、界面文字以及需要时的截图会发送到你配置的模型服务\n" +
                    "· 仍不会点击付款、转账、红包、发送、删除、登录、授权、安装类按钮\n\n请只在你愿意承担上述风险的设备和账号上使用。") { update { it.copy(relaxedMode = true) } }
            }
        }
        Text("文字输入权限", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(start = 4.dp, top = 4.dp))
        Group {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    TypingPermission.values().forEach { p ->
                        FilterChip(selected = c.typingPermission == p, label = { Text(p.title) }, onClick = {
                            when (p) {
                                TypingPermission.OFF, TypingPermission.SEARCH_ONLY -> update { it.copy(typingPermission = p) }
                                TypingPermission.ASK_EACH -> confirm = Confirm("放开文字输入为「${p.title}」？", "模型可以往普通输入框里输入它拟的文字，每次输入前会在悬浮条上请你允许，30 秒不处理视为拒绝。") { update { it.copy(typingPermission = p) } }
                                TypingPermission.ALLOW -> confirm = Confirm("放开文字输入为「${p.title}」？", "模型将可以往普通输入框里直接输入它自己拟的文字，不再逐次询问。\n\n输入内容是模型生成的，可能不准确；请只在你愿意承担风险的 App 和账号上使用。") { update { it.copy(typingPermission = p) } }
                            }
                        })
                    }
                }
                Text(mapOf(TypingPermission.OFF to "不输入任何文字。", TypingPermission.SEARCH_ONLY to "只往搜索框里输入目标里写过的词，可按搜索键。",
                    TypingPermission.ASK_EACH to "每次输入前在悬浮条上请你允许。", TypingPermission.ALLOW to "直接输入，不再逐次询问。")[c.typingPermission].orEmpty() +
                    " 任何权限下都不输入密码、验证码、支付、卡号、证件号；需开启宽松模式。",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        SectionTitle("高级")
        Group {
            SwitchEntry("允许视觉坐标点击", if (c.aiEnabled) "默认关闭；仍受白名单和风险检测约束。" else "需要先在「模型」里启用模型。", c.visionGesturesEnabled, enabled = c.aiEnabled) { on ->
                update { it.copy(visionGesturesEnabled = on) }
            }
            SwitchEntry("排查记录（仅本机）", "把每步的模型思考、动作和控件文字记到手机本地文件，便于定位问题；不导出、不上传。", c.agentTrace) { on ->
                if (!on) update { it.copy(agentTrace = false) }
                else confirm = Confirm("开启排查记录？", "开启后，每一步的模型思考、动作以及当前界面的控件文字会保存在本机这次会话的文件夹里。\n\n不会随报告导出，也不会上传。界面文字可能包含个人信息，请只在不含私人信息的 App 上开启。") { update { it.copy(agentTrace = true) } }
            }
        }
        Group {
            val vs = remember(tick) { VirtualScreen.status(this@SettingsActivity) }
            val on = remember(tick) { AppConfig.virtualScreen(this@SettingsActivity) }
            SwitchEntry("后台虚拟屏（需要 Shizuku）",
                "目标应用在一块看不见的虚拟屏上运行，手机屏幕留给你，会话里看实时画面。状态：${vs.title}" +
                    (if (vs == VirtualScreen.Status.NO_PERMISSION) "，打开开关时请在 Shizuku 弹窗里允许" else "") +
                    "。不可用时自动改为前台运行；任务结束会关闭虚拟屏上的应用。", on) { want ->
                if (RunService.active) { toast("有任务在运行，请先停止再修改设置"); return@SwitchEntry }
                if (!want) { AppConfig.setVirtualScreen(this@SettingsActivity, false); tick++; return@SwitchEntry }
                when (vs) {
                    VirtualScreen.Status.READY -> confirm = Confirm("开启后台虚拟屏？", "开启后，任务会在 Shizuku 创建的虚拟显示器上打开目标应用，你可以继续用手机，并在会话里看到实时画面。\n\n" +
                        "· Shizuku 以 shell 身份运行，本应用只用它创建/关闭虚拟屏、在上面打开允许的应用和按返回键\n· 所有安全底线不变；安装器、权限控制、系统设置不会在虚拟屏上打开\n" +
                        "· 部分应用（如银行、支付类）在虚拟屏上可能黑屏或拒绝运行，此时请关闭本开关\n· 任务结束时虚拟屏关闭，上面的应用页面也会关闭") {
                        AppConfig.setVirtualScreen(this@SettingsActivity, true); tick++ }
                    VirtualScreen.Status.NO_PERMISSION -> VirtualScreen.requestPermission { ok -> runOnUiThread { toast(if (ok) "已授权，请再点一次开关开启" else "没有授权 Shizuku"); tick++ } }
                    VirtualScreen.Status.NOT_INSTALLED -> toast("请先安装 Shizuku，并按它的说明用无线调试启动")
                    VirtualScreen.Status.NOT_RUNNING -> toast("Shizuku 未启动：请打开 Shizuku，按说明用无线调试启动后再试")
                    VirtualScreen.Status.UNSUPPORTED -> toast(vs.title)
                }
            }
        }
        confirm?.let { cf ->
            AlertDialog(onDismissRequest = { confirm = null }, title = { Text(cf.title) }, text = { Text(cf.text) },
                confirmButton = { Button(onClick = { confirm = null; cf.onYes() }) { Text("确认开启") } },
                dismissButton = { TextButton(onClick = { confirm = null }) { Text("取消") } })
        }
    }

    @Composable
    private fun SwitchEntry(title: String, summary: String, checked: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
        ListItem(headlineContent = { Text(title) }, supportingContent = { Text(summary) },
            trailingContent = { Switch(checked = checked, onCheckedChange = onChange, enabled = enabled) },
            colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
            modifier = Modifier.clickable(enabled = enabled) { onChange(!checked) })
    }

    @Composable
    private fun Note(text: String) = Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 4.dp))

    private fun deleteTraces() {
        if (RunService.active) { toast("有任务在运行，请先停止"); return }
        val n = java.io.File(filesDir, "runs").walkTopDown().filter { it.isFile && it.name == "agent-trace.jsonl" }.count { it.delete() }
        toast(if (n > 0) "已删除 $n 份排查记录" else "没有排查记录")
    }

    // ───────── MCP 服务器 ─────────
    @Composable
    private fun McpPage() {
        var servers by remember { mutableStateOf(McpStore.list(this@SettingsActivity)) }
        var adding by remember { mutableStateOf(false) }
        var busy by remember { mutableStateOf(false) }
        var open by remember { mutableStateOf<String?>(null) }
        fun reload() { servers = McpStore.list(this@SettingsActivity) }
        fun refresh(s: Mcp.Server) {
            busy = true
            Thread {
                val r = runCatching { McpStore.client(this@SettingsActivity, s).let { c -> c.connect(); c.tools() } }
                runOnUiThread {
                    busy = false
                    r.onSuccess { t -> runCatching { McpStore.put(this@SettingsActivity, s.copy(tools = t, policies = s.policies.filterKeys { k -> t.any { it.name == k } })) }
                        toast("已更新：${t.size} 个工具"); reload() }
                        .onFailure { toast("连接失败：${it.message}") }
                }
            }.start()
        }
        Note("MCP 服务器提供外部工具（比如查资料、管理日程）。只能连远程服务器（https）。工具默认每次调用都请你确认，确认卡片会显示要发出去的参数；" +
            "你可以把信任的工具设为“总是允许”，或关闭。助手不能自己添加服务器或改这些设置。服务器给的工具说明和结果都当作第三方资料。令牌加密保存在本机。")
        Group {
            if (servers.isEmpty()) ListItem(headlineContent = { Text("还没有服务器") }, colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow))
            servers.forEach { s ->
                ListItem(headlineContent = { Text(s.name) },
                    supportingContent = { Text("${s.host} · ${s.tools.size} 个工具 · 点开管理") },
                    trailingContent = { Switch(checked = s.enabled, onCheckedChange = { v -> runCatching { McpStore.put(this@SettingsActivity, s.copy(enabled = v)) }; reload() }) },
                    colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                    modifier = Modifier.clickable { open = if (open == s.id) null else s.id })
                if (open == s.id) {
                    s.tools.forEach { t ->
                        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)) {
                            Text(t.name, fontWeight = FontWeight.Medium)
                            if (t.description.isNotBlank()) Text(t.description.take(300), style = MaterialTheme.typography.bodySmall)
                            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Mcp.Policy.values().forEach { pol ->
                                    FilterChip(selected = s.policy(t.name) == pol, label = { Text(pol.title) }, onClick = {
                                        runCatching { McpStore.put(this@SettingsActivity, s.copy(policies = s.policies + (t.name to pol))) }; reload() })
                                }
                            }
                        }
                    }
                    Row(Modifier.padding(horizontal = 12.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(enabled = !busy, onClick = { refresh(s) }) { Text(if (busy) "连接中…" else "刷新工具") }
                        TextButton(onClick = { McpStore.delete(this@SettingsActivity, s.id); open = null; reload() },
                            colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)) { Text("删除服务器") }
                    }
                }
            }
        }
        Button(onClick = { adding = true }, enabled = !busy && servers.size < Mcp.MAX_SERVERS, modifier = Modifier.fillMaxWidth()) { Text("添加服务器") }
        if (adding) {
            var name by remember { mutableStateOf("") }
            var url by remember { mutableStateOf("https://") }
            var token by remember { mutableStateOf("") }
            var consent by remember { mutableStateOf(false) }
            var connecting by remember { mutableStateOf(false) }
            AlertDialog(onDismissRequest = { if (!connecting) adding = false }, title = { Text("添加 MCP 服务器") }, text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(name, { name = it.take(30) }, Modifier.fillMaxWidth(), label = { Text("名字") }, singleLine = true)
                    OutlinedTextField(url, { url = it.trim().take(500) }, Modifier.fillMaxWidth(), label = { Text("地址（https://…/mcp）") }, singleLine = true,
                        isError = url.length > 8 && !Mcp.validUrl(url))
                    OutlinedTextField(token, { token = it.trim().take(4096) }, Modifier.fillMaxWidth(), label = { Text("访问令牌（可选）") }, singleLine = true,
                        visualTransformation = PasswordVisualTransformation())
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = consent, onCheckedChange = { consent = it })
                        Text("同意助手在你确认后（或你设为总是允许的工具直接）把调用参数发送到这个服务器，并把它返回的内容交给模型。", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }, confirmButton = { Button(enabled = consent && name.isNotBlank() && Mcp.validUrl(url) && !connecting, onClick = {
                    connecting = true
                    Thread {
                        val r = runCatching {
                            val client = McpClient(url, token.ifBlank { null })
                            client.connect()
                            val tools = client.tools()
                            val id = java.util.UUID.randomUUID().toString().replace("-", "").take(8)
                            val s = Mcp.Server(id, name.trim(), url, true, tools, emptyMap(), System.currentTimeMillis())
                            if (token.isNotBlank()) SecretStore.setSecret(this@SettingsActivity, McpStore.slot(id), token, url)
                            McpStore.put(this@SettingsActivity, s); s
                        }
                        runOnUiThread {
                            connecting = false
                            r.onSuccess { toast("已添加：${it.tools.size} 个工具，默认每次调用都问你"); adding = false; reload() }
                                .onFailure { toast("连接失败：${it.message}") }
                        }
                    }.start()
                }) { Text(if (connecting) "连接中…" else "连接并添加") } },
                dismissButton = { TextButton(enabled = !connecting, onClick = { adding = false }) { Text("取消") } })
        }
    }

    // ───────── 技能 ─────────
    private data class SkillDraft(val name: String, val description: String, val body: String, val source: Skill.Source, val original: Skill? = null)
    @Composable
    private fun SkillPage() {
        var skills by remember { mutableStateOf(SkillStore.list(this@SettingsActivity)) }
        var draft by remember { mutableStateOf<SkillDraft?>(null) }
        var builtin by remember { mutableStateOf<Skill?>(null) }
        fun reload() { skills = SkillStore.list(this@SettingsActivity) }
        val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) runCatching {
                val (fname, text) = SkillStore.readFile(this@SettingsActivity, uri)
                val p = Skills.parse(text, fname).getOrThrow()
                draft = SkillDraft(p.name, p.description, p.body, Skill.Source.IMPORTED)
            }.onFailure { toast("导入失败：${it.message}") }
        }
        Note("技能是给助手的步骤说明：名字、什么时候用、怎么做。助手只看到已启用技能的名字和简介，需要时再读全文，用已有的能力一步步执行。" +
            "技能不能增加能力或权限。点开条目可查看和编辑，内置技能可复制后编辑。")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { picker.launch(arrayOf("text/markdown", "text/x-markdown", "text/plain", "text/*")) }, modifier = Modifier.weight(1f)) { Text("导入 .md") }
            OutlinedButton(onClick = { draft = SkillDraft("", "", "1. \n2. \n3. ", Skill.Source.USER) }, modifier = Modifier.weight(1f)) { Text("新建技能") }
        }
        Group {
            skills.forEach { sk ->
                ListItem(headlineContent = { Text(sk.name) },
                    supportingContent = { Text("${sk.source.title} · ${sk.description}", maxLines = 2, overflow = TextOverflow.Ellipsis) },
                    trailingContent = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Switch(checked = sk.enabled, onCheckedChange = { v -> runCatching { SkillStore.setEnabled(this@SettingsActivity, sk, v) }; reload() })
                            if (sk.source != Skill.Source.BUILTIN) IconButton(onClick = { SkillStore.delete(this@SettingsActivity, sk); reload() }) {
                                Icon(Icons.Filled.Delete, contentDescription = "删除技能") }
                        }
                    },
                    colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                    modifier = Modifier.clickable(onClickLabel = "打开技能") {
                        if (sk.source == Skill.Source.BUILTIN) builtin = sk
                        else draft = SkillDraft(sk.name, sk.description, sk.body, sk.source, sk)
                    })
            }
        }
        builtin?.let { sk ->
            AlertDialog(onDismissRequest = { builtin = null }, title = { Text(sk.name) }, text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(sk.description)
                    Text(sk.body)
                }
            }, confirmButton = { Button(onClick = {
                builtin = null
                val copyName = sk.name.take(Skills.MAX_NAME - 3) + " 副本"
                draft = SkillDraft(copyName.takeUnless { name -> skills.any { it.name == name } }.orEmpty(),
                    sk.description, sk.body, Skill.Source.USER)
            }) { Text("复制并编辑") } },
                dismissButton = { TextButton(onClick = { builtin = null }) { Text("关闭") } })
        }
        draft?.let { d ->
            var name by remember(d) { mutableStateOf(d.name) }
            var desc by remember(d) { mutableStateOf(d.description) }
            var body by remember(d) { mutableStateOf(d.body) }
            val warnings = Skills.warnings("$name\n$desc\n$body")
            val title = when {
                d.original != null -> "编辑技能"
                d.source == Skill.Source.IMPORTED -> "检查导入的技能"
                else -> "新建技能"
            }
            AlertDialog(onDismissRequest = { draft = null }, title = { Text(title) }, text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(name, { name = it.take(Skills.MAX_NAME) }, Modifier.fillMaxWidth(), label = { Text("名字") }, singleLine = true)
                    OutlinedTextField(desc, { desc = it.take(Skills.MAX_DESCRIPTION) }, Modifier.fillMaxWidth(), label = { Text("什么时候用") }, minLines = 2)
                    OutlinedTextField(body, { body = it.take(Skills.MAX_BODY) }, Modifier.fillMaxWidth(), label = { Text("步骤") }, minLines = 6, maxLines = 16)
                    warnings.forEach { Text("⚠ $it", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
                }
            }, confirmButton = { Button(enabled = name.isNotBlank() && desc.isNotBlank() && body.isNotBlank(), onClick = {
                    runCatching {
                        if (d.original == null) SkillStore.save(this@SettingsActivity, name, desc, body, d.source)
                        else SkillStore.edit(this@SettingsActivity, d.original, name, desc, body)
                    }
                        .onSuccess { toast("已保存：${it.name}"); draft = null; reload() }.onFailure { toast(it.message ?: "保存失败") }
                }) { Text(if (d.original == null) "保存并启用" else "保存") } },
                dismissButton = { TextButton(onClick = { draft = null }) { Text("取消") } })
        }
    }

    // ───────── 知识库 ─────────
    private data class KnowledgeDraft(val original: KnowledgeBase.Doc? = null)
    @Composable
    private fun KnowledgePage() {
        var docs by remember { mutableStateOf(KnowledgeStore.base(this@SettingsActivity).all) }
        var draft by remember { mutableStateOf<KnowledgeDraft?>(null) }
        var confirmClear by remember { mutableStateOf(false) }
        var query by remember { mutableStateOf("") }
        fun reload() { docs = KnowledgeStore.base(this@SettingsActivity).all }
        val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) Thread {
                val r = runCatching { KnowledgeStore.import(this@SettingsActivity, uri) }
                runOnUiThread { r.onSuccess { toast("已导入：${it.title}") }.onFailure { toast(it.message ?: "导入失败") }; reload() }
            }.start()
        }
        Note("导入文本或 Markdown 文件，或者直接写笔记。点开条目可查看全文并编辑。内容保存在本机，助手检索到的段落会随请求发给模型。不要放密码、验证码、卡号等。")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { picker.launch(arrayOf("text/plain", "text/markdown", "text/x-markdown", "text/*")) }, modifier = Modifier.weight(1f)) { Text("导入文件") }
            OutlinedButton(onClick = { draft = KnowledgeDraft() }, modifier = Modifier.weight(1f)) { Text("写笔记") }
        }
        val kb = KnowledgeStore.base(this@SettingsActivity)
        Text("共 ${docs.size} 篇 · ${kb.totalChars / 1000} 千字（上限 ${KnowledgeBase.MAX_TOTAL_CHARS / 10_000} 万字）",
            style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = 4.dp))
        if (docs.isNotEmpty()) {
            OutlinedTextField(query, { query = it.take(100) }, Modifier.fillMaxWidth(), label = { Text("试试检索") }, singleLine = true)
            if (query.isNotBlank()) Group {
                val hits = kb.search(query)
                if (hits.isEmpty()) ListItem(headlineContent = { Text("没有相关内容") }, colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow))
                hits.forEach { h -> ListItem(headlineContent = { Text("${h.chunk.title} · 第${h.chunk.index + 1}段") },
                    supportingContent = { Text(h.chunk.text.take(160), maxLines = 4) },
                    colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                    modifier = Modifier.clickable(onClickLabel = "打开文档") {
                        docs.firstOrNull { it.id == h.chunk.docId }?.let { draft = KnowledgeDraft(it) }
                    }) }
            }
            Group {
                docs.sortedByDescending { it.created }.forEach { d ->
                    ListItem(headlineContent = { Text(d.title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        supportingContent = { Text("${if (d.source.startsWith("file:")) "文件" else "笔记"} · ${d.text.length} 字 · ${kb.chunkCount(d.id)} 段") },
                        trailingContent = { IconButton(onClick = { KnowledgeStore.delete(this@SettingsActivity, d.id); reload() }) {
                            Icon(Icons.Filled.Delete, contentDescription = "删除这篇") } },
                        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                        modifier = Modifier.clickable(onClickLabel = "打开文档") { draft = KnowledgeDraft(d) })
                }
            }
            Group {
                ListItem(headlineContent = { Text("清空知识库", color = MaterialTheme.colorScheme.error) },
                    colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                    modifier = Modifier.clickable { confirmClear = true })
            }
        }
        draft?.let { d ->
            val original = d.original
            var title by remember(d) { mutableStateOf(original?.title.orEmpty()) }
            var text by remember(d) { mutableStateOf(original?.text.orEmpty()) }
            val limit = if (original == null) 20_000 else KnowledgeBase.MAX_DOC_CHARS
            AlertDialog(onDismissRequest = { draft = null }, title = { Text(if (original == null) "写笔记" else "编辑文档") }, text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(title, { title = it.take(KnowledgeBase.MAX_TITLE) }, Modifier.fillMaxWidth(), label = { Text("标题") }, singleLine = true)
                    OutlinedTextField(text, { text = it.take(limit) }, Modifier.fillMaxWidth(), label = { Text("内容") }, minLines = 5, maxLines = 12)
                }
            }, confirmButton = { Button(enabled = text.isNotBlank(), onClick = {
                    runCatching {
                        if (original == null) KnowledgeStore.add(this@SettingsActivity, title, text, "note")
                        else KnowledgeStore.edit(this@SettingsActivity, original, title, text)
                    }.onSuccess { draft = null; reload(); toast("已保存") }.onFailure { toast(it.message ?: "保存失败") }
                }) { Text("保存") } },
                dismissButton = { TextButton(onClick = { draft = null }) { Text("取消") } })
        }
        if (confirmClear) AlertDialog(onDismissRequest = { confirmClear = false }, title = { Text("清空知识库？") }, text = { Text("删除全部 ${docs.size} 篇，无法恢复。") },
            confirmButton = { Button(onClick = { confirmClear = false; KnowledgeStore.clear(this@SettingsActivity); reload(); toast("已清空") },
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)) { Text("清空") } },
            dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("取消") } })
    }

    // ───────── 助手与能力 ─────────
    @Composable
    private fun CapabilityPage() {
        var disabled by remember { mutableStateOf(AssistantPrefs.disabled(this@SettingsActivity)) }
        val c = AppConfig.load(this@SettingsActivity)
        var on by remember { mutableStateOf(AssistantPrefs.enabled(this@SettingsActivity, c.aiEndpoint)) }
        Group {
            SwitchEntry("助手", if (on) "已开启：会话里发的消息先由模型规划，再调用下面的能力。" else "在会话页输入栏点「助手」开启（会请你确认外发）。", on, enabled = on) { v ->
                if (!v) runCatching { AssistantPrefs.setEnabled(this@SettingsActivity, false, "") }.onSuccess { on = false }
            }
        }
        Note("助手每次都会拿到这份清单，知道自己能做什么。只读能力自动执行；会改变本机数据或操作屏幕的，执行前都会请你确认。关掉的能力助手看不到也用不了。")
        Capabilities.Risk.values().forEach { risk ->
            val list = Capabilities.builtins.filter { it.risk == risk }
            if (list.isEmpty()) return@forEach
            Text(risk.title + if (risk == Capabilities.Risk.READ) "（自动执行）" else "（需要你确认）",
                style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(horizontal = 4.dp))
            Group {
                list.forEach { cap ->
                    val always = cap.name == Capabilities.LIST
                    SwitchEntry(cap.title, cap.summary, always || cap.name !in disabled, enabled = !always) { v ->
                        runCatching { AssistantPrefs.setCapability(this@SettingsActivity, cap.name, v) }
                        disabled = AssistantPrefs.disabled(this@SettingsActivity)
                    }
                }
            }
        }
        Note("助手没有、也不能获得这些能力：修改权限、开启完全放开、添加允许的应用、添加外部服务、解锁手机、看广告领奖励。外部工具在「MCP 服务器」里管理，启用的工具也会出现在助手的清单里。")
    }

    // ───────── 定时任务 ─────────
    private data class ScheduleDraft(val original: Schedule? = null)
    @Composable
    private fun SchedulePage() {
        var list by remember { mutableStateOf(ScheduleStore.list(this@SettingsActivity)) }
        var selected by remember { mutableStateOf<String?>(null) }
        var draft by remember { mutableStateOf<ScheduleDraft?>(null) }
        fun reload() { list = ScheduleStore.list(this@SettingsActivity) }
        fun refreshAlarm() {
            runCatching { ScheduleRunner.reschedule(this@SettingsActivity) }.onFailure { toast("无法刷新系统闹钟") }
            reload()
        }
        val c = AppConfig.load(this@SettingsActivity)
        Note("可以按周期（每天或每周几天的固定时刻）、按间隔（每隔一段时间）或到点（某个时间只跑一次）。到了时间会自动打开会话页并按目标运行一次，和你手动开始完全一样：有可见的停止按钮，所有安全限制、付款确认都照常。" +
            "手机需要亮屏解锁；锁屏时会等你解锁再开始（最多等 2 小时，过了就跳过这一档，不补跑）。系统省电可能让开始时间推迟几分钟。" +
            "点开任务可以暂停、恢复或立即执行。")
        if (!c.aiEnabled) Note("需要先在「模型」里启用模型。")
        Group {
            if (list.isEmpty()) ListItem(headlineContent = { Text("还没有定时任务") },
                colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow))
            list.forEach { sch ->
                val app = AppPicker.label(this@SettingsActivity, sch.targetPackage)
                val stale = !sch.consentValid(c.aiEndpoint)
                ListItem(headlineContent = { Text(sch.goal, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                    supportingContent = { Text("${ScheduleTimes.describe(sch)} · $app · ${ScheduleRunner.nextText(sch)}" +
                        if (stale) "\n模型服务已变更，请编辑并重新确认" else "",
                        color = if (stale) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant) },
                    trailingContent = { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null) },
                    colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                    modifier = Modifier.clickable(onClickLabel = "打开定时任务") { reload(); selected = sch.id })
            }
        }
        Button(onClick = { draft = ScheduleDraft() }, enabled = c.aiEnabled && list.size < Schedule.MAX_SCHEDULES, modifier = Modifier.fillMaxWidth()) { Text("新建定时任务") }
        list.firstOrNull { it.id == selected }?.let { sch ->
            val stale = !sch.consentValid(c.aiEndpoint)
            val finished = sch.kind == Schedule.Kind.ONCE && sch.lastHandledAt != 0L
            var deleting by remember(sch.id) { mutableStateOf(false) }
            if (deleting) {
                AlertDialog(onDismissRequest = { deleting = false }, title = { Text("删除定时任务？") },
                    text = { Text(sch.goal) },
                    confirmButton = { Button(onClick = {
                        runCatching { ScheduleStore.delete(this@SettingsActivity, sch.id) }
                            .onSuccess { selected = null; refreshAlarm() }.onFailure { toast(it.message ?: "删除失败") }
                    }) { Text("删除") } },
                    dismissButton = { TextButton(onClick = { deleting = false }) { Text("取消") } })
            } else AlertDialog(onDismissRequest = { selected = null }, title = { Text("定时任务详情") }, text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(sch.goal)
                    Text((listOf(sch.targetPackage) + sch.extraPackages).joinToString("、") { AppPicker.label(this@SettingsActivity, it) })
                    Text("${ScheduleTimes.describe(sch)} · ${ScheduleRunner.nextText(sch)}")
                    Text(sch.execution.describe(c.durationMinutes))
                    Text(if (stale) "模型服务已变更，请编辑并重新确认。" else
                        "立即执行会按当前权限运行一次，并向 ${sch.consentEndpoint} 发送目标、界面文字、需要时的完整屏幕截图（含键盘；未授权应用区域遮蔽）和本机经验（可能产生费用）。自动计划保持原样。")
                    if (AppConfig.fullAccess(this@SettingsActivity)) Text("当前权限为完全放开。")
                    Row {
                        TextButton(enabled = !finished, onClick = {
                            runCatching { ScheduleRunner.setPaused(this@SettingsActivity, sch.id, sch.enabled) }
                                .onFailure { toast(it.message ?: "无法更新任务状态") }
                            reload()
                        }) { Text(if (sch.enabled) "暂停" else "恢复") }
                        TextButton(onClick = { selected = null; draft = ScheduleDraft(sch) }) { Text("编辑") }
                        TextButton(onClick = { deleting = true }) { Text("删除") }
                    }
                }
            }, confirmButton = {
                Button(enabled = c.aiEnabled && !stale, onClick = {
                    runCatching { ScheduleRunner.runNow(this@SettingsActivity, sch) }
                        .onSuccess { selected = null }
                        .onFailure { toast(it.message ?: "无法启动任务"); reload() }
                }) { Text("立即执行") }
            }, dismissButton = { TextButton(onClick = { selected = null }) { Text("关闭") } })
        }
        draft?.let {
            ScheduleEditor(c, it.original, onDismiss = { draft = null }, onSaved = { draft = null; refreshAlarm() })
        }
    }

    @Composable
    private fun ScheduleEditor(c: RunConfig, original: Schedule?, onDismiss: () -> Unit, onSaved: () -> Unit) {
        val once = original?.takeIf { it.kind == Schedule.Kind.ONCE }?.let { Instant.ofEpochMilli(it.onceAt).atZone(ZoneId.systemDefault()) }
        var goal by remember { mutableStateOf(original?.goal.orEmpty()) }
        var kind by remember { mutableStateOf(original?.kind ?: Schedule.Kind.PERIOD) }
        var time by remember { mutableStateOf(once?.format(DateTimeFormatter.ofPattern("HH:mm")) ?: original
            ?.takeIf { it.kind == Schedule.Kind.PERIOD }?.let { "%02d:%02d".format(java.util.Locale.ROOT, it.hour, it.minute) } ?: "08:00") }
        var date by remember { mutableStateOf(once?.toLocalDate()?.toString().orEmpty()) }
        var days by remember { mutableStateOf(original?.days.orEmpty()) }
        var every by remember { mutableStateOf(original?.takeIf { it.kind == Schedule.Kind.INTERVAL }?.let { (it.intervalMs / 60_000L).toString() } ?: "30") }
        var unit by remember { mutableStateOf("minute") }
        var executionMode by remember { mutableStateOf(original?.execution?.mode ?: com.lingshou.ai.core.TaskExecution.Mode.UNTIL_DONE) }
        var duration by remember { mutableStateOf(original?.execution?.durationMinutes?.toString().orEmpty()) }
        var stopCondition by remember { mutableStateOf(original?.execution?.stopCondition.orEmpty()) }
        val execution = com.lingshou.ai.core.TaskExecution.draft(
            if (executionMode == com.lingshou.ai.core.TaskExecution.Mode.CONTINUOUS) "continuous" else "until_done", duration, stopCondition)
        var consent by remember { mutableStateOf(false) }
        val apps = remember { runCatching { AppPicker.launchable(this@SettingsActivity) }.getOrDefault(emptyList()) }
        val found = if (original != null && goal.trim() == original.goal) listOf(original.targetPackage) + original.extraPackages
            else AppMatcher.inGoal(goal, apps).filter { it != packageName }
        val appNames = found.take(1 + RunConfig.MAX_EXTRA_APPS).map { p -> apps.firstOrNull { it.pkg == p }?.label ?: p }
        val hm = Regex("^(\\d{1,2})[:：](\\d{2})$").find(time.trim())?.let { it.groupValues[1].toInt() to it.groupValues[2].toInt() }
            ?.takeIf { it.first in 0..23 && it.second in 0..59 }
        val intervalMs = every.trim().toLongOrNull()?.let { n ->
            n * when (unit) { "hour" -> 3_600_000L; "day" -> 86_400_000L; else -> 60_000L }
        }?.takeIf { it in Schedule.MIN_INTERVAL_MS..Schedule.MAX_INTERVAL_MS }
        val onceAt = if (kind != Schedule.Kind.ONCE || hm == null) null else Regex("^(\\d{4})-(\\d{2})-(\\d{2})$").find(date.trim())?.let { m ->
            runCatching { java.time.LocalDate.of(m.groupValues[1].toInt(), m.groupValues[2].toInt(), m.groupValues[3].toInt())
                .atTime(hm.first, hm.second).atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
            }.getOrNull()?.takeIf { it > System.currentTimeMillis() || it == original?.onceAt }
        }
        val ready = execution.isSuccess && c.aiEnabled && consent && appNames.isNotEmpty() && goal.isNotBlank() && when (kind) {
            Schedule.Kind.PERIOD -> hm != null
            Schedule.Kind.INTERVAL -> intervalMs != null
            Schedule.Kind.ONCE -> onceAt != null
        }
        val names = listOf("一", "二", "三", "四", "五", "六", "日")
        AlertDialog(onDismissRequest = onDismiss, title = { Text(if (original == null) "新建定时任务" else "编辑定时任务") }, text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(goal, { goal = it.take(Schedule.MAX_GOAL) }, Modifier.fillMaxWidth(), label = { Text("目标（写上应用名）") },
                    placeholder = { Text("例如：打开地铁跑酷，领取今日礼品") }, minLines = 2)
                Text(if (appNames.isNotEmpty()) "应用：${appNames.joinToString("、")}" else "没认出应用：请在目标里写上应用名",
                    style = MaterialTheme.typography.bodySmall,
                    color = if (appNames.isNotEmpty()) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(Schedule.Kind.PERIOD to "周期", Schedule.Kind.INTERVAL to "间隔", Schedule.Kind.ONCE to "到点").forEach { (k, label) ->
                        FilterChip(selected = kind == k, onClick = { kind = k }, label = { Text(label) })
                    }
                }
                when (kind) {
                    Schedule.Kind.PERIOD -> {
                        OutlinedTextField(time, { time = it.take(5) }, Modifier.fillMaxWidth(), label = { Text("时间（24 小时制，如 08:00）") }, singleLine = true, isError = hm == null)
                        Text("重复：" + if (days.isEmpty()) "每天" else "每周选定的几天", style = MaterialTheme.typography.bodySmall)
                        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            names.forEachIndexed { i, n -> FilterChip(selected = (i + 1) in days, label = { Text(n) },
                                onClick = { days = if ((i + 1) in days) days - (i + 1) else days + (i + 1) }) }
                        }
                    }
                    Schedule.Kind.INTERVAL -> {
                        OutlinedTextField(every, { every = it.filter { ch -> ch.isDigit() }.take(5) }, Modifier.fillMaxWidth(),
                            label = { Text("每隔多久") }, singleLine = true, isError = intervalMs == null,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            listOf("minute" to "分钟", "hour" to "小时", "day" to "天").forEach { (u, label) ->
                                FilterChip(selected = unit == u, onClick = { unit = u }, label = { Text(label) })
                            }
                        }
                        Text(if (intervalMs != null) ScheduleTimes.intervalText(intervalMs) + "。从创建时起算，错过的档不补跑。" else "最短 15 分钟，最长 30 天。",
                            style = MaterialTheme.typography.bodySmall, color = if (intervalMs != null) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error)
                    }
                    Schedule.Kind.ONCE -> {
                        OutlinedTextField(date, { date = it.take(10) }, Modifier.fillMaxWidth(), label = { Text("日期（如 2026-11-06）") }, singleLine = true, isError = onceAt == null && date.isNotBlank())
                        OutlinedTextField(time, { time = it.take(5) }, Modifier.fillMaxWidth(), label = { Text("时间（24 小时制，如 09:30）") }, singleLine = true, isError = hm == null)
                        Text("只在这个时间跑一次，跑完就结束。", style = MaterialTheme.typography.bodySmall)
                    }
                }
                Text("每轮如何执行", fontWeight = FontWeight.Medium)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    com.lingshou.ai.core.TaskExecution.Mode.entries.forEach { mode ->
                        FilterChip(selected = executionMode == mode, onClick = { executionMode = mode }, label = { Text(mode.title) })
                    }
                }
                OutlinedTextField(duration, { duration = it.filter { ch -> ch.isDigit() }.take(4) }, Modifier.fillMaxWidth(),
                    label = { Text("每轮最多几分钟（留空用当前 ${c.durationMinutes} 分钟）") }, singleLine = true,
                    isError = execution.isFailure, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                OutlinedTextField(stopCondition, { stopCondition = it.replace('\n', ' ').take(200) }, Modifier.fillMaxWidth(),
                    label = { Text("提前停止条件（可选）") }, singleLine = true)
                Text("触发周期与每轮时长分开计算；两轮之间不盯屏。持续盯屏在空闲时等待再观察，仍受运行预算和安全策略限制。", style = MaterialTheme.typography.bodySmall)
                Text("开始时按当时的权限运行：在会话输入栏打开完全放开后，定时任务也按完全放开运行（可以发布、发送）。", style = MaterialTheme.typography.bodySmall)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = consent, onCheckedChange = { consent = it })
                    Text("同意到时间后自动运行，以及我点「立即执行」时运行一次，并把目标、相关应用的界面文字、需要时的完整屏幕截图（含键盘；未授权应用区域遮蔽）和本机经验发送到 ${c.aiEndpoint}（可能产生费用）。服务地址变更后需重新确认。",
                        style = MaterialTheme.typography.bodySmall)
                }
            }
        }, confirmButton = {
            Button(enabled = ready, onClick = {
                runCatching {
                    val now = System.currentTimeMillis()
                    val s = Schedule(
                        id = original?.id ?: java.util.UUID.randomUUID().toString().replace("-", "").take(20),
                        goal = goal.trim(), targetPackage = found.first(), extraPackages = found.drop(1).take(RunConfig.MAX_EXTRA_APPS),
                        hour = if (kind == Schedule.Kind.INTERVAL) 0 else hm!!.first,
                        minute = if (kind == Schedule.Kind.INTERVAL) 0 else hm!!.second,
                        days = if (kind == Schedule.Kind.PERIOD) days else emptySet(), enabled = original?.enabled ?: true,
                        consentEndpoint = c.aiEndpoint, consentAt = now, kind = kind,
                        intervalMs = if (kind == Schedule.Kind.INTERVAL) intervalMs!! else 0,
                        onceAt = if (kind == Schedule.Kind.ONCE) onceAt!! else 0, execution = execution.getOrThrow()
                    )
                    if (original == null) ScheduleStore.put(this@SettingsActivity, s)
                    else ScheduleStore.update(this@SettingsActivity, original.id) { current ->
                        check(current == original) { "定时任务已更新，请重新打开" }
                        val timingUnchanged = s.kind == current.kind && s.hour == current.hour && s.minute == current.minute &&
                            s.days == current.days && s.intervalMs == current.intervalMs && s.onceAt == current.onceAt
                        // 间隔任务用原来的创建时间起算，保持原有档位。
                        if (timingUnchanged) s.copy(consentAt = if (s.kind == Schedule.Kind.INTERVAL) current.consentAt else now,
                            lastHandledDay = current.lastHandledDay, lastHandledAt = current.lastHandledAt) else s
                    }
                    toast(if (original == null) "已创建" else "已保存")
                }.onSuccess { onSaved() }.onFailure { toast(it.message ?: "保存失败") }
            }) { Text(if (original == null) "创建" else "保存") }
        }, dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } })
    }

    // ───────── 经验记忆 ─────────
    @Composable
    private fun MemoryPage() {
        var on by remember { mutableStateOf(MemoryStore.enabled(this@SettingsActivity)) }
        var lessons by remember { mutableStateOf(runCatching { MemoryStore.load(this@SettingsActivity).all }.getOrDefault(emptyList())) }
        var entries by remember { mutableStateOf(runCatching { JournalStore.load(this@SettingsActivity).all }.getOrDefault(emptyList())) }
        var editing by remember { mutableStateOf<ExperienceMemory.Lesson?>(null) }
        var confirmClear by remember { mutableStateOf(false) }
        fun reload() { lessons = runCatching { MemoryStore.load(this@SettingsActivity).all }.getOrDefault(emptyList()) }
        fun reloadJournal() { entries = runCatching { JournalStore.load(this@SettingsActivity).all }.getOrDefault(emptyList()) }
        Group {
            SwitchEntry("经验记忆", "每次任务结束后，按结果记下这个应用里走通的路径、点了没反应的按钮和模型总结的经验，下次在同一应用里作为提示；" +
                "常导致失败的经验会自动淘汰。同一目标再次运行时还会带上任务日志（长期计划与之前每次做了什么）。只是提示，不放宽任何安全限制。", on) { v ->
                runCatching { MemoryStore.setEnabled(this@SettingsActivity, v) }.onSuccess { on = v }.onFailure { toast("保存失败") }
            }
        }
        Note("点开经验可查看和编辑。经验保存在本机，任务中会作为提示随目标一起发给你配置的模型服务。含密码、验证码、长数字、邮箱或像指令的文字不会被记下。")
        JournalSection(entries, ::reloadJournal)
        if (lessons.isEmpty()) Note("还没有经验。完成几次任务后会出现在这里。")
        val kinds = mapOf(ExperienceMemory.Kind.PATH to "路径", ExperienceMemory.Kind.AVOID to "避开", ExperienceMemory.Kind.TIP to "提示")
        lessons.groupBy { it.app }.forEach { (app, list) ->
            val name = runCatching { packageManager.getApplicationLabel(packageManager.getApplicationInfo(app, 0)).toString() }.getOrDefault(app)
            Text("$name（${list.size}）", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(horizontal = 4.dp))
            Group {
                list.sortedByDescending { it.score }.forEach { l ->
                    ListItem(headlineContent = { Text(l.text, maxLines = 3, overflow = TextOverflow.Ellipsis) },
                        supportingContent = { Text("${kinds[l.kind]} · 得分 ${l.score} · 用过 ${l.uses} 次") },
                        trailingContent = {
                            IconButton(onClick = {
                                if (RunService.active) toast("有任务在运行，请先停止")
                                else { runCatching { MemoryStore.update(this@SettingsActivity) { it.remove(l.app, l.text) } }; reload() }
                            }) { Icon(Icons.Filled.Delete, contentDescription = "删除这条经验") }
                        },
                        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                        modifier = Modifier.clickable(onClickLabel = "打开经验") { editing = l })
                }
            }
        }
        editing?.let { lesson ->
            var content by remember(lesson) { mutableStateOf(lesson.text) }
            AlertDialog(onDismissRequest = { editing = null }, title = { Text("编辑经验") }, text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("${AppPicker.label(this@SettingsActivity, lesson.app)} · ${kinds[lesson.kind]}")
                    OutlinedTextField(content, { content = it.take(ExperienceMemory.MAX_TEXT) }, Modifier.fillMaxWidth(),
                        label = { Text("经验内容") }, minLines = 3)
                }
            }, confirmButton = { Button(enabled = content.isNotBlank(), onClick = {
                runCatching {
                    check(!RunService.active) { "有任务在运行，请先停止" }
                    MemoryStore.update(this@SettingsActivity) { it.edit(lesson, content) }
                }.onSuccess { editing = null; reload(); toast("已保存") }.onFailure { toast(it.message ?: "保存失败") }
            }) { Text("保存") } }, dismissButton = { TextButton(onClick = { editing = null }) { Text("取消") } })
        }
        if (lessons.isNotEmpty() || entries.isNotEmpty()) Group {
            ListItem(headlineContent = { Text("清空全部经验", color = MaterialTheme.colorScheme.error) },
                supportingContent = { Text("${lessons.size} 条经验 · ${entries.size} 个任务日志") },
                colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                modifier = Modifier.clickable { if (RunService.active) toast("有任务在运行，请先停止") else confirmClear = true })
        }
        if (confirmClear) AlertDialog(onDismissRequest = { confirmClear = false }, title = { Text("清空全部经验？") }, text = { Text("经验和任务日志都会删除，无法恢复。") },
            confirmButton = { Button(onClick = {
                confirmClear = false
                if (RunService.active) toast("有任务在运行，请先停止")
                else {
                    MemoryStore.clear(this@SettingsActivity)
                    runCatching { JournalStore.clear(this@SettingsActivity) }
                    reload(); reloadJournal(); toast("已清空经验和任务日志")
                }
            },
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)) { Text("清空") } },
            dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("取消") } })
    }

    /** 任务日志：同一应用里同一目标的长期计划与每次运行记录（与经验记忆共用开关）。 */
    @Composable
    private fun JournalSection(entries: List<TaskJournal.Entry>, reload: () -> Unit) {
        var editing by remember { mutableStateOf<TaskJournal.Entry?>(null) }
        Text("任务日志（${entries.size}）", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(horizontal = 4.dp))
        Note("点开日志可编辑长期计划和每次运行的备注。同一应用里再次运行同一个目标时，模型会参考这些记录接着做。")
        if (entries.isEmpty()) return
        val results = mapOf(TaskJournal.Result.DONE to "完成", TaskJournal.Result.PARTIAL to "部分", TaskJournal.Result.FAILED to "失败")
        Group {
            entries.forEach { e ->
                val name = runCatching { packageManager.getApplicationLabel(packageManager.getApplicationInfo(e.app, 0)).toString() }.getOrDefault(e.app)
                ListItem(headlineContent = { Text("$name · ${e.goal.take(60)}") },
                    supportingContent = { Text("最近 ${e.runs.size} 次运行" + (e.plan.takeIf { it.isNotBlank() }?.let { "\n计划：$it" } ?: ""),
                        maxLines = 3, overflow = TextOverflow.Ellipsis) },
                    trailingContent = {
                        IconButton(onClick = {
                            if (RunService.active) toast("有任务在运行，请先停止")
                            else { runCatching { JournalStore.update(this@SettingsActivity) { it.remove(e.key) } }; reload() }
                        }) { Icon(Icons.Filled.Delete, contentDescription = "删除这个任务的日志") }
                    },
                    colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                    modifier = Modifier.clickable(onClickLabel = "打开任务日志") { editing = e })
            }
        }
        editing?.let { entry ->
            var plan by remember(entry) { mutableStateOf(entry.plan) }
            val runs = remember(entry) { entry.runs.toMutableStateList() }
            val timeFormat = remember { DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(ZoneId.systemDefault()) }
            AlertDialog(onDismissRequest = { editing = null }, title = { Text("编辑任务日志") }, text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("${AppPicker.label(this@SettingsActivity, entry.app)} · ${entry.goal}")
                    OutlinedTextField(plan, { plan = it.take(TaskJournal.MAX_PLAN) }, Modifier.fillMaxWidth(),
                        label = { Text("长期计划") }, minLines = 3, maxLines = 8)
                    runs.indices.reversed().forEach { i ->
                        val run = runs[i]
                        Text("${timeFormat.format(Instant.ofEpochMilli(run.at))} · ${results[run.result]}")
                        OutlinedTextField(run.done, { runs[i] = run.copy(done = it.take(TaskJournal.MAX_DONE)) }, Modifier.fillMaxWidth(),
                            label = { Text("已完成") }, minLines = 2, maxLines = 5)
                        OutlinedTextField(run.next, { runs[i] = run.copy(next = it.take(TaskJournal.MAX_NEXT)) }, Modifier.fillMaxWidth(),
                            label = { Text("下次继续") }, minLines = 2, maxLines = 5)
                    }
                }
            }, confirmButton = { Button(onClick = {
                runCatching {
                    check(!RunService.active) { "有任务在运行，请先停止" }
                    JournalStore.update(this@SettingsActivity) { it.edit(entry, plan, runs.toList()) }
                }.onSuccess { editing = null; reload(); toast("已保存") }.onFailure { toast(it.message ?: "保存失败") }
            }) { Text("保存") } }, dismissButton = { TextButton(onClick = { editing = null }) { Text("取消") } })
        }
    }

    // ───────── 数据与隐私 ─────────
    @Composable
    private fun DataPage() {
        var confirmClear by remember { mutableStateOf(false) }
        Group {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf("会话记录：目标、执行过程与回答，保存在应用私有目录，不导出、不上传。", "排查记录：仅在你开启时写入，不导出。",
                    "API Key：Android Keystore 加密保存，不回显。", "截图：只在内存中用于本次判断，不保存。",
                    "已安装应用列表：只在本机用于匹配目标里的应用，不发送给模型。",
                    "MCP：你添加的外部服务器地址和工具列表保存在本机，令牌用 Keystore 加密；调用参数只发给对应服务器。",
                    "技能：内置和你保存的步骤说明，保存在本机；助手只把已启用技能的名字、简介和需要时的全文发给模型。",
                    "知识库：你导入的文件和笔记，保存在本机，助手检索到的段落会发给模型；可在「知识库」里删除。",
                    "经验记忆：每个应用学到的少量经验，保存在本机，任务中作为提示发给模型；可在「经验记忆」里查看、删除或关闭。").forEach {
                    Text("· $it", style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
        Group {
            ListItem(headlineContent = { Text("清空全部会话", color = MaterialTheme.colorScheme.error) },
                supportingContent = { Text("当前 ${ChatStore.list(this@SettingsActivity).size} 个会话，删除后无法恢复") },
                colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                modifier = Modifier.clickable { if (RunService.active) toast("有任务在运行，请先停止") else confirmClear = true })
            ListItem(headlineContent = { Text("删除排查记录", color = MaterialTheme.colorScheme.error) },
                colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                modifier = Modifier.clickable { deleteTraces() })
        }
        if (confirmClear) AlertDialog(onDismissRequest = { confirmClear = false }, title = { Text("清空全部会话记录？") }, text = { Text("删除后无法恢复。") },
            confirmButton = { Button(onClick = { confirmClear = false; ChatStore.clear(this); toast("已清空会话记录"); tick++ },
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)) { Text("清空") } },
            dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("取消") } })
    }
}
