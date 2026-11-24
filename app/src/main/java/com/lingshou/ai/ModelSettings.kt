package com.lingshou.ai

import android.content.Context
import com.lingshou.ai.core.PerceptionMode
import com.lingshou.ai.core.ThinkingLevel

/**
 * 设置页「模型」的保存逻辑，独立出来便于测试。
 * 顺序：先规范化地址并校验整份配置、写入非秘密配置，最后才把 Key 写入 SecretStore（绑定规范化后的地址）；
 * 任何一步失败都抛出带中文说明的异常，且不会写入 Key。
 */
object ModelSettings {
    /** 返回规范化后的服务地址。[key] 为空表示不更改已保存的 Key。 */
    fun save(ctx: Context, enabled: Boolean, endpointInput: String, model: String, perception: PerceptionMode, key: String,
        thinking: ThinkingLevel = ThinkingLevel.OFF): String {
        check(!RunService.active) { "有任务在运行，请先停止再修改设置" }
        val url = ModelEndpointInput.normalize(endpointInput)
        val name = model.trim()
        check(name.isNotBlank()) { "请选择模型" }
        check(thinking == ThinkingLevel.OFF || ThinkingLevel.supported(url, name)) { "当前服务或模型暂不支持调节思考强度" }
        val newKey = key.trim()
        check(newKey.isEmpty() || newKey.length in 8..4096 && '\n' !in newKey && '\r' !in newKey) { "API Key 格式无效" }
        check(!enabled || newKey.isNotBlank() || SecretStore.hasKey(ctx, url)) { "请为当前服务地址填写 API Key" }
        val current = runCatching { AppConfig.load(ctx) }.getOrElse { com.lingshou.ai.core.RunConfig(AppConfig.DEMO) }
        AppConfig.save(ctx, current.copy(aiEnabled = enabled, aiEndpoint = url, aiModel = name, perceptionMode = perception, aiThinking = thinking,
            visionGesturesEnabled = current.visionGesturesEnabled && enabled))
        if (newKey.isNotBlank()) SecretStore.setKey(ctx, newKey, url)
        return url
    }
}
