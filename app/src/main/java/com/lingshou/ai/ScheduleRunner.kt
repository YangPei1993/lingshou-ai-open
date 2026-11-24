package com.lingshou.ai

import android.app.AlarmManager
import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import android.util.AtomicFile
import com.lingshou.ai.core.Schedule
import com.lingshou.ai.core.ScheduleTimes
import com.lingshou.ai.core.TaskExecution
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

/** 定时任务的本机存储：应用私有目录里的 JSON；不含密钥。 */
object ScheduleStore {
    private val lock = Any()
    @Volatile var version = 0; private set
    private fun file(ctx: Context) = AtomicFile(File(ctx.filesDir, "schedules.json"))

    fun list(ctx: Context): List<Schedule> = synchronized(lock) {
        runCatching {
            val arr = JSONArray(String(file(ctx).readFully(), Charsets.UTF_8))
            (0 until arr.length()).mapNotNull { i -> runCatching { decode(arr.getJSONObject(i)) }.getOrNull() }
        }.getOrDefault(emptyList())
    }
    fun get(ctx: Context, id: String): Schedule? = list(ctx).firstOrNull { it.id == id }
    fun put(ctx: Context, s: Schedule) = synchronized(lock) {
        val all = list(ctx).filter { it.id != s.id }
        check(all.size < Schedule.MAX_SCHEDULES) { "最多 ${Schedule.MAX_SCHEDULES} 个定时任务" }
        write(ctx, all + s)
    }
    fun update(ctx: Context, id: String, change: (Schedule) -> Schedule): Schedule = synchronized(lock) {
        val all = list(ctx)
        val current = all.firstOrNull { it.id == id } ?: error("定时任务已删除")
        val updated = change(current)
        check(updated.id == id)
        write(ctx, all.map { if (it.id == id) updated else it })
        updated
    }
    fun delete(ctx: Context, id: String) = synchronized(lock) { write(ctx, list(ctx).filter { it.id != id }) }

    private fun decode(o: JSONObject) = Schedule(o.getString("id"), o.getString("goal"), o.getString("target"),
        o.optJSONArray("extra")?.let { a -> (0 until a.length()).map { a.getString(it) } } ?: emptyList(),
        o.getInt("hour"), o.getInt("minute"),
        o.optJSONArray("days")?.let { a -> (0 until a.length()).map { a.getInt(it) }.toSet() } ?: emptySet(),
        o.optBoolean("fullAccess"), o.optBoolean("enabled", true), o.getString("consentEndpoint"), o.getLong("consentAt"), o.optLong("lastHandledDay", -1),
        runCatching { Schedule.Kind.valueOf(o.optString("kind", "PERIOD")) }.getOrDefault(Schedule.Kind.PERIOD),
        o.optLong("intervalMs"), o.optLong("onceAt"), o.optLong("lastHandledAt"),
        TaskExecution.draft(o.optString("execution_mode"), o.optString("duration_minutes"), o.optString("stop_condition")).getOrThrow())
    private fun write(ctx: Context, list: List<Schedule>) {
        val arr = JSONArray()
        list.forEach { s -> arr.put(JSONObject().put("id", s.id).put("goal", s.goal).put("target", s.targetPackage)
            .put("extra", JSONArray(s.extraPackages)).put("hour", s.hour).put("minute", s.minute).put("days", JSONArray(s.days.sorted()))
            .put("fullAccess", s.fullAccess).put("enabled", s.enabled).put("consentEndpoint", s.consentEndpoint)
            .put("consentAt", s.consentAt).put("lastHandledDay", s.lastHandledDay).put("kind", s.kind.name)
            .put("intervalMs", s.intervalMs).put("onceAt", s.onceAt).put("lastHandledAt", s.lastHandledAt)
            .put("execution_mode", if (s.execution.mode == TaskExecution.Mode.CONTINUOUS) "continuous" else "until_done")
            .put("duration_minutes", s.execution.durationMinutes).put("stop_condition", s.execution.stopCondition)) }
        val f = file(ctx)
        val out = f.startWrite()
        try { out.write(arr.toString().toByteArray(Charsets.UTF_8)); f.finishWrite(out) } catch (e: Exception) { f.failWrite(out); throw e }
        version++
    }
}

/** 系统闹钟到点时由它转交给 ScheduleRunner；不导出。 */
class ScheduleReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        runCatching { ScheduleRunner.fire(context.applicationContext) }
    }
}

