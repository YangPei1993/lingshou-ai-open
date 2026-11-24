package com.lingshou.ai.core

import java.net.URI

/** 非秘密的模型推理选项；不改变权限或任何设备策略。 */
enum class ThinkingLevel(val label: String, val effort: String?) {
    OFF("关闭", null), LOW("低", "low"), MEDIUM("中", "high"), HIGH("高", "max");

    companion object {
        fun parse(value: String?) = entries.firstOrNull { it.name == value } ?: OFF
        /** DeepSeek 的三档实际推理强度为 low/high/max；其他供应商尚未适配，不猜测协议。 */
        fun supported(endpoint: String, model: String): Boolean = runCatching {
            URI(endpoint).host.equals("api.deepseek.com", true) && ModelProtocol.of(endpoint) == ModelProtocol.OPENAI_CHAT &&
                model in setOf("deepseek-flash", "deepseek-v4-flash", "deepseek-v4-flash-vision-exp", "deepseek-v4-pro")
        }.getOrDefault(false)
    }
}
