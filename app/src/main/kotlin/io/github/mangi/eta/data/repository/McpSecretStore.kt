package io.github.mangi.eta.data.repository

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import io.github.mangi.eta.R
import io.github.mangi.eta.core.AppStrings
import io.github.mangi.eta.data.model.McpOAuthCredential
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** MCP 凭据只以 Android Keystore 密文保存在 App 私有偏好中。 */
internal class McpSecretStore(context: Context) {
    private val preferences = context.applicationContext.getSharedPreferences(
        PREFERENCES_NAME,
        Context.MODE_PRIVATE,
    )
    private val json = Json { ignoreUnknownKeys = true }

    @Synchronized
    fun bearerToken(serverId: String): String? =
        readEncrypted(tokenKey(serverId))?.takeIf { it.isNotBlank() }

    @Synchronized
    fun setBearerToken(serverId: String, token: String) {
        val normalized = token.trim()
        if (normalized.isBlank()) {
            clear(serverId)
            return
        }
        writeEncrypted(tokenKey(serverId), normalized)
    }

    /** 读取加密保存的 OAuth 凭据；解析失败时返回 null，调用方应要求重新授权。 */
    @Synchronized
    fun oauthCredential(serverId: String): McpOAuthCredential? {
        val plaintext = readEncrypted(oauthKey(serverId))?.takeIf { it.isNotBlank() } ?: return null
        return runCatching { json.decodeFromString<McpOAuthCredential>(plaintext) }
            .getOrNull()
            ?.takeIf { it.accessToken.isNotBlank() }
    }

    @Synchronized
    fun setOauthCredential(serverId: String, credential: McpOAuthCredential) {
        check(credential.accessToken.isNotBlank()) {
            AppStrings.get(R.string.repo_err_mcp_secret_save_failed, "MCP 凭据保存失败")
        }
        writeEncrypted(oauthKey(serverId), json.encodeToString(credential))
    }

    @Synchronized
    fun clearOAuth(serverId: String) {
        check(preferences.edit().remove(oauthKey(serverId)).commit()) {
            AppStrings.get(R.string.repo_err_mcp_secret_delete_failed, "MCP 凭据删除失败")
        }
    }

    /** 删除该服务器的全部凭据（bearer 与 OAuth）。 */
    @Synchronized
    fun clear(serverId: String) {
        val editor = preferences.edit()
            .remove(tokenKey(serverId))
            .remove(oauthKey(serverId))
        check(editor.commit()) {
            AppStrings.get(R.string.repo_err_mcp_secret_delete_failed, "MCP 凭据删除失败")
        }
    }

    private fun readEncrypted(key: String): String? {
        val encoded = preferences.getString(key, null) ?: return null
        return runCatching {
            val payload = Base64.decode(encoded, Base64.NO_WRAP)
            require(payload.size > GCM_IV_BYTES)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(
                Cipher.DECRYPT_MODE,
                secretKey(),
                GCMParameterSpec(GCM_TAG_BITS, payload, 0, GCM_IV_BYTES),
            )
            cipher.doFinal(payload, GCM_IV_BYTES, payload.size - GCM_IV_BYTES)
                .toString(Charsets.UTF_8)
        }.getOrNull()
    }

    private fun writeEncrypted(key: String, plaintext: String) {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, secretKey())
        val encrypted = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))
        val payload = cipher.iv + encrypted
        check(
            preferences.edit()
                .putString(key, Base64.encodeToString(payload, Base64.NO_WRAP))
                .commit()
        ) { AppStrings.get(R.string.repo_err_mcp_secret_save_failed, "MCP 凭据保存失败") }
    }

    private fun secretKey(): SecretKey {
        val keyStore = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
        (keyStore.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER).run {
            init(
                KeyGenParameterSpec.Builder(
                    KEY_ALIAS,
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
                )
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setRandomizedEncryptionRequired(true)
                    .build()
            )
            generateKey()
        }
    }

    private fun tokenKey(serverId: String): String = "bearer_$serverId"

    private fun oauthKey(serverId: String): String = "oauth_$serverId"

    private companion object {
        const val PREFERENCES_NAME = "eta_mcp_secrets"
        const val KEYSTORE_PROVIDER = "AndroidKeyStore"
        const val KEY_ALIAS = "eta_mcp_credentials_v1"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val GCM_IV_BYTES = 12
        const val GCM_TAG_BITS = 128
    }
}
