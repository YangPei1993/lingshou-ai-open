package com.lingshou.ai.core

/** 配额与报告共用检查点状态；在会话线程预留，失败请求也不退还配额。 */
class AiRequestBudget(private val state: SessionState) {
    fun available(): Boolean = state.config.aiEnabled && state.aiRequests < state.config.aiMaxRequests

    fun reserve(): Boolean {
        if (!available()) return false
        state.aiRequests++
        return true
    }
}
