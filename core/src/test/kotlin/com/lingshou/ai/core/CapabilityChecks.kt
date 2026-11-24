package com.lingshou.ai.core

fun capabilityChecks(case: (String, () -> Unit) -> Unit) {
    case("capabilities: read tools run automatically, anything that changes things needs confirmation") {
        val all = Capabilities.builtins
        check(all.filter { !it.needsConfirm }.map { it.name }.toSet() == setOf(Capabilities.LIST, Capabilities.CLARIFY_EXECUTION, Capabilities.LIST_SCHEDULES, Capabilities.SEARCH_MEMORY, Capabilities.SEARCH_KNOWLEDGE, Capabilities.LOAD_SKILL))
        check(all.first { it.name == Capabilities.CREATE_SKILL }.needsConfirm)
        check(all.first { it.name == Capabilities.ADD_KNOWLEDGE }.needsConfirm)
        check(all.first { it.name == Capabilities.RUN_TASK }.needsConfirm && all.first { it.name == Capabilities.CREATE_SCHEDULE }.needsConfirm)
        // 不存在改权限、开完全放开、加白名单、加外部服务这类能力。
        check(all.none { c -> listOf("permission", "full", "allow", "grant", "mcp", "install").any { c.name.contains(it) } })
    }
    case("users can switch capabilities off, but the capability list itself stays") {
        val caps = Capabilities.enabled(setOf(Capabilities.CREATE_SCHEDULE, Capabilities.LIST))
        check(caps.none { it.name == Capabilities.CREATE_SCHEDULE } && caps.any { it.name == Capabilities.LIST })
        check(Capabilities.find(Capabilities.CREATE_SCHEDULE, setOf(Capabilities.CREATE_SCHEDULE)) == null)
        val prompt = Capabilities.systemPrompt(caps, "2026-11-05")
        check(!prompt.contains(Capabilities.CREATE_SCHEDULE) && prompt.contains("cannot change permissions") && prompt.contains("user confirms"))
    }
    case("the assistant has a general method for long-running goals instead of refusing them") {
        val prompt = Capabilities.systemPrompt(Capabilities.enabled(emptySet()), "2026-11-05")
        check(prompt.contains("LONG-RUNNING GOALS") && prompt.contains("task journal") && prompt.contains("self-contained"))
        check(prompt.contains("cannot guarantee numbers") && prompt.contains("Never plan fake engagement"))
        check(prompt.contains("only the user can turn on") && prompt.contains("cannot change permissions"))
        check(Capabilities.builtins.first { it.name == Capabilities.CREATE_SCHEDULE }.description.contains("task journal"))
    }
    case("full access is one switch: with it every assistant tool runs on its own, without it they wait for confirmation") {
        val caps = Capabilities.enabled(emptySet())
        val std = Capabilities.systemPrompt(caps, "2026-11-05")
        check(std.contains("user confirms") && !std.contains("FULL ACCESS is on") && std.contains("single permission switch"))
        val full = Capabilities.systemPrompt(caps, "2026-11-05", fullAccess = true)
        check(full.contains("FULL ACCESS is on") && !full.contains("user confirms") && full.contains("money-out controls need the user's tap"))
        check(full.contains("cannot change permissions")) // 助手自己仍然不能开关权限
    }
    case("each turn carries the current permission and schedules, and the assistant is told to act instead of waiting") {
        val on = Capabilities.deviceState(true, listOf("每天 20:00 小红书：按计划发一篇笔记"))
        check(on.contains("FULL ACCESS ON") && on.contains("overrides anything said earlier") && on.contains("20:00 小红书"))
        check(Capabilities.deviceState(false, emptyList()).let { it.contains("standard") && it.contains("Schedules: none") })
        val p = Capabilities.systemPrompt(Capabilities.enabled(emptySet()), "2026-11-05", fullAccess = true)
        check(p.contains("Act, don't stall") && p.contains("继续") && p.contains("device state block"))
    }
    case("answers that hand the decision back to the user are recognised") {
        check(Capabilities.asksUser("想现在先试发一条看看效果，跟我说一声，我立刻跑一次。"))
        check(Capabilities.asksUser("要现在发第一篇吗？"))
        check(Capabilities.asksUser("你回一句「人设没问题」，我就继续。"))
        check(!Capabilities.asksUser("已发布第一篇《请假话术》，20:00 起每天自动发。"))
        check(!Capabilities.asksUser(""))
    }
    case("schedule drafts from the assistant are validated") {
        val d = Capabilities.scheduleDraft("打开地铁跑酷，领取今日礼品", "8:05", "").getOrThrow()
        check(d.hour == 8 && d.minute == 5 && d.days.isEmpty())
        check(Capabilities.scheduleDraft("x 应用签到", "21：30", "6,7").getOrThrow().days == setOf(6, 7))
        check(Capabilities.scheduleDraft("x", "08:00", "1,2,3,4,5,6,7").getOrThrow().days.isEmpty())
        for ((t, days) in listOf("25:00" to "", "8点" to "", "08:00" to "8", "08:00" to "周一"))
            check(Capabilities.scheduleDraft("签到", t, days).isFailure) { "$t $days" }
        check(Capabilities.scheduleDraft(" ", "08:00", "").isFailure)
        val every = Capabilities.scheduleDraft("打开地铁跑酷领取礼品", "", "", "interval", "2", "hour").getOrThrow()
        check(every.kind == Schedule.Kind.INTERVAL && every.intervalMs == 2 * 3_600_000L)
        check(Capabilities.scheduleDraft("打开地铁跑酷领取礼品", "", "", "interval", "5", "minute").isFailure)
        val zone = java.time.ZoneId.of("Asia/Shanghai")
        val once = Capabilities.scheduleDraft("打开地铁跑酷领取礼品", "09:30", "", "once", date = "2026-11-06", zone = zone,
            nowMs = java.time.LocalDateTime.of(2026, 11, 5, 12, 0).atZone(zone).toInstant().toEpochMilli()).getOrThrow()
        check(once.kind == Schedule.Kind.ONCE && once.onceAt > 0)
        check(Capabilities.scheduleDraft("打开地铁跑酷领取礼品", "09:30", "", "once", date = "2020-01-01", zone = zone).isFailure)
    }
    case("memory search finds lessons across apps by keyword") {
        val m = ExperienceMemory()
        m.add("com.xingin.xhs", ExperienceMemory.Kind.TIP, "发布入口在底部中间的加号", 1, "发布笔记")
        m.add("com.kiloo.subwaysurf.gw", ExperienceMemory.Kind.TIP, "签到礼物在主界面左侧", 1, "领取礼品")
        check(m.search("签到").single().app == "com.kiloo.subwaysurf.gw")
        check(m.search("发布笔记").single().app == "com.xingin.xhs")
        check(m.search("天气").isEmpty() && m.search("").isEmpty())
    }
}
