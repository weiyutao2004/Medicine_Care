package com.medicinecare.app

import com.google.crypto.tink.StreamingAead
import com.google.crypto.tink.subtle.AesGcmHkdfStreaming
import java.io.DataInputStream
import java.io.InputStream
import java.io.OutputStream
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

internal const val MIN_SHARED_PASSWORD_LENGTH = 12
internal const val MAX_SHARED_PASSWORD_LENGTH = 128

// Version 1: magic and salt are authenticated as associated data. The remaining
// bytes are a Tink Streaming AEAD stream, including its authenticated final segment.
internal object SharedArchiveCipher {
    private val magic = "MCARE\u0001".toByteArray(Charsets.US_ASCII)
    private val syncMagic = "MCARE\u0002".toByteArray(Charsets.US_ASCII)
    private const val SALT_BYTES = 16
    private const val PBKDF2_ROUNDS = 600_000
    private val random = SecureRandom()

    fun encrypt(output: OutputStream, password: CharArray): OutputStream {
        val salt = ByteArray(SALT_BYTES).also(random::nextBytes)
        val header = magic + salt
        val cipher = derive(password, salt)
        output.write(header)
        return cipher.newEncryptingStream(output, header)
    }

    fun decrypt(input: InputStream, password: CharArray): InputStream {
        val source = DataInputStream(input)
        val header = ByteArray(magic.size + SALT_BYTES)
        source.readFully(header)
        require(header.copyOf(magic.size).contentEquals(magic))
        val salt = header.copyOfRange(magic.size, header.size)
        return derive(password, salt).newDecryptingStream(source, header)
    }

    // Tink generates random salt per stream and uses HKDF to derive an independent
    // AES key for the file. The share and key generation are authenticated too.
    fun encryptForSync(output: OutputStream, key: ByteArray, scope: String): OutputStream {
        require(key.size == 32)
        output.write(syncMagic)
        return streamCipher(key).newEncryptingStream(output, syncMagic + scope.toByteArray(Charsets.US_ASCII))
    }

    fun decryptForSync(input: InputStream, key: ByteArray, scope: String): InputStream {
        require(key.size == 32)
        val source = DataInputStream(input)
        val header = ByteArray(syncMagic.size).also(source::readFully)
        require(header.contentEquals(syncMagic))
        return streamCipher(key).newDecryptingStream(source, header + scope.toByteArray(Charsets.US_ASCII))
    }

    private fun streamCipher(key: ByteArray): StreamingAead = AesGcmHkdfStreaming(key, "HmacSha256", 32, 64 * 1024, 0)

    private fun derive(password: CharArray, salt: ByteArray): StreamingAead {
        require(password.size in MIN_SHARED_PASSWORD_LENGTH..MAX_SHARED_PASSWORD_LENGTH) {
            "共享口令须为 ${MIN_SHARED_PASSWORD_LENGTH}–${MAX_SHARED_PASSWORD_LENGTH} 位。"
        }
        val spec = PBEKeySpec(password, salt, PBKDF2_ROUNDS, 256)
        val key = try {
            SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
        return try {
            streamCipher(key)
        } finally {
            key.fill(0)
        }
    }
}
