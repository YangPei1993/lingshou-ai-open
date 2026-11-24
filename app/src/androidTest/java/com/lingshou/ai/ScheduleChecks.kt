package com.lingshou.ai

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import com.lingshou.ai.core.Schedule
import java.io.File
import java.time.LocalDate
import java.time.LocalTime

/** 定时任务存储与调度的设备检查：不开始真实任务；测试前后恢复设备上原有的定时任务。 */
@RunWith(AndroidJUnit4::class)
class ScheduleChecks {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val ctx get() = instrumentation.targetContext
    private fun withBackup(block: () -> Unit) {
        val f = File(ctx.filesDir, "schedules.json")
        val saved = if (f.exists()) f.readBytes() else null
        try { f.delete(); block() } finally { if (saved != null) f.writeBytes(saved) else f.delete(); runCatching { ScheduleRunner.reschedule(ctx) } }
    }
    private fun schedule(id: String, endpoint: String, minutesAgo: Long = 1) = LocalTime.now().minusMinutes(minutesAgo).let {
        Schedule(id, "打开测试应用查看版本号", "com.android.settings", hour = it.hour, minute = it.minute,
            consentEndpoint = endpoint, consentAt = System.currentTimeMillis())
    }

    @Test fun testStoreRoundTripAndBound() = withBackup {
        val s = schedule("a1", "https://api.example.com/v1/chat/completions").copy(days = setOf(1, 3), fullAccess = true, extraPackages = listOf("com.android.chrome"),
            execution = com.lingshou.ai.core.TaskExecution.draft("continuous", "30", "看到结束标志").getOrThrow())
        ScheduleStore.put(ctx, s)
        assertEquals(s, ScheduleStore.get(ctx, "a1"))
        ScheduleStore.put(ctx, s.copy(enabled = false)); assertEquals(1, ScheduleStore.list(ctx).size); assertFalse(ScheduleStore.get(ctx, "a1")!!.enabled)
        for (i in 2..Schedule.MAX_SCHEDULES) ScheduleStore.put(ctx, s.copy(id = "a$i"))
        try { ScheduleStore.put(ctx, s.copy(id = "over")); fail("超过上限必须拒绝") } catch (_: IllegalStateException) {}
        ScheduleStore.delete(ctx, "a1"); assertNull(ScheduleStore.get(ctx, "a1"))
    }

    @Test fun testLegacyScheduleDefaultsToFiniteRuns() = withBackup {
        val s = schedule("legacy", "https://api.example.com/v1/chat/completions")
        ScheduleStore.put(ctx, s)
        val file = File(ctx.filesDir, "schedules.json")
        val data = org.json.JSONArray(file.readText())
        val row = data.getJSONObject(0)
        listOf("execution_mode", "duration_minutes", "stop_condition").forEach { row.remove(it) }
        file.writeText(data.toString())
        assertEquals(com.lingshou.ai.core.TaskExecution.Draft(), ScheduleStore.get(ctx, s.id)!!.execution)
    }

    @Test fun testChangedEndpointIsHandledWithoutRunning() = withBackup {
        // 服务地址与创建时同意的不同：不运行，当天记为已处理，不会反复尝试。
        if (LocalTime.now().isBefore(LocalTime.of(0, 5))) return@withBackup // 跨午夜时跳过，避免日期判断不稳定
        ScheduleStore.put(ctx, schedule("e1", "https://changed.example.com/v1/chat/completions"))
        ScheduleRunner.fire(ctx)
        assertFalse(RunService.active)
        assertEquals(LocalDate.now().toEpochDay(), ScheduleStore.get(ctx, "e1")!!.lastHandledDay)
    }

    @Test fun testPausedOnceIsSkippedOnResumeAndCannotLaunchFromAnId() = withBackup {
        val s = schedule("paused", "https://example.com/v1/chat/completions").copy(
            enabled = false, kind = Schedule.Kind.ONCE, onceAt = System.currentTimeMillis() - 60_000)
        ScheduleStore.put(ctx, s)
        ScheduleRunner.fire(ctx)
        assertEquals(s, ScheduleStore.get(ctx, s.id))
        assertNull(ScheduleRunner.takeLaunch(ctx, s.id))
        ScheduleRunner.setPaused(ctx, s.id, paused = false)
        assertEquals(s.copy(enabled = true, lastHandledAt = s.onceAt), ScheduleStore.get(ctx, s.id))
        assertFalse(RunService.active)
    }
}
