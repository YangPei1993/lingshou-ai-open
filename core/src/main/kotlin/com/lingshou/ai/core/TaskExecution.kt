package com.lingshou.ai.core

/** 单轮的执行方式；定时只决定何时启动，不能替代连续观察，也不增加权限。 */
object TaskExecution {
    enum class Mode(val title: String) { UNTIL_DONE("完成即停"), CONTINUOUS("持续盯屏") }
    data class Draft(val mode: Mode = Mode.UNTIL_DONE, val durationMinutes: Int? = null, val stopCondition: String = "") {
        fun apply(config: RunConfig): RunConfig = config.copy(executionMode = mode,
            durationMinutes = durationMinutes ?: config.durationMinutes, stopCondition = stopCondition)
        fun describe(defaultMinutes: Int): String = "${mode.title}，本轮最多 ${durationMinutes ?: defaultMinutes} 分钟" +
            if (stopCondition.isBlank()) "" else "；停止条件：$stopCondition"
    }

    fun draft(mode: String = "", minutes: String = "", stopCondition: String = ""): Result<Draft> = runCatching {
        val m = when (mode.trim()) {
            "", "until_done" -> Mode.UNTIL_DONE
            "continuous" -> Mode.CONTINUOUS
            else -> error("执行方式应为 until_done 或 continuous")
        }
        val duration = minutes.takeIf { it.isNotBlank() }?.let {
            val n = it.toIntOrNull() ?: error("单轮时长应为整数分钟")
            require(n in 1..1440) { "单轮时长需在 1–1440 分钟之间" }; n
        }
        val stop = stopCondition.trim()
        require(stop.length <= MAX_STOP_CONDITION && !stop.contains('\n')) { "停止条件需为不超过 200 字的一行文字" }
        Draft(m, duration, stop)
    }

    /** 连续任务不能把“暂时无事可做”或一条普通回答当作完成；真正受阻仍可随时停止。 */
    fun canFinish(config: RunConfig, reason: String, answer: String): Boolean =
        config.executionMode != Mode.CONTINUOUS ||
            reason == "blocked" && answer.startsWith("未完成") ||
            reason == "stop_condition_met" && config.stopCondition.isNotBlank()

    const val MAX_STOP_CONDITION = 200
}
