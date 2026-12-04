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
        require(secret.length in 6..64 && secret.none { it.isISOControl() } && secret.isNotBlank()) {
            "请输入 6–64 位管理员口令。"
        }
        if (!configured) {
            require(ownerVerified) { "请先用手机锁屏凭据验证。" }
            require(secret == repeat) { "两次输入的口令不一致。" }
            val salt = ByteArray(24).also(SecureRandom()::nextBytes)
            prefs.edit(commit = true) {
                putString("salt", encode(salt))
                putString("verifier", encode(derive(secret, salt)))
            }
            check(configured)
            return
        }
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
