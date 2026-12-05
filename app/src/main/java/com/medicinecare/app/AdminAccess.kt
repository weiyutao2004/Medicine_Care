package com.medicinecare.app

import android.content.Context
import android.util.Base64
import androidx.core.content.edit
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/** The administrator credential is kept on this installation and excluded from care archives. */
internal class AdminAccess(context: Context) {
    private val prefs = context.getSharedPreferences("administrator", Context.MODE_PRIVATE)
    val configured: Boolean get() = prefs.contains("verifier")

    @Synchronized
    fun enter(secret: String, repeat: String?, ownerVerified: Boolean) {
        if (!configured) {
            validate(secret)
            require(ownerVerified) { "请先用手机锁屏凭据验证。" }
            save(secret, repeat)
            return
        }
        verify(secret)
    }

    @Synchronized
    fun verify(secret: String) {
        require(configured) { "请先设置管理员口令。" }
        validate(secret)
        val now = System.currentTimeMillis()
        require(prefs.getLong("retry-after", 0L) <= now) { "尝试次数过多，请等 30 秒后再试。" }
        val salt = Base64.decode(prefs.getString("salt", null), Base64.NO_WRAP)
        val verifier = Base64.decode(prefs.getString("verifier", null), Base64.NO_WRAP)
        if (!MessageDigest.isEqual(verifier, derive(secret, salt))) {
            val failures = prefs.getInt("failures", 0) + 1
            prefs.edit {
                putInt("failures", if (failures >= 5) 0 else failures)
                if (failures >= 5) putLong("retry-after", now + 30_000)
            }
            throw IllegalArgumentException("管理员口令不正确。")
        }
        prefs.edit { remove("failures"); remove("retry-after") }
    }

    @Synchronized
    fun reset(secret: String, repeat: String, recoveryConfirmed: Boolean) {
        require(configured && recoveryConfirmed) { "请先完成口令恢复验证。" }
        validate(secret)
        save(secret, repeat)
    }

    private fun validate(secret: String) {
        require(secret.length in 6..64 && secret.none { it.isISOControl() } && secret.isNotBlank()) {
            "请输入 6–64 位管理员口令。"
        }
    }

    private fun save(secret: String, repeat: String?) {
        require(secret == repeat) { "两次输入的口令不一致。" }
        val salt = ByteArray(24).also(SecureRandom()::nextBytes)
        val verifier = derive(secret, salt)
        check(prefs.edit()
            .putString("salt", encode(salt))
            .putString("verifier", encode(verifier))
            .remove("failures")
            .remove("retry-after")
            .commit())
    }

    private fun derive(secret: String, salt: ByteArray): ByteArray {
        val chars = secret.toCharArray()
        val key = PBEKeySpec(chars, salt, 210_000, 256)
        return try {
            SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(key).encoded
        } finally {
            key.clearPassword()
            chars.fill('\u0000')
        }
    }

    private fun encode(bytes: ByteArray): String = Base64.encodeToString(bytes, Base64.NO_WRAP)
}
