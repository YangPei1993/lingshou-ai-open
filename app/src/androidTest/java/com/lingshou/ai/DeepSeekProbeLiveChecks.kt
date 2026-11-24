package com.lingshou.ai

import android.os.Bundle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lingshou.ai.core.readBoundedResponse
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.net.URI
import java.net.URL
import javax.net.ssl.HttpsURLConnection

/**
 * 只在显式传入 liveDeepSeekProbe=true 时运行。保留手机配置，不写 Key 或测试标记，
 * 只通过 SecretStore 在手机内读取既有凭据，发送合成图片；仅输出固定结果码，绝不输出凭据或原始回复。
 */
@RunWith(AndroidJUnit4::class)
class DeepSeekProbeLiveChecks {
    @Test fun testSavedFlashConnectionAndBothSyntheticImagePositions() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("liveDeepSeekProbe") == "true")
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val ctx = instrumentation.targetContext
        val config = AppConfig.load(ctx)
        check(URI(config.aiEndpoint).host == "api.deepseek.com" && config.aiModel == "deepseek-flash") { "手机模型配置已变化，未执行真实请求" }
        check(!RunService.active) { "任务正在运行，未执行测试" }
        val credential = SecretStore.getKey(ctx, config.aiEndpoint) ?: error("当前服务没有已保存凭据")
        fun report(phase: String, result: ModelProbe.Result) {
            instrumentation.sendStatus(0, Bundle().apply {
                putString("phase", phase); putString("code", result.code); putBoolean("ok", result.ok); putInt("attempts", result.attempts)
            })
        }
        // 对照旧参数，只报告判定码，不打印最终答案或思考内容。
        val baseline = runCatching {
            val conn = URL(config.aiEndpoint).openConnection() as HttpsURLConnection
            try {
                conn.instanceFollowRedirects = false; conn.requestMethod = "POST"; conn.doOutput = true
                conn.connectTimeout = 15_000; conn.readTimeout = 15_000
                ModelWire.headers(config.aiEndpoint, credential).forEach { (k, v) -> conn.setRequestProperty(k, v) }
                val body = ModelProbe.payload(config.aiModel, true, true).put("max_tokens", 16)
                conn.outputStream.use { it.write(ModelWire.encode(config.aiEndpoint, body)) }
                val status = conn.responseCode
                if (status !in 200..299) throw ModelHttpException(status, null)
                val raw = conn.inputStream.bufferedReader(Charsets.UTF_8).use { readBoundedResponse(it) }
                val code = ModelProbe.assess(ModelWire.reply(config.aiEndpoint, raw), true, true)
                ModelProbe.Result(code == "PROBE_VISION_OK", code, 0)
            } finally { conn.disconnect() }
        }.getOrElse { ModelProbe.Result(false, modelFailureOf(it).first.code, 0) }
        report("old_16_token_parameters", baseline)
        val text = ModelProbe.run(config.aiEndpoint, config.aiModel, credential, false)
        report("fixed_text", text); assertTrue("文字连接：${text.code}", text.ok)
        for (redLeft in listOf(true, false)) {
            val image = ModelProbe.run(config.aiEndpoint, config.aiModel, credential, true, redLeft = redLeft)
            report(if (redLeft) "fixed_red_left" else "fixed_red_right", image)
            assertTrue("合成图验证：${image.code}", image.ok)
        }
    }
}
