package com.lingshou.ai.core

/** 模型请求失败的可解释分类；不可重试的错误在本会话内锁定模型，不靠反复请求消耗额度。 */
enum class ModelFailureKind { RATE_LIMITED, SERVER_ERROR, NETWORK, TIMEOUT, PROTOCOL, AUTH_REJECTED, REQUEST_REJECTED, OTHER }
data class ModelFailure(val kind: ModelFailureKind, val code: String, val retryable: Boolean)

object ModelErrorPolicy {
    const val MAX_BACKOFF_MS = 300_000L
    const val MAX_RETRY_AFTER_MS = 600_000L

    fun forHttpStatus(status: Int): ModelFailure = when (status) {
        401, 403 -> ModelFailure(ModelFailureKind.AUTH_REJECTED, "AI_HTTP_AUTH_REJECTED", false)
        400, 404, 405, 413, 415, 422 -> ModelFailure(ModelFailureKind.REQUEST_REJECTED, "AI_HTTP_REQUEST_REJECTED", false)
        408, 429 -> ModelFailure(ModelFailureKind.RATE_LIMITED, "AI_HTTP_RATE_LIMITED", true)
        in 500..599 -> ModelFailure(ModelFailureKind.SERVER_ERROR, "AI_HTTP_SERVER_ERROR", true)
        else -> ModelFailure(ModelFailureKind.OTHER, "AI_HTTP_ERROR", true)
    }
    val NETWORK = ModelFailure(ModelFailureKind.NETWORK, "AI_NETWORK_ERROR", true)
    val TIMEOUT = ModelFailure(ModelFailureKind.TIMEOUT, "AI_REQUEST_TIMEOUT", true)
    val PROTOCOL = ModelFailure(ModelFailureKind.PROTOCOL, "AI_PROTOCOL_INVALID", true)
    val KEY_MISSING = ModelFailure(ModelFailureKind.AUTH_REJECTED, "API_KEY_NOT_CONFIGURED", false)
    val OTHER = ModelFailure(ModelFailureKind.OTHER, "AI_REQUEST_FAILED", true)

    /** Retry-After 秒数；只接受非负整数并设上限，日期格式等不可信输入忽略。 */
    fun retryAfterMs(header: String?): Long? {
        val seconds = header?.trim()?.takeIf { it.length in 1..7 && it.all(Char::isDigit) }?.toLongOrNull() ?: return null
        return (seconds * 1000).coerceAtMost(MAX_RETRY_AFTER_MS)
    }

    /** 连续第 n 次可重试失败后的最短等待：最短间隔起步指数退避，服务端 Retry-After 只能延长。 */
    fun backoffMs(config: RunConfig, consecutiveFailures: Int, retryAfterMs: Long? = null): Long {
        val n = consecutiveFailures.coerceIn(1, 16)
        val exponential = (config.aiMinIntervalMs shl (n - 1)).coerceAtMost(MAX_BACKOFF_MS)
        return maxOf(config.aiMinIntervalMs, exponential, retryAfterMs?.coerceIn(0, MAX_RETRY_AFTER_MS) ?: 0)
    }
}

/** 会话线程内的退避与锁定状态；成功响应清零连续失败。 */
class ModelBackoff(private val config: RunConfig) {
    var consecutiveFailures = 0; private set
    var lockedCode: String? = null; private set
    var nextAllowedMs = -1L; private set

    fun onFailure(failure: ModelFailure, now: Long, retryAfterMs: Long? = null) {
        if (!failure.retryable) { lockedCode = failure.code; return }
        // 协议错误由下一轮纠正；流水线仍按请求开始时间限制频率，不在响应后再叠加一轮间隔。
        // 已有网络/限流退避必须保留，服务端给出的 Retry-After 也只能延长等待。
        if (failure.kind == ModelFailureKind.PROTOCOL) {
            nextAllowedMs = maxOf(nextAllowedMs, now + (retryAfterMs?.coerceIn(0, ModelErrorPolicy.MAX_RETRY_AFTER_MS) ?: 0))
            return
        }
        consecutiveFailures++
        nextAllowedMs = now + ModelErrorPolicy.backoffMs(config, consecutiveFailures, retryAfterMs)
    }
    fun onSuccess() { consecutiveFailures = 0; nextAllowedMs = -1 }
    fun waiting(now: Long): Boolean = nextAllowedMs >= 0 && now < nextAllowedMs
}
