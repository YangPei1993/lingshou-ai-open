package com.lingshou.ai

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import com.lingshou.ai.core.ModelCatalog
import java.net.URI
import java.net.URL
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.security.cert.Certificate
import javax.net.ssl.HttpsURLConnection

/** 完整目录请求/解析链的离线检查，全部使用无效测试凭据与替身 HTTP，不访问供应商。 */
@RunWith(AndroidJUnit4::class)
class ModelCatalogChecks {
    private val endpoint = "https://api.deepseek.com/chat/completions"
    private val testKey = "test-only-catalog-key"
    private fun list(vararg ids: String) = JSONObject().put("data", JSONArray(ids.map { JSONObject().put("id", it) })).toString()
    private class Connection(url: URL, private val status: Int, private val body: String) : HttpsURLConnection(url) {
        var closed = false
        var errorReads = 0
        override fun connect() = Unit
        override fun disconnect() { closed = true }
        override fun usingProxy() = false
        override fun getCipherSuite() = "TEST"
        override fun getLocalCertificates(): Array<Certificate>? = null
        override fun getServerCertificates(): Array<Certificate> = emptyArray()
        override fun getResponseCode() = status
        override fun getInputStream(): InputStream = ByteArrayInputStream(body.toByteArray())
        override fun getErrorStream(): InputStream { errorReads++; return ByteArrayInputStream(body.toByteArray()) }
        override fun getHeaderField(name: String?): String? = if (name == "Location") "https://other.example/models" else null
    }

    @Test fun testCompatibleModelListUsesGetAndCorrectOriginBoundAuthentication() {
        var request: ModelCatalogClient.Request? = null
        val result = ModelCatalogClient { r -> request = r; list("deepseek-chat", "deepseek-reasoner") }.load(endpoint, testKey)
        assertTrue(result.ok); assertEquals(2, result.models.size)
        assertEquals("https://api.deepseek.com/models", request!!.url)
        assertEquals("GET", request!!.method)
        assertTrue(request!!.headers.contains("Authorization" to "Bearer $testKey"))
        assertFalse(request!!.toString().contains(testKey))
    }

    @Test fun testAnthropicPaginationKeepsAllPagesAndUsesMessagesAuthentication() {
        val requests = mutableListOf<ModelCatalogClient.Request>()
        val result = ModelCatalogClient { r ->
            requests.add(r)
            if (requests.size == 1) JSONObject(list("claude-a")).put("has_more", true).put("last_id", "claude-a").toString()
            else list("claude-b")
        }.load("https://api.anthropic.com/v1/messages", testKey)
        assertTrue(result.ok); assertEquals(listOf("claude-a", "claude-b"), result.models.map { it.id })
        assertEquals("https://api.anthropic.com/v1/models?limit=100", requests[0].url)
        assertEquals("https://api.anthropic.com/v1/models?limit=100&after_id=claude-a", requests[1].url)
        assertTrue(requests.all { it.headers.contains("x-api-key" to testKey) && it.headers.any { h -> h.first == "anthropic-version" } })
        assertFalse(requests.any { it.headers.any { h -> h.first == "Authorization" } })
    }

    @Test fun testCursorCannotBecomeAnExternalDestinationAndRepeatedPaginationFailsClosed() {
        val requests = mutableListOf<ModelCatalogClient.Request>()
        val result = ModelCatalogClient { r ->
            requests.add(r)
            JSONObject(list("m")).put("has_more", true).put("last_id", "https://other.example/model").put("next", "https://other.example/").toString()
        }.load(endpoint, testKey)
        assertEquals("MODEL_LIST_INVALID", result.code)
        assertEquals(2, requests.size)
        assertTrue(requests.all { URI(it.url).host == "api.deepseek.com" })
        assertTrue(requests[1].url.contains("after_id=https%3A%2F%2Fother.example%2Fmodel"))
    }

    @Test fun testModelNamesModalitiesFilteringAndDeduplication() {
        val body = JSONObject().put("data", JSONArray()
            .put(JSONObject().put("id", "vision-model").put("name", "Vision\nModel").put("input_modalities", JSONArray(listOf("text", "image"))))
            .put(JSONObject().put("id", "claude-sample").put("display_name", "Claude Sample"))
            .put(JSONObject().put("id", "text-model").put("architecture", JSONObject().put("input_modalities", JSONArray(listOf("text")))))
            .put(JSONObject().put("id", "text-model"))
            .put(JSONObject().put("id", "text-embedding-3-small"))
            .put(JSONObject().put("id", "image-generator").put("output_modalities", JSONArray(listOf("image"))))
            .put(JSONObject().put("id", "bad model"))).toString()
        val result = ModelCatalogClient { body }.load(endpoint, testKey)
        assertTrue(result.ok); assertEquals(3, result.models.size)
        val vision = result.models.single { it.id == "vision-model" }
        assertEquals("VisionModel", vision.name); assertEquals(true, vision.images)
        assertEquals("Claude Sample", result.models.single { it.id == "claude-sample" }.name)
        assertEquals(false, result.models.single { it.id == "text-model" }.images)
    }

