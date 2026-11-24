package com.lingshou.ai

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import java.net.URI
import java.util.Locale

/** Keystore-backed AES-GCM. API key is never stored in plain SharedPreferences, checkpoints or reports. */
object SecretStore {
    private const val ALIAS = "aiexplorer_v5_api_credential"
    private const val STORE = "aiexplorer_v5_private"
    private const val BLOB = "api_key_encrypted"
    private const val ORIGIN = "api_key_origin"
    private fun origin(endpoint: String): String {
        val uri = URI(endpoint)
        require(uri.scheme.equals("https", true) && !uri.host.isNullOrBlank() && uri.userInfo == null)
        return "https://${uri.host.lowercase(Locale.ROOT)}:${if (uri.port == -1) 443 else uri.port}"
    }
    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(KeyGenParameterSpec.Builder(ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256).build())
        return generator.generateKey()
    }
    fun hasKey(context: Context, endpoint: String): Boolean = runCatching {
        val p = context.getSharedPreferences(STORE, Context.MODE_PRIVATE)
        p.contains(BLOB) && p.getString(ORIGIN, null) == origin(endpoint)
    }.getOrDefault(false)
    fun setKey(context: Context, value: String, endpoint: String) {
        require(value.length in 8..4096 && !value.contains('\n') && !value.contains('\r')) { "API Key 格式无效" }
        val binding = origin(endpoint)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        cipher.updateAAD(binding.toByteArray(Charsets.UTF_8))
        val encrypted = cipher.doFinal(value.toByteArray(Charsets.UTF_8))
        val content = cipher.iv + encrypted
        check(context.getSharedPreferences(STORE, Context.MODE_PRIVATE).edit()
            .putString(BLOB, Base64.encodeToString(content, Base64.NO_WRAP)).putString(ORIGIN, binding).commit()) { "API Key 保存失败" }
        encrypted.fill(0)
    }
    fun getKey(context: Context, endpoint: String): String? {
        val p = context.getSharedPreferences(STORE, Context.MODE_PRIVATE)
        val blob = p.getString(BLOB, null) ?: return null
        val binding = origin(endpoint)
        check(p.getString(ORIGIN, null) == binding) { "API_KEY_ENDPOINT_MISMATCH" }
        val bytes = Base64.decode(blob, Base64.NO_WRAP)
        require(bytes.size > 12 + 16) { "密钥数据损坏" }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes.copyOfRange(0, 12)))
        cipher.updateAAD(binding.toByteArray(Charsets.UTF_8))
        return String(cipher.doFinal(bytes.copyOfRange(12, bytes.size)), Charsets.UTF_8)
    }
    /**
     * 其他凭据（如 MCP 服务器令牌）的命名槽位：同样用 Keystore AES-GCM 加密，并绑定到该服务的 https 源；
     * 槽位名只含小写字母、数字、冒号和下划线。模型 API Key 仍用上面的默认槽位。
     */
    private fun slotKeys(slot: String): Pair<String, String> {
        require(slot.matches(Regex("[a-z0-9_:]{1,40}")) && slot != "api") { "BAD_SLOT" }
        return "secret.$slot.blob" to "secret.$slot.origin"
    }
    fun setSecret(context: Context, slot: String, value: String, endpoint: String) {
        require(value.length in 1..4096 && !value.contains('\n') && !value.contains('\r')) { "令牌格式无效" }
        val (blobKey, originKey) = slotKeys(slot)
        val binding = origin(endpoint)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        cipher.updateAAD(("$slot|$binding").toByteArray(Charsets.UTF_8))
        val encrypted = cipher.doFinal(value.toByteArray(Charsets.UTF_8))
        check(context.getSharedPreferences(STORE, Context.MODE_PRIVATE).edit()
            .putString(blobKey, Base64.encodeToString(cipher.iv + encrypted, Base64.NO_WRAP)).putString(originKey, binding).commit()) { "令牌保存失败" }
        encrypted.fill(0)
    }
    fun getSecret(context: Context, slot: String, endpoint: String): String? {
        val (blobKey, originKey) = slotKeys(slot)
        val p = context.getSharedPreferences(STORE, Context.MODE_PRIVATE)
        val blob = p.getString(blobKey, null) ?: return null
        val binding = origin(endpoint)
        if (p.getString(originKey, null) != binding) return null
        val bytes = Base64.decode(blob, Base64.NO_WRAP)
        require(bytes.size > 12 + 16) { "令牌数据损坏" }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes.copyOfRange(0, 12)))
        cipher.updateAAD(("$slot|$binding").toByteArray(Charsets.UTF_8))
        return String(cipher.doFinal(bytes.copyOfRange(12, bytes.size)), Charsets.UTF_8)
    }
    fun clearSecret(context: Context, slot: String) {
        val (blobKey, originKey) = slotKeys(slot)
        context.getSharedPreferences(STORE, Context.MODE_PRIVATE).edit().remove(blobKey).remove(originKey).commit()
    }
    fun clearKey(context: Context) {
        check(context.getSharedPreferences(STORE, Context.MODE_PRIVATE).edit().remove(BLOB).remove(ORIGIN).commit())
    }
}
