package com.lingshou.ai.core

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * 定时任务：按周期、按间隔，或到某个时间只跑一次，自动按目标开始一次 Agent 任务。
 * 用户创建时一次性确认外发同意（记录服务地址与时间）；开始时服务地址已变更则不运行，需重新确认。
 * 定时只决定“什么时候开始”，运行时的所有策略、底线、确认与可见的停止按钮都与手动开始完全相同。
 * 不含密钥；目标是用户自己写的文字。
 */
data class Schedule(
    val id: String, val goal: String, val targetPackage: String,
    val extraPackages: List<String> = emptyList(),
    val hour: Int, val minute: Int,
    /** 1=周一 … 7=周日；空表示每天。只用于周期。 */
    val days: Set<Int> = emptySet(),
    val fullAccess: Boolean = false,
    val enabled: Boolean = true,
    /** 创建时用户同意外发到的服务地址，以及同意时间（墙钟毫秒）。间隔任务用同意时间作为第一档的起点。 */
    val consentEndpoint: String, val consentAt: Long,
    /** 周期任务：最近一次已处理的日期（epochDay），防止同一天重复运行。 */
    val lastHandledDay: Long = -1,
    /** 周期 = 每天或每周几天的固定时刻；间隔 = 每隔一段时间；到点 = 某个日期时刻只跑一次。 */
    val kind: Kind = Kind.PERIOD,
    /** 间隔任务的间隔。 */
    val intervalMs: Long = 0,
    /** 到点任务的那一次时间（墙钟毫秒）。 */
    val onceAt: Long = 0,
    /** 间隔/到点：最近一次已处理的那一档时间，防止同一档重复运行。 */
    val lastHandledAt: Long = 0,
    /** 每档启动后的单轮执行方式；与触发周期及权限无关。 */
    val execution: TaskExecution.Draft = TaskExecution.Draft()
) {
    enum class Kind { PERIOD, INTERVAL, ONCE }
    init {
        require(TaskExecution.draft(if (execution.mode == TaskExecution.Mode.CONTINUOUS) "continuous" else "until_done",
            execution.durationMinutes?.toString().orEmpty(), execution.stopCondition).isSuccess) { "单轮执行参数不正确" }
        require(id.matches(Regex("[A-Za-z0-9_-]{1,40}"))) { "BAD_ID" }
        require(goal.isNotBlank() && goal.length <= MAX_GOAL) { "目标为空或太长" }
        require(hour in 0..23 && minute in 0..59) { "时间不正确" }
        require(days.all { it in 1..7 }) { "星期不正确" }
        require(targetPackage.matches(Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+"))) { "应用不正确" }
        require(extraPackages.size <= RunConfig.MAX_EXTRA_APPS)
        require(consentEndpoint.startsWith("https://") && consentAt > 0) { "缺少外发同意" }
        when (kind) {
            Kind.PERIOD -> require(intervalMs == 0L && onceAt == 0L) { "周期任务不能带间隔或到点时间" }
            Kind.INTERVAL -> require(intervalMs in MIN_INTERVAL_MS..MAX_INTERVAL_MS && onceAt == 0L && days.isEmpty()) { "间隔不正确" }
            Kind.ONCE -> require(onceAt > 0 && intervalMs == 0L && days.isEmpty()) { "到点时间不正确" }
        }
    }
    /** 到点时的服务地址必须与创建时同意的一致。 */
    fun consentValid(endpoint: String): Boolean = endpoint == consentEndpoint
    fun runsOn(date: LocalDate): Boolean = days.isEmpty() || date.dayOfWeek.value in days
    companion object {
        const val MAX_GOAL = 500
        const val MAX_SCHEDULES = 10
        /** 到点后手机锁屏或有任务在运行时，最多等这么久；过了就跳过这一档。 */
        const val WINDOW_MS = 2 * 60 * 60 * 1000L
        /** 等待期间的重试间隔。 */
        const val RETRY_MS = 10 * 60 * 1000L
        /** 间隔最短 15 分钟、最长 30 天，避免闹钟过密或远得没有意义。 */
        const val MIN_INTERVAL_MS = 15 * 60 * 1000L
        const val MAX_INTERVAL_MS = 30L * 24 * 60 * 60 * 1000L
    }
}

object ScheduleTimes {
    /** 这一档该记下来的标记。周期用日期，间隔和到点用那一档的墙钟时间。 */
    data class Slot(val day: Long = -1, val at: Long = 0)
    private fun at(date: LocalDate, s: Schedule, zone: ZoneId): ZonedDateTime = date.atTime(s.hour, s.minute).atZone(zone)

    /** 严格晚于 now 的下一次计划时间；停用、已执行或没有可运行的日子时为 null。 */
    fun next(s: Schedule, nowMs: Long, zone: ZoneId): Long? {
        if (!s.enabled) return null
        return when (s.kind) {
            Schedule.Kind.PERIOD -> nextPeriod(s, nowMs, zone)
            Schedule.Kind.INTERVAL -> nextInterval(s, nowMs)
            Schedule.Kind.ONCE -> s.onceAt.takeIf { s.lastHandledAt == 0L && it > nowMs }
        }
    }

    private fun nextPeriod(s: Schedule, nowMs: Long, zone: ZoneId): Long? {
        val today = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
        for (i in 0..7) {
            val d = today.plusDays(i.toLong())
            if (!s.runsOn(d) || d.toEpochDay() == s.lastHandledDay) continue
            val t = at(d, s, zone).toInstant().toEpochMilli()
            if (t > nowMs) return t
        }
        return null
    }

    /** 第一档是创建时间加上一个间隔，不在创建的当下立刻跑；错过的档不补，只认当前这一档。 */
    private fun nextInterval(s: Schedule, nowMs: Long): Long? {
        val step = s.intervalMs
        val after = maxOf(nowMs, s.lastHandledAt)
        val k = (after - s.consentAt) / step + 1
        val t = s.consentAt + k * step
        return if (t > nowMs) t else t + step
    }

    /** 若 now 落在某次计划时间之后的等待窗口内且当天还没处理，返回那一天（epochDay）；否则 null。 */
    fun dueDay(s: Schedule, nowMs: Long, zone: ZoneId): Long? {
        if (!s.enabled || s.kind != Schedule.Kind.PERIOD) return null
        val today = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
        for (d in listOf(today, today.minusDays(1))) {
            if (!s.runsOn(d) || d.toEpochDay() == s.lastHandledDay) continue
            val t = at(d, s, zone).toInstant().toEpochMilli()
            if (nowMs >= t && nowMs < t + Schedule.WINDOW_MS) return d.toEpochDay()
        }
        return null
    }

    /** 现在是否该开始这一档。周期、间隔、到点共用；没到或这一档已处理过则为 null。 */
    fun due(s: Schedule, nowMs: Long, zone: ZoneId): Slot? = when (s.kind) {
        Schedule.Kind.PERIOD -> dueDay(s, nowMs, zone)?.let { Slot(day = it) }
        Schedule.Kind.INTERVAL -> intervalSlot(s, nowMs)?.let { Slot(at = it) }
        Schedule.Kind.ONCE -> s.onceAt.takeIf { s.enabled && s.lastHandledAt == 0L && nowMs >= it && nowMs < it + Schedule.WINDOW_MS }?.let { Slot(at = it) }
    }

    private fun intervalSlot(s: Schedule, nowMs: Long): Long? {
        if (!s.enabled) return null
        val step = s.intervalMs
        if (nowMs < s.consentAt + step) return null
        val k = (nowMs - s.consentAt) / step
        if (k < 1) return null
        val slot = s.consentAt + k * step
        if (slot <= s.lastHandledAt) return null
        return slot.takeIf { nowMs >= it && nowMs < it + Schedule.WINDOW_MS }
    }

    /** 到点任务过了 2 小时等待窗口还没跑成，需要记一笔并不再响。 */
    fun expiredOnce(s: Schedule, nowMs: Long): Boolean =
        s.kind == Schedule.Kind.ONCE && s.enabled && s.lastHandledAt == 0L && nowMs >= s.onceAt + Schedule.WINDOW_MS

    /** 下一次需要唤醒的时间：最早的计划时间；有正在等待的任务时不晚于 now + RETRY_MS。 */
    fun wakeAt(list: List<Schedule>, nowMs: Long, zone: ZoneId): Long? {
        val next = list.mapNotNull { next(it, nowMs, zone) }.minOrNull()
        val waiting = list.any { due(it, nowMs, zone) != null }
        val retry = if (waiting) nowMs + Schedule.RETRY_MS else null
        val onceEnd = list.mapNotNull { s ->
            (s.onceAt + Schedule.WINDOW_MS).takeIf { expiredSoon(s, nowMs) }
        }.minOrNull()
        return listOfNotNull(next, retry, onceEnd).minOrNull()
    }

    private fun expiredSoon(s: Schedule, nowMs: Long) =
        s.kind == Schedule.Kind.ONCE && s.enabled && s.lastHandledAt == 0L && s.onceAt + Schedule.WINDOW_MS > nowMs

    /** 给用户看的说明，例如“每天 08:00”“每 30 分钟”“11月6日 09:00（到点一次）”。 */
    fun describe(s: Schedule, zone: ZoneId = ZoneId.systemDefault()): String = when (s.kind) {
        Schedule.Kind.PERIOD -> {
            val names = listOf("周一", "周二", "周三", "周四", "周五", "周六", "周日")
            val d = if (s.days.isEmpty() || s.days.size == 7) "每天" else s.days.sorted().joinToString("、") { names[it - 1] }
            "%s %02d:%02d".format(d, s.hour, s.minute)
        }
        Schedule.Kind.INTERVAL -> intervalText(s.intervalMs)
        Schedule.Kind.ONCE -> Instant.ofEpochMilli(s.onceAt).atZone(zone).let { t ->
            "%d月%d日 %02d:%02d（到点一次）".format(t.monthValue, t.dayOfMonth, t.hour, t.minute)
        }
    }

    fun intervalText(ms: Long): String {
        val minute = 60_000L; val hour = 60 * minute; val day = 24 * hour
        return when {
            ms % day == 0L -> "每 ${ms / day} 天"
            ms % hour == 0L -> "每 ${ms / hour} 小时"
            else -> "每 ${ms / minute} 分钟"
        }
    }
}