/**
 * 定时任务调度：用系统闹钟在下一次计划时间唤醒；到点后满足条件就由无障碍服务把会话页带到前台开始任务
 * （与手动开始相同的流程和可见停止按钮）。手机锁屏、有任务在运行时等待并每 10 分钟重试，最多 2 小时；
 * 无障碍未开启、模型服务变更、模型未启用时不运行并发通知说明。
 */
object ScheduleRunner {
    const val EXTRA_LAUNCH_TOKEN = "scheduleLaunchToken"
    private const val CHANNEL = "schedule"
    private val zone: ZoneId get() = ZoneId.systemDefault()
    data class Launch(val schedule: Schedule, val manual: Boolean)
    private data class Pending(val token: String, val launch: Launch, val expires: Long)
    private var pending: Pending? = null

    @Synchronized fun reschedule(ctx: Context) {
        val alarm = ctx.getSystemService(AlarmManager::class.java) ?: return
        val pi = PendingIntent.getBroadcast(ctx, 7, Intent(ctx, ScheduleReceiver::class.java), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        alarm.cancel(pi)
        val at = ScheduleTimes.wakeAt(ScheduleStore.list(ctx), System.currentTimeMillis(), zone) ?: return
        // 有精确闹钟权限时准点；否则用省电友好的闹钟，系统可能推迟几分钟。
        if (Build.VERSION.SDK_INT < 31 || alarm.canScheduleExactAlarms()) alarm.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
        else alarm.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
    }

    @Synchronized fun setPaused(ctx: Context, id: String, paused: Boolean) {
        ScheduleStore.update(ctx, id) { current ->
            val enabled = current.copy(enabled = true)
            val now = System.currentTimeMillis()
            val slot = ScheduleTimes.due(enabled, now, zone)
            val updated = when {
                slot != null -> handled(enabled, slot)
                ScheduleTimes.expiredOnce(enabled, now) -> enabled.copy(lastHandledAt = enabled.onceAt)
                else -> enabled
            }
            updated.copy(enabled = !paused)
        }
        if (paused) ctx.getSystemService(NotificationManager::class.java)?.cancel(notificationId(id))
        reschedule(ctx)
    }

    /** 主动启动一次，不写入自动调度的已处理档位。 */
    @Synchronized fun runNow(activity: SettingsActivity, expected: Schedule) {
        val current = ScheduleStore.get(activity, expected.id) ?: error("定时任务已删除")
        check(current == expected) { "定时任务已更新，请重新打开后再执行" }
        val config = AppConfig.load(activity)
        check(config.aiEnabled) { "模型未启用" }
        check(current.consentValid(config.aiEndpoint)) { "模型服务地址已变更，请编辑任务并重新确认" }
        check(Readiness.ready(activity)) { "请先完成无障碍、通知和模型设置" }
        check(activity.packageManager.getLaunchIntentForPackage(current.targetPackage) != null) { "目标应用无法打开" }
        check(!locked(activity)) { "请在手机亮屏解锁后执行" }
        check(!busy()) { "已有任务正在启动或运行" }
        openChat(activity, Launch(current, manual = true))
    }

    /** 会话页回到前台后消费一次；外部传入任务 ID 无法启动任务。 */
    @Synchronized fun takeLaunch(ctx: Context, token: String): Launch? {
        val request = pending?.takeIf { it.token == token } ?: return null
        pending = null
        if (SystemClock.elapsedRealtime() >= request.expires) return null
        val launch = request.launch
        val current = ScheduleStore.get(ctx, launch.schedule.id) ?: return null
        check(current == launch.schedule && (launch.manual || current.enabled)) { "任务已修改或暂停，请重新打开任务" }
        check(!locked(ctx)) { "请在手机亮屏解锁后执行" }
        return launch
    }

    private fun busy() = RunService.active || RunService.instance != null ||
        pending?.let { SystemClock.elapsedRealtime() < it.expires } == true

    private fun openChat(ctx: Context, launch: Launch) {
        val token = UUID.randomUUID().toString()
        val intent = Intent(ctx, ChatActivity::class.java).putExtra(EXTRA_LAUNCH_TOKEN, token)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        pending = Pending(token, launch, SystemClock.elapsedRealtime() + 15_000L)
        try { ctx.startActivity(intent) } catch (e: Exception) { pending = null; throw e }
    }

    private fun handled(s: Schedule, slot: ScheduleTimes.Slot) = when (s.kind) {
        Schedule.Kind.PERIOD -> s.copy(lastHandledDay = slot.day)
        Schedule.Kind.INTERVAL, Schedule.Kind.ONCE -> s.copy(lastHandledAt = slot.at)
    }

    /** 闹钟、解锁、无障碍服务连上时调用：处理到点的任务（一次最多开始一个），然后安排下一次唤醒。 */
    @Synchronized fun fire(ctx: Context) {
        try {
            val now = System.currentTimeMillis()
            for (s in ScheduleStore.list(ctx)) {
                if (!ScheduleTimes.expiredOnce(s, now)) continue
                ScheduleStore.update(ctx, s.id) { it.copy(lastHandledAt = s.onceAt) }
                notify(ctx, s, "定时任务 · " + s.goal.lines().first().take(30), "已过等待时间，这一次没有运行")
            }
            for (s in ScheduleStore.list(ctx)) {
                val slot = ScheduleTimes.due(s, now, zone) ?: continue
                if (attempt(ctx, s, slot)) break
            }
        } finally { runCatching { reschedule(ctx) } }
    }

    /** @return true 表示已开始一个任务（本轮不再处理其他到点任务）。 */
    private fun attempt(ctx: Context, s: Schedule, slot: ScheduleTimes.Slot): Boolean {
        fun markHandled() = ScheduleStore.update(ctx, s.id) { handled(it, slot) }
        val title = "定时任务 · " + s.goal.lines().first().take(30)
        val config = AppConfig.load(ctx)
        when {
            !config.aiEnabled -> { markHandled(); notify(ctx, s, title, "模型未启用，本次没有运行"); return false }
            !s.consentValid(config.aiEndpoint) -> { markHandled(); notify(ctx, s, title, "模型服务地址已变更，需要在「设置 → 定时任务」里重新确认后才会运行"); return false }
            ctx.packageManager.getLaunchIntentForPackage(s.targetPackage) == null -> { markHandled(); notify(ctx, s, title, "目标应用已卸载或无法打开，本次没有运行"); return false }
            ExplorerService.instance == null -> { markHandled(); notify(ctx, s, title, "无障碍服务未开启，本次没有运行"); return false }
            busy() -> { notify(ctx, s, title, "已有任务在运行，稍后再试（最多等 2 小时）"); return false }
            locked(ctx) -> { notify(ctx, s, title, "时间到了，解锁手机后自动开始（最多等 2 小时）"); return false }
        }
        val updated = markHandled()
        // 无障碍服务可以从后台打开界面；会话页在前台启动任务，与手动开始一致。
        val started = runCatching { openChat(ExplorerService.instance ?: ctx, Launch(updated, manual = false)) }.isSuccess
        if (!started) notify(ctx, s, title, "无法打开会话页，本次没有运行")
        else ctx.getSystemService(NotificationManager::class.java)?.cancel(notificationId(s.id))
        return started
    }

    private fun locked(ctx: Context): Boolean {
        val power = ctx.getSystemService(PowerManager::class.java)
        val keyguard = ctx.getSystemService(KeyguardManager::class.java)
        return power?.isInteractive != true || keyguard?.isKeyguardLocked == true
    }

    private fun notificationId(id: String) = 5000 + (id.hashCode() and 0x3ff)
    private fun notify(ctx: Context, s: Schedule, title: String, text: String) {
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "定时任务", NotificationManager.IMPORTANCE_DEFAULT))
        val open = PendingIntent.getActivity(ctx, 8, Intent(ctx, SettingsActivity::class.java).putExtra(SettingsActivity.EXTRA_PAGE, "schedule"),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        runCatching {
            nm.notify(notificationId(s.id), Notification.Builder(ctx, CHANNEL).setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
                .setContentTitle(title).setContentText(text).setStyle(Notification.BigTextStyle().bigText(text))
                .setVisibility(Notification.VISIBILITY_PRIVATE).setContentIntent(open).setAutoCancel(true).build())
        }
    }

    /** 下一次运行时间的说明（设置页显示）。 */
    fun nextText(s: Schedule): String {
        if (!s.enabled) return "已暂停"
        if (s.kind == Schedule.Kind.ONCE && s.lastHandledAt > 0) return "已结束"
        val now = System.currentTimeMillis()
        if (ScheduleTimes.due(s, now, zone) != null) return "条件满足后开始（最多再等 2 小时）"
        return ScheduleTimes.next(s, now, zone)?.let {
            val t = Instant.ofEpochMilli(it).atZone(zone)
            "下次 %d月%d日 %02d:%02d".format(t.monthValue, t.dayOfMonth, t.hour, t.minute)
        } ?: "已结束"
    }
}
