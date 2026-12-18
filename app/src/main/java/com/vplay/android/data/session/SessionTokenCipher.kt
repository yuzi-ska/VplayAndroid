/*
 * 创建时间：2026-11-26 17:15:00
 *
 * 会话 Token 落盘加解密：使用 Android Keystore AES-256-GCM 保护本地持久化的 accessToken，
 * 降低 Root / 物理镜像提取场景下明文凭据直接暴露风险。
 *
 * 兼容性与降级约定：
 * - 密文带固定前缀 "enc:v1:<iv_b64>:<cipher_b64>"；
 * - 读取旧版明文（不含前缀）直接原样返回，下次保存自动升级为密文，老用户无感迁移；
 * - 极少数 OEM ROM 的 Keystore 故障时记录单次警告并退化为透传，避免把用户永久锁死在登录页。
 */

package com.vplay.android.data.session

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import com.vplay.android.core.log.Logger
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

interface SessionTokenProtector {
    fun protect(plainToken: String): String
    fun unprotect(storedValue: String): String
}

object PassthroughTokenProtector : SessionTokenProtector {
    override fun protect(plainToken: String): String = plainToken
    override fun unprotect(storedValue: String): String = storedValue
}

/**
 * 纯标准库 AES-GCM Token 保护器（JVM 单测可直接注入对称密钥验证加解密、随机 IV 与旧明文兼容）。
 */
internal class AesGcmTokenProtector(
    private val secretKeyProvider: () -> SecretKey,
    private val useExplicitIv: Boolean = true,
) : SessionTokenProtector {

    private val random = SecureRandom()

    override fun protect(plainToken: String): String {
        if (plainToken.isEmpty() || plainToken.startsWith(PREFIX)) return plainToken
        return runCatching {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            val key = secretKeyProvider()
            if (useExplicitIv) {
                val iv = ByteArray(GCM_IV_LENGTH_BYTES).also(random::nextBytes)
                cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(GCM_TAG_LENGTH_BITS, iv))
            } else {
                // AndroidKeyStore 强制随机 IV（randomizedEncryptionRequired=true），必须由 Keystore 自行生成 IV
                cipher.init(Cipher.ENCRYPT_MODE, key)
            }
            val iv = cipher.iv
            val ciphertext = cipher.doFinal(plainToken.toByteArray(StandardCharsets.UTF_8))
            val encoder = Base64.getEncoder()
            "$PREFIX${encoder.encodeToString(iv)}:${encoder.encodeToString(ciphertext)}"
        }.onFailure { e ->
            Logger.w(TAG, "Protect session token failed, falling back to passthrough: ${e.javaClass.simpleName}")
        }.getOrDefault(plainToken)
    }

    override fun unprotect(storedValue: String): String {
        if (!storedValue.startsWith(PREFIX)) return storedValue
        val payload = storedValue.removePrefix(PREFIX)
        val sep = payload.indexOf(':')
        if (sep <= 0 || sep >= payload.lastIndex) return ""
        return runCatching {
            val decoder = Base64.getDecoder()
            val iv = decoder.decode(payload.substring(0, sep))
            val ciphertext = decoder.decode(payload.substring(sep + 1))
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, secretKeyProvider(), GCMParameterSpec(GCM_TAG_LENGTH_BITS, iv))
            String(cipher.doFinal(ciphertext), StandardCharsets.UTF_8)
        }.onFailure { e ->
            Logger.w(TAG, "Unprotect session token failed: ${e.javaClass.simpleName}")
        }.getOrDefault("")
    }

    internal companion object {
        const val PREFIX = "enc:v1:"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val GCM_IV_LENGTH_BYTES = 12
        private const val GCM_TAG_LENGTH_BITS = 128
        private const val TAG = "SessionTokenCipher"
    }
}

object AndroidKeystoreTokenProtector {
    private const val ANDROID_KEYSTORE = "AndroidKeyStore"
    private const val KEY_ALIAS = "vplay_session_token_aes_v1"

    fun default(): SessionTokenProtector = AesGcmTokenProtector(
        secretKeyProvider = ::getOrCreateKey,
        useExplicitIv = false,
    )

    @Synchronized
    private fun getOrCreateKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = keyStore.getKey(KEY_ALIAS, null) as? SecretKey
        if (existing != null) return existing
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setRandomizedEncryptionRequired(true)
            .build()
        generator.init(spec)
        return generator.generateKey()
    }
}