    @Test fun testInvalidOrEmptyCatalogDoesNotPretendToBeALiveList() {
        for ((body, code) in listOf("bad response" to "MODEL_LIST_INVALID", "{}" to "MODEL_LIST_INVALID",
            list() to "MODEL_LIST_EMPTY", list("text-embedding-3-small") to "MODEL_LIST_EMPTY",
            JSONObject(list("m")).put("has_more", true).toString() to "MODEL_LIST_INVALID")) {
            val result = ModelCatalogClient { body }.load(endpoint, testKey)
            assertFalse(result.ok); assertEquals(code, result.code); assertTrue(result.models.isEmpty())
        }
    }

    @Test fun testInvalidAddressAndKeyAreRejectedBeforeTransport() {
        var calls = 0
        val client = ModelCatalogClient { calls++; list("m") }
        assertEquals("MODEL_LIST_INVALID_ENDPOINT", client.load("http://api.deepseek.com/chat/completions", testKey).code)
        assertEquals("MODEL_LIST_KEY_REQUIRED", client.load(endpoint, "").code)
        assertEquals("MODEL_LIST_KEY_REQUIRED", client.load(endpoint, "test-key\nheader").code)
        assertEquals(0, calls)
    }

    @Test fun testNetworkExceptionsCannotExposeCredentialsOrProviderResponseText() {
        val result = ModelCatalogClient { throw IllegalStateException("$testKey should not be shown") }.load(endpoint, testKey)
        assertEquals("MODEL_LIST_UNAVAILABLE", result.code)
        assertFalse(result.toString().contains(testKey))
        assertFalse(ModelCatalogClient.message(result.code).contains(testKey))
    }

    @Test fun testCatalogSizeIsBoundedAndDoesNotSilentlyReturnAPartialList() {
        val result = ModelCatalogClient { list(*(0..ModelCatalog.MAX_MODELS).map { "model-$it" }.toTypedArray()) }.load(endpoint, testKey)
        assertEquals("MODEL_LIST_TOO_LARGE", result.code); assertTrue(result.models.isEmpty())
    }

    @Test fun testProductionGetNeverFollowsRedirectsOrReadsUntrustedErrorBodies() {
        for ((status, code) in listOf(302 to "MODEL_LIST_REDIRECT", 401 to "MODEL_LIST_UNAUTHORIZED", 403 to "MODEL_LIST_FORBIDDEN",
            404 to "MODEL_LIST_NOT_SUPPORTED", 405 to "MODEL_LIST_NOT_SUPPORTED", 429 to "MODEL_LIST_RATE_LIMITED")) {
            var connection: Connection? = null
            var opened = 0
            val result = ModelCatalogClient { request -> ModelCatalogClient.get(request) { url ->
                opened++; Connection(url, status, "untrusted error echoes $testKey").also { connection = it }
            } }.load(endpoint, testKey)
            assertEquals(code, result.code); assertEquals(1, opened)
            assertFalse(connection!!.instanceFollowRedirects)
            assertEquals(0, connection!!.errorReads); assertTrue(connection!!.closed)
            assertFalse(result.toString().contains(testKey))
        }
    }

    @Test fun testProductionGetSendsNoRequestBodyAndBoundsTheReply() {
        var connection: Connection? = null
        val result = ModelCatalogClient { request -> ModelCatalogClient.get(request) { url ->
            Connection(url, 200, list("chat-model")).also { connection = it }
        } }.load(endpoint, testKey)
        assertTrue(result.ok); assertEquals("GET", connection!!.requestMethod)
        assertFalse(connection!!.doOutput); assertTrue(connection!!.closed)
        assertEquals("Bearer $testKey", connection!!.getRequestProperty("Authorization"))
        val oversized = ModelCatalogClient { request -> ModelCatalogClient.get(request) { url -> Connection(url, 200, "x".repeat(4_000_001)) } }
            .load(endpoint, testKey)
        assertEquals("MODEL_LIST_TOO_LARGE", oversized.code)
    }

    @Test fun testProviderCannotReflectTheCredentialIntoDisplayConfigOrCursor() {
        assertEquals("MODEL_LIST_EMPTY", ModelCatalogClient { list(testKey) }.load(endpoint, testKey).code)
        val named = ModelCatalogClient { JSONObject().put("data", JSONArray().put(JSONObject()
            .put("id", "normal-model").put("name", "echo $testKey"))).toString() }.load(endpoint, testKey)
        assertTrue(named.ok); assertEquals("normal-model", named.models.single().name)
        assertFalse(named.toString().contains(testKey))
        var calls = 0
        val cursor = ModelCatalogClient { calls++; JSONObject(list("normal-model")).put("has_more", true).put("last_id", testKey).toString() }
            .load(endpoint, testKey)
        assertEquals("MODEL_LIST_INVALID", cursor.code); assertEquals(1, calls)
    }
}
