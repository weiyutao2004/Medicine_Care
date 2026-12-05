package com.medicinecare.app

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import kotlinx.serialization.Serializable
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.KeyStore
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal fun archiveQr(contents: String, side: Int) = QRCodeWriter().encode(
    contents, BarcodeFormat.QR_CODE, side, side, mapOf(EncodeHintType.CHARACTER_SET to "UTF-8"),
)

@Serializable
internal data class ArchivePairing(
    val address: String,
    val shareId: String,
    val sourceId: String,
    val displayName: String,
    val invite: String,
    val epoch: Long,
    val key: String,
) {
    fun asQr(): String = QR_PREFIX + careJson.encodeToString(this)

    companion object {
        private const val QR_PREFIX = "MEDICINE_CARE_SYNC_1:"
        private val sourceUuid = Regex("[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}")

        fun parseQr(value: String): ArchivePairing {
            try {
                require(value.length <= 2048 && value.startsWith(QR_PREFIX))
                val pairing = careJson.decodeFromString<ArchivePairing>(value.removePrefix(QR_PREFIX))
                require(relayId.matches(pairing.shareId) && sourceUuid.matches(pairing.sourceId) &&
                    relayToken.matches(pairing.invite) && relayToken.matches(pairing.key) && pairing.epoch > 0 &&
                    pairing.displayName.length in 1..60 && pairing.displayName.none(Char::isISOControl))
                val key = pairing.key.archiveKey()
                key.fill(0)
                return pairing.copy(address = relayAddress(pairing.address))
            } catch (failure: IllegalArgumentException) {
                throw IllegalArgumentException("请扫描「用药管家」生成的有效邀请二维码。", failure)
            }
        }
    }
}

@Serializable
internal data class PublisherSettings(
    val address: String,
    val shareId: String,
    val ownerToken: String,
    val epoch: Long,
    val key: String,
    val displayName: String,
    val automatic: Boolean = false,
    val pendingKey: String? = null,
    val lastUploadAt: Long? = null,
    val lastIssue: String? = null,
)

@Serializable
internal data class ReaderSettings(
    val address: String,
    val shareId: String,
    val sourceId: String,
    val displayName: String,
    val readerToken: String,
    val epoch: Long,
    val key: String,
)

@Serializable
internal data class ArchiveSyncSettings(
    val publisher: PublisherSettings? = null,
    val readers: List<ReaderSettings> = emptyList(),
    val disconnectedPublishers: List<PublisherSettings> = emptyList(),
)

// Android Keystore wraps all persistent share keys and credentials. The relay
// never receives a share key, including during invitation redemption.
internal class ArchiveSyncSettingsStore(context: Context) {
    private val folder = context.noBackupFilesDir
    private val file = File(folder, "archive-sync-credentials.enc")

    fun read(): ArchiveSyncSettings {
        if (!file.exists()) return ArchiveSyncSettings()
        val bytes = file.readBytes()
        require(bytes.size in 29..1_048_576) { "本机共享设置已损坏。" }
        val cipher = cipher()
        cipher.init(Cipher.DECRYPT_MODE, key(create = false), GCMParameterSpec(128, bytes, 0, 12))
        val plaintext = cipher.doFinal(bytes, 12, bytes.size - 12)
        return try {
            careJson.decodeFromString(plaintext.toString(Charsets.UTF_8))
        } finally {
            plaintext.fill(0)
        }
    }

    fun write(settings: ArchiveSyncSettings) {
        val cipher = cipher()
        cipher.init(Cipher.ENCRYPT_MODE, key(create = true))
        check(cipher.iv.size == 12)
        val plaintext = careJson.encodeToString(settings).toByteArray(Charsets.UTF_8)
        val sealed = try {
            cipher.doFinal(plaintext)
        } finally {
            plaintext.fill(0)
        }
        val stage = File.createTempFile("archive-sync-", ".tmp", folder)
        try {
            FileOutputStream(stage).use {
                it.write(cipher.iv)
                it.write(sealed)
                it.fd.sync()
            }
            Files.move(stage.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            stage.delete()
        }
    }

    private fun cipher(): Cipher = Cipher.getInstance("AES/GCM/NoPadding")

    private fun key(create: Boolean): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        check(create && !file.exists()) { "本机共享密钥已不可用。" }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(KeyGenParameterSpec.Builder(
            KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        ).setKeySize(256)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .build())
        return generator.generateKey()
    }

    companion object {
        private const val KEY_ALIAS = "medicine-care-relay-credentials"
    }
}

private val archiveRandom = SecureRandom()

internal fun newArchiveKey(): String {
    val bytes = ByteArray(32).also(archiveRandom::nextBytes)
    return try {
        Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    } finally {
        bytes.fill(0)
    }
}

internal fun String.archiveKey(): ByteArray =
    Base64.getUrlDecoder().decode(this).also { require(it.size == 32) }
