package com.lingshou.ai.core

import java.io.Reader

/** 短读不代表 EOF；限制响应字符数，避免不可信服务返回无限数据。 */
fun readBoundedResponse(reader: Reader, maxChars: Int = 48_000): String {
    require(maxChars in 1..1_000_000)
    val result = StringBuilder()
    val buffer = CharArray(minOf(4096, maxChars + 1))
    while (true) {
        val n = reader.read(buffer, 0, minOf(buffer.size, maxChars - result.length + 1))
        if (n == -1) break
        require(result.length + n <= maxChars) { "RESPONSE_TOO_LARGE" }
        result.append(buffer, 0, n)
    }
    require(result.isNotEmpty()) { "EMPTY_RESPONSE" }
    return result.toString()
}
