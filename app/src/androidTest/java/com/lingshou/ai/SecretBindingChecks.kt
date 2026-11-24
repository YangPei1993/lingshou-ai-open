package com.lingshou.ai

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

/** 只使用不可用的测试 Key，全部写入隔离测试 preferences。 */
@RunWith(AndroidJUnit4::class)
class SecretBindingChecks {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private lateinit var context: Context
    private val names = mutableSetOf<String>()
    @Before fun setUp() {
        val prefix = "secret-test-${UUID.randomUUID()}-"
        context = object : ContextWrapper(instrumentation.targetContext) {
            override fun getSharedPreferences(name: String, mode: Int): SharedPreferences {
                names.add(prefix + name)
                return baseContext.getSharedPreferences(prefix + name, mode)
            }
        }
    }
    @After fun tearDown() {
        names.forEach { instrumentation.targetContext.deleteSharedPreferences(it) }
    }
    @Test fun testCredentialCannotBeSentToDifferentOrigin() {
        val a = "https://service-a.example/v1/chat/completions"
        val b = "https://service-b.example/v1/chat/completions"
        SecretStore.setKey(context, "test-only-key-A-0000", a)
        assertTrue(SecretStore.hasKey(context, a))
        assertFalse(SecretStore.hasKey(context, b))
        assertTrue(runCatching { SecretStore.getKey(context, b) }.isFailure)
        assertEquals("test-only-key-A-0000", SecretStore.getKey(context, a))
        SecretStore.setKey(context, "test-only-key-B-0000", b)
        assertFalse(SecretStore.hasKey(context, a))
        assertTrue(runCatching { SecretStore.getKey(context, a) }.isFailure)
    }
    @Test fun testOriginUsesHttpsHostAndEffectivePort() {
        SecretStore.setKey(context, "test-only-key-0000", "https://EXAMPLE.com:443/v1/chat/completions")
        assertTrue(SecretStore.hasKey(context, "https://example.com/api/chat/completions"))
        assertFalse(SecretStore.hasKey(context, "https://example.com:8443/v1/chat/completions"))
    }
    @Test fun testLegacyUnboundKeyIsNotSilentlyReused() {
        context.getSharedPreferences("aiexplorer_v5_private", Context.MODE_PRIVATE).edit()
            .putString("api_key_encrypted", "legacy-test-fixture").commit()
        val endpoint = "https://example.com/v1/chat/completions"
        assertFalse(SecretStore.hasKey(context, endpoint))
        assertTrue(runCatching { SecretStore.getKey(context, endpoint) }.isFailure)
        SecretStore.clearKey(context)
        assertNull(SecretStore.getKey(context, endpoint))
    }
}
