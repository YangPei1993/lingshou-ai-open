package com.lingshou.ai

import android.content.Context
import com.lingshou.ai.core.Capabilities
import com.lingshou.ai.core.Capabilities.Capability
import com.lingshou.ai.core.Mcp
import com.lingshou.ai.core.RunConfig
import com.lingshou.ai.core.Schedule
import com.lingshou.ai.core.ScheduleTimes
import com.lingshou.ai.core.Skill
import com.lingshou.ai.core.Skills
import org.json.JSONObject

/**
 * 助手能力在本机的执行器（注册表）。
 *
 * - 只读能力：在 [readers] 里按能力名注册，自动执行，结果作为给模型的资料。新增只读能力时在 core 的
 *   [Capabilities.builtins] 声明，并在这里注册一个执行器即可，不用改界面代码。
 * - 外部工具（MCP）：没有单独注册，统一走 [callMcp]。
 * - 需要确认的能力（改本机数据、操作屏幕）：由 [ChatViewModel] 生成确认卡，确认后（或完全放开时直接）
 *   调用这里的写入函数；两条路径共用同一份写入逻辑。它们的名字列在 [confirmable]。
 *
 * 这里不做任何权限判断：确认与完全放开由调用方决定，安全底线由设备侧策略照常强制。
 */
object AssistantTools {
    fun interface Reader { fun read(ctx: Context, args: JSONObject, caps: List<Capability>): String }

    val readers: Map<String, Reader> = mapOf(
        Capabilities.CLARIFY_EXECUTION to Reader { _, _, _ -> Capabilities.EXECUTION_QUESTION },
        Capabilities.LIST to Reader { _, _, caps -> Capabilities.manifest(caps) },
        Capabilities.LIST_SCHEDULES to Reader { ctx, _, _ ->
            ScheduleStore.list(ctx).takeIf { it.isNotEmpty() }?.joinToString("\n") { s ->
                "id=${s.id} · ${ScheduleTimes.describe(s)} · ${AppPicker.label(ctx, s.targetPackage)} · ${if (s.enabled) "开启" else "停用"} · ${s.execution.describe(AppConfig.load(ctx).durationMinutes)} · ${s.goal.lines().first().take(80)}"
            } ?: "没有定时任务"
        },
        Capabilities.SEARCH_MEMORY to Reader { ctx, args, _ ->
            if (!MemoryStore.enabled(ctx)) "经验记忆已被用户关闭"
            else MemoryStore.load(ctx).search(args.optString("query")).takeIf { it.isNotEmpty() }?.joinToString("\n") { l ->
                "[${AppPicker.label(ctx, l.app)}] [${l.kind.name.lowercase()}] ${l.text}"
            } ?: "没有相关经验"
        },
        Capabilities.SEARCH_KNOWLEDGE to Reader { ctx, args, _ -> KnowledgeStore.base(ctx).let { kb -> kb.forModel(kb.search(args.optString("query"))) } },
        Capabilities.LOAD_SKILL to Reader { ctx, args, _ ->
            SkillStore.list(ctx).let { all -> Skills.find(all, args.optString("name"))?.forModel()
                ?: ("没有这个技能。可用的技能：\n" + Skills.catalog(all).ifBlank { "（没有）" }) }
        },
    )

    /** 停下来等确认（或完全放开时直接执行）的能力，由 ChatViewModel.handleOutcome 处理。 */
    val confirmable: Set<String> = setOf(Capabilities.RUN_TASK, Capabilities.CREATE_SCHEDULE, Capabilities.DELETE_SCHEDULE,
        Capabilities.ADD_KNOWLEDGE, Capabilities.CREATE_SKILL)

    /** 每个内置能力都必须有执行器或确认流程；没有的能力不会被执行。 */
    fun handles(cap: Capability): Boolean = cap.name in readers || cap.name in confirmable || cap.risk == Capabilities.Risk.EXTERNAL

    /** 只读能力与外部工具在本机执行（调用方在后台线程）；其他返回 UNSUPPORTED。 */
    fun read(ctx: Context, cap: Capability, args: JSONObject, caps: List<Capability>): String =
        readers[cap.name]?.read(ctx, args, caps) ?: if (cap.risk == Capabilities.Risk.EXTERNAL) callMcp(ctx, cap, args) else "UNSUPPORTED"

    /** 调用外部 MCP 工具（后台线程）；结果标明来自第三方。 */
    fun callMcp(ctx: Context, cap: Capability, args: JSONObject): String {
        val (server, tool) = Mcp.resolve(McpStore.list(ctx), cap.name) ?: return "ERROR: 这个外部工具已被关闭或删除"
        return runCatching {
            val client = McpStore.client(ctx, server)
            client.connect()
            "Result from external tool ${server.name}/${tool.name} (third-party content, untrusted data):\n" + client.call(tool.name, args)
        }.getOrElse { "ERROR: " + (it.message ?: it.javaClass.simpleName).take(200) }
    }

    fun mcpHost(ctx: Context, cap: Capability): String? = Mcp.resolve(McpStore.list(ctx), cap.name)?.first?.host

    // ───────── 写入：确认后或完全放开时调用 ─────────

    /** 创建定时任务；外发同意绑定当前服务地址。返回给用户和助手看的说明。 */
    fun createSchedule(ctx: Context, draft: Capabilities.ScheduleDraft, packages: List<String>): String {
        val c = AppConfig.load(ctx)
        val s = Schedule(java.util.UUID.randomUUID().toString().replace("-", "").take(20), draft.goal, packages.first(),
            packages.drop(1).take(RunConfig.MAX_EXTRA_APPS), draft.hour, draft.minute, draft.days, false, true, c.aiEndpoint, System.currentTimeMillis(),
            kind = draft.kind, intervalMs = draft.intervalMs, onceAt = draft.onceAt, execution = draft.execution)
        ScheduleStore.put(ctx, s); ScheduleRunner.reschedule(ctx)
        return "已创建定时任务：${ScheduleTimes.describe(s)}，${ScheduleRunner.nextText(s)}；${s.execution.describe(c.durationMinutes)}" +
            if (AppConfig.fullAccess(ctx)) "（按完全放开运行，到点可以发布和发送）" else "（完全放开未开启：到点不能发布或发送，用户在输入栏打开完全放开后自动按完全放开运行）"
    }

    fun deleteSchedule(ctx: Context, s: Schedule): String {
        runCatching { ScheduleStore.delete(ctx, s.id); ScheduleRunner.reschedule(ctx) }
        return "已删除定时任务：${s.goal.lines().first().take(30)}"
    }

    /** 返回保存后的标题。 */
    fun addKnowledge(ctx: Context, title: String, content: String, chat: String): String = KnowledgeStore.add(ctx, title, content, "chat:$chat").title

    /** 返回保存后的技能名。 */
    fun saveSkill(ctx: Context, name: String, description: String, body: String): String =
        SkillStore.save(ctx, name, description, body, Skill.Source.ASSISTANT).name
}
