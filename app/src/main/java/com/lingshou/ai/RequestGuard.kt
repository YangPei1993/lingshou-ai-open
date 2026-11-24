package com.lingshou.ai

import javax.net.ssl.HttpsURLConnection

/** 可跨线程撤销的单次请求许可。 */
class RequestGuard(val epoch: Long, val deadlineMs: Long, private val authorization: () -> Long?, private val now: () -> Long) {
    private var cancelled = false
    private var connection: HttpsURLConnection? = null
    @Synchronized fun isAllowed(): Boolean = !cancelled && now() < deadlineMs && authorization() == epoch
    fun ensureAllowed() { check(isAllowed()) { "AI_REQUEST_REVOKED" } }
    fun attach(connection: HttpsURLConnection) {
        val attached = synchronized(this) {
            if (isAllowed()) { this.connection = connection; true } else false
        }
        if (!attached) { runCatching { connection.disconnect() }; error("AI_REQUEST_REVOKED") }
    }
    fun cancel() {
        val old = synchronized(this) { cancelled = true; connection.also { connection = null } }
        runCatching { old?.disconnect() }
    }
}
