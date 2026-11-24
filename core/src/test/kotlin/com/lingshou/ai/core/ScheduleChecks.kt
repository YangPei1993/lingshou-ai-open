package com.lingshou.ai.core

import java.time.LocalDateTime
import java.time.ZoneId

fun scheduleChecks(case: (String, () -> Unit) -> Unit) {
    val zone = ZoneId.of("Asia/Shanghai")
    fun ms(y: Int, mo: Int, d: Int, h: Int, mi: Int) = LocalDateTime.of(y, mo, d, h, mi).atZone(zone).toInstant().toEpochMilli()
    val base = Schedule("s1", "打开地铁跑酷领取今日礼品", "com.kiloo.subwaysurf.gw", hour = 8, minute = 0,
        consentEndpoint = "https://api.deepseek.com/chat/completions", consentAt = 1)

    case("daily schedule fires at the set time and not twice the same day") {
        // 2026-11-05 是周四。
        check(ScheduleTimes.next(base, ms(2026, 11, 5, 7, 0), zone) == ms(2026, 11, 5, 8, 0))
        check(ScheduleTimes.next(base, ms(2026, 11, 5, 9, 0), zone) == ms(2026, 11, 6, 8, 0))
        check(ScheduleTimes.dueDay(base, ms(2026, 11, 5, 8, 3), zone) != null)
        val handled = base.copy(lastHandledDay = ScheduleTimes.dueDay(base, ms(2026, 11, 5, 8, 3), zone)!!)
        check(ScheduleTimes.dueDay(handled, ms(2026, 11, 5, 8, 30), zone) == null)
        check(ScheduleTimes.next(handled, ms(2026, 11, 5, 7, 59), zone) == ms(2026, 11, 6, 8, 0))
    }
    case("a locked phone waits at most two hours, then the day is skipped") {
        check(ScheduleTimes.dueDay(base, ms(2026, 11, 5, 9, 59), zone) != null)
        check(ScheduleTimes.dueDay(base, ms(2026, 11, 5, 10, 0), zone) == null)
        check(ScheduleTimes.dueDay(base, ms(2026, 11, 5, 7, 59), zone) == null)
        // 等待中每 10 分钟重试，不晚于下一次计划时间。
        val now = ms(2026, 11, 5, 8, 5)
        check(ScheduleTimes.wakeAt(listOf(base), now, zone) == now + Schedule.RETRY_MS)
        check(ScheduleTimes.wakeAt(listOf(base), ms(2026, 11, 5, 11, 0), zone) == ms(2026, 11, 6, 8, 0))
        // 23:30 的任务在次日 00:30 仍在窗口内。
        val late = base.copy(hour = 23, minute = 30)
        check(ScheduleTimes.dueDay(late, ms(2026, 11, 6, 0, 30), zone) == java.time.LocalDate.of(2026, 11, 5).toEpochDay())
    }
    case("weekday schedules skip other days; disabled schedules never wake") {
        val weekend = base.copy(days = setOf(6, 7))
        check(ScheduleTimes.next(weekend, ms(2026, 11, 5, 7, 0), zone) == ms(2026, 11, 7, 8, 0))
        check(ScheduleTimes.dueDay(weekend, ms(2026, 11, 5, 8, 1), zone) == null)
        check(ScheduleTimes.describe(weekend) == "周六、周日 08:00" && ScheduleTimes.describe(base) == "每天 08:00")
        check(ScheduleTimes.next(base.copy(enabled = false), 0, zone) == null && ScheduleTimes.wakeAt(listOf(base.copy(enabled = false)), 0, zone) == null)
    }
    case("interval starts one step after creation and does not replay missed slots") {
        val anchor = ms(2026, 11, 5, 8, 0)
        val every = base.copy(hour = 0, minute = 0, kind = Schedule.Kind.INTERVAL, intervalMs = 30 * 60 * 1000L, consentAt = anchor)
        check(ScheduleTimes.next(every, anchor, zone) == ms(2026, 11, 5, 8, 30))
        check(ScheduleTimes.due(every, ms(2026, 11, 5, 8, 29), zone) == null)
        check(ScheduleTimes.due(every, ms(2026, 11, 5, 8, 30), zone)?.at == ms(2026, 11, 5, 8, 30))
        val handled = every.copy(lastHandledAt = ms(2026, 11, 5, 8, 30))
        check(ScheduleTimes.due(handled, ms(2026, 11, 5, 8, 40), zone) == null)
        check(ScheduleTimes.next(handled, ms(2026, 11, 5, 8, 40), zone) == ms(2026, 11, 5, 9, 0))
        // 锁定很久之后只认当前这一档，不把中间错过的档补跑一遍。
        check(ScheduleTimes.due(every, ms(2026, 11, 5, 10, 29), zone)?.at == ms(2026, 11, 5, 10, 0))
        check(ScheduleTimes.describe(every) == "每 30 分钟")
        check(runCatching { every.copy(intervalMs = 5 * 60 * 1000L) }.isFailure)
    }
    case("a one-shot time runs inside the two-hour window and then stops") {
        val at = ms(2026, 11, 5, 21, 0)
        val once = base.copy(kind = Schedule.Kind.ONCE, onceAt = at)
        check(ScheduleTimes.next(once, ms(2026, 11, 5, 20, 0), zone) == at)
        check(ScheduleTimes.due(once, ms(2026, 11, 5, 21, 5), zone)?.at == at)
        check(ScheduleTimes.due(once, ms(2026, 11, 5, 23, 0), zone) == null)
        check(ScheduleTimes.expiredOnce(once, ms(2026, 11, 5, 23, 0)))
        val done = once.copy(lastHandledAt = at)
        check(ScheduleTimes.next(done, ms(2026, 11, 5, 21, 5), zone) == null && !ScheduleTimes.expiredOnce(done, ms(2026, 11, 5, 23, 0)))
        check(ScheduleTimes.describe(once, zone) == "11月5日 21:00（到点一次）")
    }
    case("schedules need a recorded consent for the same endpoint and valid fields") {
        check(base.consentValid("https://api.deepseek.com/chat/completions") && !base.consentValid("https://other.example/v1/chat/completions"))
        for (bad in listOf<() -> Schedule>({ base.copy(consentEndpoint = "http://x.example") }, { base.copy(consentAt = 0) },
            { base.copy(hour = 24) }, { base.copy(days = setOf(0)) }, { base.copy(goal = " ") }, { base.copy(targetPackage = "bad") }))
            check(runCatching { bad() }.isFailure)
    }
}
