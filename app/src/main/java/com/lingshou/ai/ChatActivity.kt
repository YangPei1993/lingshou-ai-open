package com.lingshou.ai

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.lingshou.ai.core.AppMatcher
import com.lingshou.ai.core.PerceptionMode
import com.lingshou.ai.core.RunConfig
import com.lingshou.ai.core.ScheduleTimes
import com.lingshou.ai.core.Schedule
import com.lingshou.ai.core.Capabilities
import com.lingshou.ai.core.Skills
import com.lingshou.ai.core.Mcp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Calendar

/**
 * 会话主界面（Compose）：侧边抽屉是会话列表，主区域只有对话。测试工具与设置在抽屉底部。
 * 数据与执行沿用 ChatStore / RunService / Readiness；每次发送都要经过一次明确的外发同意。
 */
class ChatActivity : ComponentActivity() {
    /** 状态与逻辑都在 ViewModel 里，屏幕旋转等重建界面时不丢；这里只负责显示和转交点击。 */
    private val vm: ChatViewModel by viewModels()
    private val chatId get() = vm.chatId
    private val target get() = vm.target
    private val extras get() = vm.extras
    private val fullAccess get() = vm.fullAccess
    private val assistantOn get() = vm.assistantOn
    private val assistantBusy get() = vm.assistantBusy
    private val followUpContext get() = vm.followUpContext
    private val setupBusy get() = vm.setupBusy
    private val setupMessage get() = vm.setupMessage
    private var tick: Int get() = vm.tick; set(v) { vm.tick = v }
    private var scheduleToken: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        // 键盘弹出时只由 Compose 的 imePadding 让出位置（窗口不再整体上推），避免空白和标题栏被推出屏幕。
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE) // 会话内容可能含界面文字，禁止系统截图
        setContent { AppTheme { ChatScreen() } }
        // 只在首次创建时处理定时任务：屏幕旋转重建时 intent 还在，不能再启动一次。
        if (savedInstanceState == null) scheduleToken = intent?.getStringExtra(ScheduleRunner.EXTRA_LAUNCH_TOKEN)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        scheduleToken = intent.getStringExtra(ScheduleRunner.EXTRA_LAUNCH_TOKEN)
    }

    override fun onResume() {
        super.onResume()
        // 回到本页面时暂停，避免在控制器自己的界面上操作；虚拟屏运行时目标不在这块屏上，不必暂停。
        if (!VirtualScreen.active) RunService.instance?.pauseForUser()
        ExplorerService.instance?.overlay?.cancelCapture()
        vm.onResume()
        scheduleToken?.let { token ->
            scheduleToken = null
            vm.startScheduled(token)
        }
    }

    private fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_LONG).show()
    private fun appName(pkg: String) = vm.appName(pkg)
    /** "test" 打开测试工具；其余打开设置页，可带 SettingsActivity 支持的页面名（如 "model"），"index" 为设置首页。 */
    private fun openSettings(section: String) = if (section == "test") startActivity(Intent(this, TestToolsActivity::class.java))
        else startActivity(Intent(this, SettingsActivity::class.java).apply { if (section != "index") putExtra(SettingsActivity.EXTRA_PAGE, section) })

    private fun lastTime(c: ChatStore.Summary) = c.updated
    private fun requestNotifications() { if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 9) }

    private fun doStep(step: Readiness.Step) {
        when (step) {
            Readiness.Step.ACCESSIBILITY -> Readiness.openAccessibility(this)
            Readiness.Step.NOTIFICATION -> requestNotifications()
            Readiness.Step.MODEL, Readiness.Step.PROBE -> openSettings("model")
        }
    }

    // ───────── 界面 ─────────
    @OptIn(ExperimentalMaterial3Api::class)
    @Composable
    private fun ChatScreen() {
        val drawer = rememberDrawerState(DrawerValue.Closed)
        val scope = rememberCoroutineScope()
        // 每秒刷新：会话内容、运行状态、就绪情况都来自现有组件。
        LaunchedEffect(Unit) { while (true) { delay(1000); tick++ } }
        LaunchedEffect(Unit) {
            vm.events.collect { e ->
                when (e) {
                    is ChatViewModel.Event.Toast -> toast(e.text)
                    ChatViewModel.Event.RequestNotifications -> requestNotifications()
                }
            }
        }
        val t = tick
        val chats = remember(t) { ChatStore.list(this@ChatActivity) }
        val chat = remember(t, chatId) { chatId.takeIf { it.isNotEmpty() }?.let { ChatStore.load(this@ChatActivity, it) } }
        val missing = remember(t) { Readiness.missing(this@ChatActivity) }
        val paused = RunService.live?.paused == true
        val runningHere = RunService.active && RunService.chatId == chatId && chatId.isNotEmpty()
        // 实时画面随每秒刷新读取（只在内存中）。
        val live = if (runningHere && t >= 0) LiveScreen.snapshot else null
        // 虚拟屏运行时更快刷新预览（只读内存里的最新一帧）。
        var frameTick by remember { mutableIntStateOf(0) }
        LaunchedEffect(runningHere) { while (runningHere) { delay(300); if (VirtualScreen.active) frameTick++ } }
        val virtualPreview = if (runningHere && frameTick >= 0 && VirtualScreen.active) VirtualScreen.preview else null
        val blocks = ChatHistory.group(chat?.messages.orEmpty())
        val listState = rememberLazyListState()
        val messageCount = chat?.messages?.size ?: 0
        LaunchedEffect(messageCount, chatId) {
            val total = listState.layoutInfo.totalItemsCount
            if (total > 0) listState.animateScrollToItem(total - 1)
        }

        ModalNavigationDrawer(drawerState = drawer, drawerContent = {
            DrawerContent(chats, missing,
                onPick = { vm.selectChat(it); scope.launch { drawer.close() } },
                onNew = { vm.newChat(runningHere); if (!runningHere) scope.launch { drawer.close() } },
                onDelete = { id -> vm.deleteChat(id) },
                onTools = { scope.launch { drawer.close() }; openSettings("test") },
                onSettings = { scope.launch { drawer.close() }; openSettings("index") })
        }) {
            Scaffold(
                topBar = {
                    CenterAlignedTopAppBar(
                        title = { Text(chat?.title ?: "新对话", maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium) },
                        navigationIcon = { IconButton(onClick = { scope.launch { drawer.open() } }) { Icon(Icons.Filled.Menu, contentDescription = "对话列表") } },
                        actions = { IconButton(onClick = { vm.newChat(runningHere) }) { Icon(Icons.Filled.Edit, contentDescription = "新对话") } })
                },
                bottomBar = { Composer(runningHere) }
            ) { padding ->
                LazyColumn(state = listState, modifier = Modifier.fillMaxSize().padding(padding).padding(horizontal = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp), contentPadding = PaddingValues(vertical = 12.dp)) {
                    if (missing.any { it.required }) item { GuideCard(missing) }
                    if (blocks.isEmpty()) item { EmptyState() }
                    items(blocks.size) { i ->
                        val b = blocks[i]
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            b.user?.let { UserBubble(it.text) }
                            val isLast = i == blocks.lastIndex
                            val isLive = runningHere && isLast
                            RunView(b, running = isLive, paused = paused, thinking = isLast && assistantBusy, waiting = isLast && vm.awaitingUser(),
                                live = if (isLive) live else null, virtualPreview = if (isLive) virtualPreview else null)
                        }
                    }
                }
            }
        }
        vm.pendingConsent?.let { (c, goal) -> ConsentDialog(c, goal) }
        if (vm.confirmFullAccess) FullAccessDialog()
        if (vm.confirmAssistant) AssistantDialog()
        vm.pendingSchedule?.let { ScheduleConfirmDialog(it) }
        vm.pendingDelete?.let { DeleteScheduleDialog(it) }
        vm.pendingNote?.let { NoteDialog(it) }
        vm.pendingSkill?.let { SkillDialog(it) }
        vm.pendingMcp?.let { McpDialog(it) }
    }

    @Composable
    private fun McpDialog(p: ChatViewModel.McpProposal) {
        val target = remember(p) { AssistantTools.mcpHost(this, p.cap) }
        AlertDialog(onDismissRequest = { vm.answerMcp(p, false) }, title = { Text("调用外部工具？") }, text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(p.cap.title, fontWeight = FontWeight.Medium)
                Text("会把下面的参数发送到：${target ?: "（已删除）"}", style = MaterialTheme.typography.bodyMedium)
                Surface(color = MaterialTheme.colorScheme.surfaceContainerHighest, shape = RoundedCornerShape(8.dp)) {
                    SelectionContainer { Text(runCatching { p.args.toString(2) }.getOrDefault(p.args.toString()).take(3000),
                        style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(8.dp)) }
                }
                Text("外部服务返回的内容会交给模型继续处理。只在你信任这个服务、参数里没有不想发出去的信息时允许。可以在「设置 → MCP 服务器」把这个工具设成总是允许或关闭。",
                    style = MaterialTheme.typography.bodySmall)
            }
        }, confirmButton = { Button(enabled = target != null, onClick = { vm.answerMcp(p, true) }) { Text("允许这一次") } },
            dismissButton = { TextButton(onClick = { vm.answerMcp(p, false) }) { Text("不要") } })
    }

    @Composable
    private fun SkillDialog(p: ChatViewModel.SkillProposal) {
        // 编辑中的文字用 rememberSaveable：屏幕旋转后不丢。
        var name by rememberSaveable(p) { mutableStateOf(p.name) }
        var desc by rememberSaveable(p) { mutableStateOf(p.description) }
        var body by rememberSaveable(p) { mutableStateOf(p.body) }
        val warnings = Skills.warnings("$name\n$desc\n$body")
        AlertDialog(onDismissRequest = { vm.answerSkill(null, null, null) }, title = { Text("助手想新建一个技能") }, text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(name, { name = it.take(Skills.MAX_NAME) }, Modifier.fillMaxWidth(), label = { Text("名字") }, singleLine = true)
                OutlinedTextField(desc, { desc = it.take(Skills.MAX_DESCRIPTION) }, Modifier.fillMaxWidth(), label = { Text("什么时候用") }, minLines = 2)
                OutlinedTextField(body, { body = it.take(Skills.MAX_BODY) }, Modifier.fillMaxWidth(), label = { Text("步骤（可修改）") }, minLines = 5, maxLines = 14)
                warnings.forEach { Text("⚠ $it", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
                Text("技能只是给助手的步骤说明，不能增加能力或权限；每一步仍按原来的确认和安全规则执行。", style = MaterialTheme.typography.bodySmall)
            }
        }, confirmButton = { Button(enabled = name.isNotBlank() && desc.isNotBlank() && body.isNotBlank(), onClick = { vm.answerSkill(name, desc, body) }) { Text("保存") } },
            dismissButton = { TextButton(onClick = { vm.answerSkill(null, null, null) }) { Text("不要") } })
    }

    @Composable
    private fun NoteDialog(p: ChatViewModel.NoteProposal) {
        var title by rememberSaveable(p) { mutableStateOf(p.title) }
        var content by rememberSaveable(p) { mutableStateOf(p.content) }
        AlertDialog(onDismissRequest = { vm.answerNote(null, null) },
            title = { Text(if (p.fromAssistant) "助手想存入知识库" else "存入知识库") }, text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(title, { title = it.take(60) }, Modifier.fillMaxWidth(), label = { Text("标题") }, singleLine = true)
                OutlinedTextField(content, { content = it.take(5000) }, Modifier.fillMaxWidth(), label = { Text("内容（可修改）") }, minLines = 4, maxLines = 12)
                Text("保存在本机知识库；之后助手检索到相关内容时，会把那几段发给模型。不要存密码、验证码、卡号等。",
                    style = MaterialTheme.typography.bodySmall)
            }
        }, confirmButton = { Button(enabled = content.isNotBlank(), onClick = { vm.answerNote(title, content) }) { Text("保存") } },
            dismissButton = { TextButton(onClick = { vm.answerNote(null, null) }) { Text("取消") } })
    }

    @Composable
    private fun AssistantDialog() {
        val c = AppConfig.load(this)
        val caps = Capabilities.enabled(AssistantPrefs.disabled(this))
        AlertDialog(onDismissRequest = { vm.confirmAssistant = false }, title = { Text("开启助手？") }, text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("开启后，你发的每条消息先交给模型理解和规划，由它决定直接回答，还是调用下面的能力：")
                caps.forEach { Text("· ${it.title}：${it.summary}" + if (it.needsConfirm) "" else "（自动）", style = MaterialTheme.typography.bodySmall) }
                Text("执行手机任务、创建或删除定时任务、存入知识库、新建技能、调用外部 MCP 工具之前都会请你确认（你设为“总是允许”的外部工具除外）；在输入栏打开完全放开后，这些都直接执行，做了什么写在会话里。助手不能改权限、开完全放开、添加服务器或绕过任何安全底线。",
                    style = MaterialTheme.typography.bodySmall)
                Text("会把你的消息、本会话最近几轮的文字，以及需要时的定时任务列表、本机经验、知识库里检索到的段落和已启用技能的内容发送到：${c.aiEndpoint}（可能产生费用）。服务地址变更后需要重新开启。",
                    style = MaterialTheme.typography.bodyMedium)
            }
        }, confirmButton = { Button(enabled = c.aiEnabled, onClick = {
                vm.confirmAssistant = false
                vm.setAssistant(true)
            }) { Text(if (c.aiEnabled) "同意并开启" else "需要先启用模型") } },
            dismissButton = { TextButton(onClick = { vm.confirmAssistant = false }) { Text("取消") } })
    }

    @Composable
    private fun ScheduleConfirmDialog(p: ChatViewModel.ScheduleProposal) {
        val c = remember { AppConfig.load(this) }
        var consent by rememberSaveable(p) { mutableStateOf(false) }
        val days = listOf("一", "二", "三", "四", "五", "六", "日")
        val whenText = when (p.draft.kind) {
            com.lingshou.ai.core.Schedule.Kind.INTERVAL -> ScheduleTimes.intervalText(p.draft.intervalMs)
            com.lingshou.ai.core.Schedule.Kind.ONCE -> java.time.Instant.ofEpochMilli(p.draft.onceAt).atZone(java.time.ZoneId.systemDefault()).let { t ->
                "%d月%d日 %02d:%02d（到点一次）".format(t.monthValue, t.dayOfMonth, t.hour, t.minute) }
            else -> (if (p.draft.days.isEmpty()) "每天" else "每周" + p.draft.days.sorted().joinToString("、") { days[it - 1] }) + " %02d:%02d".format(p.draft.hour, p.draft.minute)
        }
        AlertDialog(onDismissRequest = { vm.answerSchedule(false) }, title = { Text("助手想创建定时任务") }, text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(whenText, fontWeight = FontWeight.Medium)
                Text("应用：" + p.packages.joinToString("、") { appName(it) })
                Text("目标：" + p.draft.goal)
                Text(p.draft.execution.describe(c.durationMinutes))
                Text("定时只决定何时开始；两轮之间不盯屏。本轮到时限、达到步骤或请求上限、受阻或被停止时结束。", style = MaterialTheme.typography.bodySmall)
                Text("到点按当时的权限运行：没开完全放开时不能发布或发送；在输入栏打开完全放开后，定时任务也按完全放开运行。", style = MaterialTheme.typography.bodySmall)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = consent, onCheckedChange = { consent = it })
                    Text("同意到点后不再逐次确认，自动把目标、该应用的界面文字、需要时的完整屏幕截图（含键盘；未授权应用区域遮蔽）和本机经验发送到 ${c.aiEndpoint}。手机需亮屏解锁才会开始。",
                        style = MaterialTheme.typography.bodySmall)
                }
            }
        }, confirmButton = { Button(enabled = consent, onClick = { vm.answerSchedule(true) }) { Text("创建") } },
            dismissButton = { TextButton(onClick = { vm.answerSchedule(false) }) { Text("不要") } })
    }

    @Composable
    private fun DeleteScheduleDialog(p: ChatViewModel.DeleteProposal) {
        val s = p.schedule
        AlertDialog(onDismissRequest = { vm.answerDelete(false) }, title = { Text("助手想删除定时任务") },
            text = { Text("${ScheduleTimes.describe(s)} · ${appName(s.targetPackage)}\n${s.goal}") },
            confirmButton = { Button(onClick = { vm.answerDelete(true) },
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)) { Text("删除") } },
            dismissButton = { TextButton(onClick = { vm.answerDelete(false) }) { Text("保留") } })
    }

    @Composable
    private fun DrawerContent(chats: List<ChatStore.Summary>, missing: List<Readiness.Step>, onPick: (String) -> Unit, onNew: () -> Unit,
                              onDelete: (String) -> Unit, onTools: () -> Unit, onSettings: () -> Unit) {
        var query by remember { mutableStateOf("") }
        var confirmDelete by remember { mutableStateOf<ChatStore.Summary?>(null) }
        ModalDrawerSheet(modifier = Modifier.width(310.dp)) {
            Column(Modifier.fillMaxHeight().padding(horizontal = 12.dp, vertical = 12.dp)) {
                Text("灵手AI", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(start = 8.dp, bottom = 12.dp))
                OutlinedTextField(value = query, onValueChange = { query = it }, modifier = Modifier.fillMaxWidth(), singleLine = true,
                    placeholder = { Text("搜索对话") }, leadingIcon = { Icon(Icons.Filled.Search, null) }, shape = RoundedCornerShape(14.dp))
                Spacer(Modifier.height(8.dp))
                NavigationDrawerItem(label = { Text("新对话") }, icon = { Icon(Icons.Filled.Add, null) }, selected = false, onClick = onNew)
                val shown = chats.filter { query.isBlank() || it.title.contains(query.trim(), ignoreCase = true) }
                val today = Calendar.getInstance().apply { set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0) }.timeInMillis
                LazyColumn(Modifier.weight(1f)) {
                    if (shown.isEmpty()) item {
                        Text(if (chats.isEmpty()) "还没有对话" else "没有匹配的对话", color = MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(16.dp))
                    }
                    listOf("今天" to shown.filter { lastTime(it) >= today }, "更早" to shown.filter { lastTime(it) < today }).forEach { (label, group) ->
                        if (group.isNotEmpty()) {
                            item { Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(start = 16.dp, top = 12.dp, bottom = 4.dp)) }
                            items(group, key = { it.id }) { c -> ChatRow(c, c.id == chatId, onClick = { onPick(c.id) }, onLongClick = { confirmDelete = c }) }
                        }
                    }
                }
                HorizontalDivider(Modifier.padding(vertical = 8.dp))
                NavigationDrawerItem(label = { Text("测试工具") }, icon = { Icon(Icons.Filled.Build, null) }, selected = false, onClick = onTools)
                val notReady = missing.any { it.required }
                NavigationDrawerItem(label = { Text("设置") }, icon = { Icon(Icons.Filled.Settings, null) }, selected = false, onClick = onSettings,
                    badge = { Text(if (notReady) "需要准备" else "已就绪", style = MaterialTheme.typography.labelSmall,
                        color = if (notReady) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary) })
            }
        }
        confirmDelete?.let { c ->
            AlertDialog(onDismissRequest = { confirmDelete = null }, title = { Text("删除这个对话？") }, text = { Text(c.title) },
                confirmButton = { TextButton(onClick = { onDelete(c.id); confirmDelete = null }) { Text("删除", color = MaterialTheme.colorScheme.error) } },
                dismissButton = { TextButton(onClick = { confirmDelete = null }) { Text("取消") } })
        }
    }

    @OptIn(ExperimentalFoundationApi::class)
    @Composable
    private fun ChatRow(c: ChatStore.Summary, selected: Boolean, onClick: () -> Unit, onLongClick: () -> Unit) {
        val running = RunService.active && RunService.chatId == c.id
        val status = when {
            running -> "运行中"
            ChatMarks.outcome(c.end) == ChatMarks.Outcome.DONE -> "已完成"
            ChatMarks.outcome(c.end) != ChatMarks.Outcome.NONE -> "未完成"
            else -> ""
        }
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
            .background(if (selected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick).padding(horizontal = 16.dp, vertical = 10.dp)) {
            Text(c.title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyLarge)
            Text(listOf(appName(c.target), status).filter { it.isNotBlank() }.joinToString(" · "), style = MaterialTheme.typography.bodySmall,
                color = if (running) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }

    @Composable
    private fun GuideCard(missing: List<Readiness.Step>) {
        Card(shape = RoundedCornerShape(20.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh)) {
            Column(Modifier.padding(18.dp)) {
                Text("开始前还需要准备", style = MaterialTheme.typography.titleMedium)
                Text("完成下面几步就能开始，之后都能在「设置」里修改。", style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 2.dp, bottom = 8.dp))
                Readiness.Step.values().forEach { step ->
                    val ok = step !in missing
                    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(if (ok) Icons.Filled.CheckCircle else Icons.Filled.Info, null,
                            tint = if (ok) MaterialTheme.colorScheme.primary else if (step.required) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.outline)
                        Text(step.title, Modifier.weight(1f).padding(start = 10.dp), style = MaterialTheme.typography.bodyMedium,
                            color = if (ok) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface)
                        if (!ok && step != Readiness.Step.MODEL && step != Readiness.Step.PROBE)
                            FilledTonalButton(onClick = { doStep(step) }, contentPadding = PaddingValues(horizontal = 14.dp)) { Text(step.action) }
                    }
                    // 模型和 Key 直接在这里填写、测试，不跳到设置页。
                    if (!ok && step == Readiness.Step.MODEL) ModelQuickSetup()
                    if (!ok && step == Readiness.Step.PROBE && Readiness.Step.MODEL !in missing) ProbeQuick()
                }
                KeepScreenSwitch()
            }
        }
    }

    @Composable
    private fun KeepScreenSwitch() {
        val on = AppConfig.keepScreenOnRun(this)
        Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(end = 8.dp)) {
                Text("执行中保持屏幕常亮", style = MaterialTheme.typography.bodyMedium)
                Text("只在任务执行期间不让屏幕自动熄灭，结束或关掉开关后按系统原来的锁屏时间。不修改系统设置，也不解锁手机。",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Switch(checked = on, onCheckedChange = { AppConfig.setKeepScreenOnRun(this@ChatActivity, it); tick++ })
        }
    }

    @OptIn(ExperimentalLayoutApi::class)
    @Composable
    private fun ModelQuickSetup() {
        var preset by remember { mutableStateOf(com.lingshou.ai.core.ModelPresets.all.first()) }
        var key by remember { mutableStateOf("") } // 只在内存里，不进入保存的界面状态
        Column(Modifier.fillMaxWidth().padding(start = 34.dp, bottom = 6.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                com.lingshou.ai.core.ModelPresets.all.forEach { p -> FilterChip(selected = p == preset, onClick = { preset = p }, label = { Text(p.name) }) }
            }
            OutlinedTextField(key, { key = it.trim() }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("${preset.name} 的 API Key") },
                visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Password, autoCorrect = false))
            Text("保存后会用 ${preset.model}；Key 只用 Keystore 加密存在本机。每次开始任务前仍会请你确认，确认后才把目标、界面文字和需要时的截图发给 ${preset.name}，可能产生费用。",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Button(enabled = key.isNotBlank() && !setupBusy, onClick = { if (vm.quickSetup(preset, key)) key = "" }) { Text(if (setupBusy) "正在测试…" else "保存并测试") }
                TextButton(onClick = { openSettings("model") }) { Text("其他服务") }
            }
            setupMessage?.let { (ok, t) -> Text(t, color = if (ok) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
        }
    }

    @Composable
    private fun ProbeQuick() {
        Column(Modifier.fillMaxWidth().padding(start = 34.dp, bottom = 6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("发一条固定测试消息，不含你的内容，可能产生少量费用。", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                FilledTonalButton(enabled = !setupBusy, onClick = { vm.probeSaved() }, contentPadding = PaddingValues(horizontal = 14.dp)) { Text(if (setupBusy) "测试中…" else "测试") }
            }
            setupMessage?.let { (ok, t) -> Text(t, color = if (ok) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
        }
    }

    @Composable
    private fun EmptyState() {
        val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        Column(Modifier.fillMaxWidth().padding(top = 56.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(when (hour) { in 5..11 -> "上午好"; in 12..17 -> "下午好"; else -> "晚上好" }, style = MaterialTheme.typography.headlineMedium)
            Text("想让我在手机上帮你做什么？", style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 6.dp, bottom = 16.dp))
            Text("在下方选择应用、写下目标。执行过程和结果会显示在这里，只保存在本机。", style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.outline, modifier = Modifier.padding(horizontal = 24.dp))
        }
    }

    @Composable
    private fun UserBubble(text: String) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            Surface(color = MaterialTheme.colorScheme.primary, shape = RoundedCornerShape(20.dp, 20.dp, 6.dp, 20.dp), modifier = Modifier.widthIn(max = 300.dp)) {
                SelectionContainer { Text(text, color = MaterialTheme.colorScheme.onPrimary, style = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) }
            }
        }
    }

    @OptIn(ExperimentalLayoutApi::class)
    @Composable
    private fun RunView(b: ChatHistory.RunBlock, running: Boolean, paused: Boolean, thinking: Boolean = false, waiting: Boolean = false,
                        live: LiveScreen.Snapshot? = null, virtualPreview: android.graphics.Bitmap? = null) {
        val terminal = b.items.lastOrNull { ChatMarks.isTerminal(it) }?.let { ChatMarks.resolved(it) }.orEmpty()
        val incomplete = b.items.any { ChatMarks.isIncompleteAnswer(it) }
        val answer = b.items.lastOrNull { it.role == "answer" }?.text
        val goal = b.items.firstOrNull { it.role == "goal" }?.text
        val steps = b.items.filter { it.role in setOf("thought", "action", "status") && !ChatHistory.isBoundary(it) }
        val actions = b.items.count { it.role == "action" }
        val label = ChatHistory.runStatus(terminal, answer != null, incomplete, actions, running, paused, thinking, waiting)
        val first = b.items.firstOrNull()?.time ?: b.user?.time ?: 0
        val last = b.items.lastOrNull()?.time ?: first
        val app = b.items.firstOrNull { ChatMarks.isStart(it) }?.let { ChatMarks.apps(it) }
        var expanded by remember(b.user?.time) { mutableStateOf(false) }
        val showScreen = vm.showLiveScreen
        val scheme = MaterialTheme.colorScheme

        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            // 助手的开场：模型对目标的理解
            goal?.let { SelectionContainer { Text(it, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(horizontal = 4.dp)) } }
            Card(shape = RoundedCornerShape(18.dp), colors = CardDefaults.cardColors(containerColor = scheme.surfaceContainerLow),
                modifier = Modifier.fillMaxWidth().animateContentSize()) {
                Column(Modifier.padding(14.dp)) {
                    val color = when (label) {
                        "正在进行", "正在思考", "已完成" -> scheme.primary
                        "已暂停", "等待确认", "未完成" -> scheme.tertiary
                        else -> scheme.outline
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(8.dp).clip(CircleShape).background(color))
                        Text(label, style = MaterialTheme.typography.labelLarge, color = color, modifier = Modifier.padding(start = 8.dp))
                        Text(listOfNotNull(app?.takeIf { it.isNotBlank() }, actions.takeIf { it > 0 }?.let { "$it 步" },
                            StatusLabels.duration(last - first).takeIf { last > first }).joinToString(" · "),
                            style = MaterialTheme.typography.labelMedium, color = scheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f).padding(start = 8.dp))
                    }
                    if (thinking && !running) LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 10.dp).clip(RoundedCornerShape(4.dp)))
                    if (running) {
                        LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 10.dp).clip(RoundedCornerShape(4.dp)))
                        steps.lastOrNull()?.let { Text(it.text, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis) }
                        TextButton(onClick = { vm.setLiveScreen(!showScreen) },
                            contentPadding = PaddingValues(horizontal = 8.dp)) {
                            Icon(if (showScreen) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown, null)
                            Text(if (showScreen) "收起实时画面" else "查看实时画面")
                        }
                        if (showScreen) LiveScreenView(live, Modifier.fillMaxWidth().padding(bottom = 4.dp), virtualPreview)
                    }
                    if (expanded) Column(Modifier.padding(top = 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) { steps.forEach { StepLine(it) } }
                    else if (!running) steps.lastOrNull()?.let { Box(Modifier.padding(top = 8.dp)) { StepLine(it) } }
                    Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (steps.size > 1) TextButton(onClick = { expanded = !expanded }, contentPadding = PaddingValues(horizontal = 8.dp)) {
                            Icon(if (expanded) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown, null)
                            Text(if (expanded) "收起步骤" else "查看全部 ${steps.size} 步")
                        }
                        Spacer(Modifier.weight(1f))
                        if (running) {
                            FilledTonalButton(onClick = { vm.togglePause() }, contentPadding = PaddingValues(horizontal = 14.dp)) {
                                if (paused) Icon(Icons.Filled.PlayArrow, null, Modifier.size(18.dp))
                                Text(if (paused) "继续" else "暂停")
                            }
                            OutlinedButton(onClick = { vm.stop() }, contentPadding = PaddingValues(horizontal = 14.dp),
                                colors = ButtonDefaults.outlinedButtonColors(contentColor = scheme.error)) { Text("停止") }
                        }
                    }
                }
            }
            answer?.let { a ->
                Surface(color = scheme.secondaryContainer, shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp)) {
                        Text("结果", style = MaterialTheme.typography.labelLarge, color = scheme.onSecondaryContainer)
                        SelectionContainer { Text(a, style = MaterialTheme.typography.bodyLarge, color = scheme.onSecondaryContainer, modifier = Modifier.padding(top = 6.dp)) }
                    }
                }
            }
            // 放不下时换行（大字体下不挤压、不重叠）。
            if (!running && b.user != null) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (answer != null) AssistChip(onClick = {
                    (getSystemService(CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("结果", answer)); toast("已复制")
                }, label = { Text("复制", maxLines = 1, softWrap = false) }, leadingIcon = { Icon(Icons.Filled.Share, null, Modifier.size(16.dp)) })
                AssistChip(onClick = { vm.send(b.user.text, retry = true) }, label = { Text("重试", maxLines = 1, softWrap = false) }, leadingIcon = { Icon(Icons.Filled.Refresh, null, Modifier.size(16.dp)) })
                if (answer != null) AssistChip(onClick = { vm.followUpContext = answer }, label = { Text("继续追问", maxLines = 1, softWrap = false) },
                    leadingIcon = { Icon(Icons.Filled.Create, null, Modifier.size(16.dp)) })
                if (answer != null) AssistChip(onClick = { vm.proposeNote(b.user.text.lines().first().take(40), answer.take(5000)) },
                    label = { Text("存入知识库", maxLines = 1, softWrap = false) }, leadingIcon = { Icon(Icons.Filled.Add, null, Modifier.size(16.dp)) })
            }
        }
    }

    @Composable
    private fun StepLine(m: ChatStore.Message) {
        val scheme = MaterialTheme.colorScheme
        Row(verticalAlignment = Alignment.Top) {
            when (m.role) {
                "action" -> Icon(Icons.Filled.Check, null, Modifier.size(16.dp).padding(top = 2.dp), tint = scheme.primary)
                "thought" -> Box(Modifier.padding(top = 7.dp, start = 4.dp, end = 4.dp).size(6.dp).clip(CircleShape).background(scheme.outline))
                else -> Icon(Icons.Filled.Warning, null, Modifier.size(16.dp).padding(top = 2.dp), tint = scheme.tertiary)
            }
            Text(m.text, style = MaterialTheme.typography.bodyMedium, color = if (m.role == "thought") scheme.onSurfaceVariant else scheme.onSurface,
                modifier = Modifier.padding(start = 8.dp))
        }
    }

    @OptIn(ExperimentalLayoutApi::class)
    @Composable
    private fun Composer(runningHere: Boolean) {
        var text by remember { mutableStateOf("") }
        val scheme = MaterialTheme.colorScheme
        Surface(tonalElevation = 2.dp) {
            Column(Modifier.fillMaxWidth().navigationBarsPadding().imePadding().padding(horizontal = 12.dp, vertical = 8.dp)) {
                if (followUpContext.isNotBlank()) AssistChip(onClick = { vm.followUpContext = "" }, label = { Text("基于上一轮结果继续") },
                    trailingIcon = { Icon(Icons.Filled.Close, contentDescription = "取消", modifier = Modifier.size(16.dp)) }, modifier = Modifier.padding(bottom = 4.dp))
                Surface(shape = RoundedCornerShape(24.dp), color = scheme.surfaceContainerHighest) {
                    Column(Modifier.padding(start = 6.dp, end = 8.dp, top = 2.dp, bottom = 6.dp)) {
                        TextField(value = text, onValueChange = { text = it }, modifier = Modifier.fillMaxWidth(), maxLines = 5,
                            placeholder = { Text(when { followUpContext.isNotBlank() -> "在上一轮结果的基础上，还要做什么？"; runningHere -> "正在执行中…"; assistantBusy -> "助手正在规划…"; assistantOn -> "说说要做什么，比如：每天 8 点帮我领地铁跑酷的礼品"; else -> "比如：在小红书搜 iPhone 评测，把要点记到备忘录" }) },
                            colors = TextFieldDefaults.colors(focusedContainerColor = Color.Transparent, unfocusedContainerColor = Color.Transparent,
                                focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent))
                        Row(Modifier.padding(start = 8.dp), verticalAlignment = Alignment.Bottom) {
                            // 第一个应用是起点；“+”添加任务中还会用到的应用（跨应用），点已添加的应用移除。
                            // 所有按钮放在一个可换行的区域里：屏幕窄或字体大时换到下一行，不互相挤压覆盖；发送按钮固定在右侧。
                            FlowRow(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                AssistChip(onClick = { AppPicker.show(this@ChatActivity, Ui(this@ChatActivity), { toast(it) }) { vm.pickTarget(it) } },
                                    label = { Text(if (target.isBlank()) "自动选择应用" else appName(target), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                    leadingIcon = { Icon(if (target.isBlank()) Icons.Filled.Star else Icons.Filled.Home, null, Modifier.size(16.dp)) },
                                    // 已选起点时可清除，回到按目标自动选择。
                                    trailingIcon = if (target.isBlank()) null else ({ Icon(Icons.Filled.Close, contentDescription = "改为自动选择",
                                        modifier = Modifier.size(14.dp).clickable { vm.clearTarget() }) }),
                                    modifier = Modifier.widthIn(max = 180.dp))
                                extras.forEach { pkg ->
                                    InputChip(selected = false, onClick = { vm.removeExtra(pkg) },
                                        label = { Text(appName(pkg), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                        trailingIcon = { Icon(Icons.Filled.Close, contentDescription = "移除", modifier = Modifier.size(14.dp)) },
                                        modifier = Modifier.widthIn(max = 140.dp))
                                }
                                if (extras.size < RunConfig.MAX_EXTRA_APPS && target.isNotBlank() && target != AppConfig.DEMO)
                                    AssistChip(onClick = { AppPicker.show(this@ChatActivity, Ui(this@ChatActivity), { toast(it) }) { vm.addExtra(it) } },
                                        label = { Text(if (extras.isEmpty()) "跨应用" else "应用", maxLines = 1, softWrap = false) },
                                        leadingIcon = { Icon(Icons.Filled.Add, null, Modifier.size(16.dp)) })
                                // 完全放开开关：开启需二次确认，关闭立即生效。
                                FilterChip(selected = fullAccess, onClick = { if (fullAccess) vm.changeFullAccess(false) else vm.confirmFullAccess = true },
                                    label = { Text("完全放开", maxLines = 1, softWrap = false) }, leadingIcon = if (fullAccess) ({ Icon(Icons.Filled.Check, null, Modifier.size(14.dp)) }) else null)
                                FilterChip(selected = assistantOn, onClick = {
                                        if (assistantOn) vm.setAssistant(false) else vm.confirmAssistant = true },
                                    label = { Text("助手", maxLines = 1, softWrap = false) }, leadingIcon = if (assistantOn) ({ Icon(Icons.Filled.Check, null, Modifier.size(14.dp)) }) else null)
                            }
                            Spacer(Modifier.width(6.dp))
                            FilledIconButton(onClick = { if (vm.submit(text)) text = "" }, enabled = !runningHere && !assistantBusy) {
                                Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "发送")
                            }
                        }
                    }
                }
            }
        }
    }

    @Composable
    private fun FullAccessDialog() {
        AlertDialog(onDismissRequest = { vm.confirmFullAccess = false },
            title = { Text("开启完全放开？") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("这是唯一的权限开关，开启后放开所有能放开的，不再逐项问你：")
                    Text("· 任务：点击任何按钮、发布、发送消息、删除、输入文字并回车、自己打开其他应用；开始前不再弹确认\n" +
                        "· 助手：直接执行手机任务、创建/删除定时任务、存入知识库、新建技能、调用外部 MCP 工具，做了什么都会写在会话里\n" +
                        "· 应用运行时权限弹窗：由模型自行判断允许或拒绝\n· 定时任务：到点按完全放开运行", style = MaterialTheme.typography.bodySmall)
                    Text("始终不放开：付款、转账、红包、充值、购买类按钮先在悬浮条问你（没人点就当作拒绝）；不输入密码、验证码、卡号、证件号；不点看广告领奖励；不打开安装器和权限设置；不解锁手机。",
                        style = MaterialTheme.typography.bodySmall)
                    Text("同意之后每次任务不再单独确认，自动把目标、界面文字、需要时的完整屏幕截图（含键盘；未授权应用区域遮蔽）、本机经验和任务记录发送到：${AppConfig.load(this@ChatActivity).aiEndpoint}（可能产生费用）。服务地址变了会自动关闭。",
                        style = MaterialTheme.typography.bodyMedium)
                    Text("模型可能看错或误解，界面和外部工具的文字也可能误导它。只在你信任的账号上使用，运行时可随时用悬浮条停止，在输入栏再点一次即可关闭。",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
            },
            confirmButton = { Button(enabled = AppConfig.load(this).aiEnabled, onClick = { vm.confirmFullAccess = false; vm.changeFullAccess(true) },
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)) { Text("我了解，开启") } },
            dismissButton = { TextButton(onClick = { vm.confirmFullAccess = false }) { Text("取消") } })
    }

    @Composable
    private fun ConsentDialog(c: RunConfig, goal: String) {
        AlertDialog(onDismissRequest = { vm.answerConsent(false) },
            title = { Text("开始执行？") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("应用：" + c.allowedPackages.joinToString("、") { appName(it) }, fontWeight = FontWeight.Medium)
                    Text(com.lingshou.ai.core.TaskExecution.Draft(c.executionMode, c.durationMinutes, c.stopCondition).describe(c.durationMinutes))
                    Text("到时限、达到步骤或请求上限、受阻或被停止时结束；持续盯屏会在空闲时等待后继续观察。", style = MaterialTheme.typography.bodySmall)
                    if (vm.pendingHistory) Text("会带上本会话之前的目标和结果，帮助理解这句话。", style = MaterialTheme.typography.bodySmall)
                    if (c.fullAccess) Text("完全放开：Agent 自己决定并执行，不再逐步问你（包括发送消息、删除、打开其他应用、输入文字，以及判断应用运行时权限弹窗的允许或拒绝）。只有付款、转账、红包、充值、购买类按钮会先在悬浮条问你；密码、验证码、卡号、证件号不会输入。",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    else if (c.askForApps) Text("需要其他应用时，会先在悬浮条上问你，你允许后才打开并读取它的界面。", style = MaterialTheme.typography.bodySmall)
                    Text("会把你的目标、" + (if (c.extraPackages.isEmpty()) "该应用" else "这些应用") + "的界面文字" + (if (c.perceptionMode == PerceptionMode.TEXT_ONLY) "" else "以及需要时的完整屏幕截图（含键盘；未授权应用区域遮蔽）") +
                        (if (MemoryStore.enabled(this@ChatActivity)) "、本机记下的该应用经验和同一任务之前的运行记录" else "") +
                        "发送到：${c.aiEndpoint}", style = MaterialTheme.typography.bodyMedium)
                    Text("请确认你有权在该应用上执行。不会自动付款、转账、发送消息或授予权限。" +
                        (if (c.fullAccess) "" else (if (c.relaxed) "宽松模式已开启。" else "") + "文字输入：${c.typingPermission.title}。"),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            },
            confirmButton = { Button(onClick = { vm.answerConsent(true) }) { Text("同意并开始") } },
            dismissButton = { TextButton(onClick = { vm.answerConsent(false) }) { Text("取消") } })
    }
}

/** 应用主题：Material 3，浅色/深色两套，主色为靛蓝。 */
@Composable
fun AppTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val scheme = if (dark) darkColorScheme(primary = Color(0xFFA5A6FF), onPrimary = Color(0xFF1B1A5E), secondaryContainer = Color(0xFF2E3046),
        onSecondaryContainer = Color(0xFFE2E1FF), tertiary = Color(0xFFF2B866))
    else lightColorScheme(primary = Color(0xFF4F46E5), onPrimary = Color.White, secondaryContainer = Color(0xFFEDECFF),
        onSecondaryContainer = Color(0xFF231F70), tertiary = Color(0xFFB4690E))
    MaterialTheme(colorScheme = scheme, typography = Typography(), content = content)
}
