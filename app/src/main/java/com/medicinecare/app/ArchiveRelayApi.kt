package com.medicinecare.app

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.Serializable
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.security.DigestInputStream
import java.security.MessageDigest

internal const val MAX_ENCRYPTED_ARCHIVE_BYTES = 260L * 1024 * 1024
internal val relayId = Regex("[0-9a-f]{32}")
internal val relayToken = Regex("[A-Za-z0-9_-]{43}")
private val sha256Hex = Regex("[0-9a-f]{64}")
private const val MAX_REPLY_BYTES = 256L * 1024

internal fun relayAddress(text: String): String {
    val raw = text.trim().trimEnd('/')
    val uri = runCatching { URI(raw) }.getOrNull()
    require(uri != null && raw.length <= 256 && uri.scheme.equals("https", ignoreCase = true) &&
        uri.host != null && (uri.port == -1 || uri.port in 1..65535) && uri.userInfo == null &&
        uri.rawQuery == null && uri.rawFragment == null && uri.normalize() == uri
    ) { "请输入有效的 HTTPS 服务器地址，例如 https://care.example.com。" }
    return raw
}

internal class RelayResponseError(val status: Int, code: String?) : IllegalArgumentException(
    when (code) {
        "invalid_publish_code" -> "发布授权码无效，请检查后重试。"
        "invalid_invite" -> "邀请已过期、已经使用或已撤销，请向分享人索取新码。"
        "unauthorized" -> "服务器凭证无效或已撤销。请核对服务器配置，接收设备可重新扫码。"
        "not_found" -> "服务器没有这个共享接口，请检查地址或更新服务端版本。"
        "version_unavailable" -> "服务器上的档案已更新，请再刷新一次。"
        "epoch_changed" -> "共享密钥已更换，请使用新版邀请重新配对。"
        "old_revision" -> "服务器已有更新版本，请重新上传。"
        "archive_size" -> "备份超出服务器允许的文件大小。"
        "invalid_archive", "invalid_digest", "incomplete_archive" -> "服务器未收到完整的加密备份，请重试。"
        else -> if (status >= 500) "服务器暂时无法处理，请稍后重试。" else "服务器未接受本次操作，请检查配置。"
    },
)

@Serializable internal data class RelayHealth(val service: String, val version: Int)
@Serializable internal data class RelayPublisher(val shareId: String, val ownerToken: String, val epoch: Long)
@Serializable internal data class RelayInvite(val invite: String, val expiresAt: Long)
@Serializable internal data class RelayJoin(val readerToken: String, val epoch: Long)
@Serializable internal data class RelayDevice(val id: String, val label: String, val pairedAt: Long)
@Serializable private data class RelayDevices(val devices: List<RelayDevice>)
@Serializable private data class RelayLatest(val archive: SharedArchiveVersion?)
@Serializable private data class RelayEpoch(val epoch: Long)
@Serializable private data class RelayJoinRequest(val invite: String, val deviceName: String)
@Serializable private data class RelayError(val error: String)

internal class ArchiveRelayApi(address: String) {
    val address = relayAddress(address)

    fun health() {
        val reply = json<RelayHealth>("GET", "/health")
        require(reply.service == "medicine-care-relay" && reply.version == 1) { "该地址未提供兼容的用药管家服务。" }
    }

    fun create(publishCode: String): RelayPublisher = json<RelayPublisher>(
        "POST", "/v1/shares", publishCode, "{}",
    ).also { require(relayId.matches(it.shareId) && relayToken.matches(it.ownerToken) && it.epoch == 1L) }

    fun invite(share: String, token: String, epoch: Long): RelayInvite = json<RelayInvite>(
        "POST", path(share, "invites"), token, careJson.encodeToString(RelayEpoch(epoch)),
    ).also { require(relayToken.matches(it.invite) && it.expiresAt > 0) }

    fun join(share: String, code: String, name: String): RelayJoin = json<RelayJoin>(
        "POST", path(share, "join"), body = careJson.encodeToString(RelayJoinRequest(code, name)),
    ).also { require(relayToken.matches(it.readerToken) && it.epoch > 0) }

    fun devices(share: String, token: String): List<RelayDevice> =
        json<RelayDevices>("GET", path(share, "devices"), token).devices.also { rows ->
            require(rows.all { relayId.matches(it.id) && it.label.length in 1..40 && it.pairedAt > 0 })
        }

    fun revoke(share: String, token: String, device: String) {
        require(relayId.matches(device))
        request("DELETE", path(share, "devices/$device"), token) { connection ->
            checked(connection)
            connection.inputStream.close()
        }
    }

    fun stopPublishing(share: String, token: String) {
        require(relayId.matches(share))
        request("DELETE", "/v1/shares/$share", token) { connection ->
            checked(connection)
            connection.inputStream.close()
        }
    }

    fun rotate(share: String, token: String, epoch: Long) {
        val reply = json<RelayEpoch>("POST", path(share, "rotate"), token, careJson.encodeToString(RelayEpoch(epoch)))
        require(reply.epoch == epoch)
    }

    fun transport(token: String, epoch: Long): SharedArchiveTransport = object : SharedArchiveTransport {
        override suspend fun upload(shareId: String, revision: Long, encryptedBackup: File): SharedArchiveVersion {
            val size = encryptedBackup.length()
            require(size in 1..MAX_ENCRYPTED_ARCHIVE_BYTES) { "加密备份超过服务器支持的大小。" }
            val job = currentCoroutineContext()
            val digest = MessageDigest.getInstance("SHA-256")
            DigestInputStream(encryptedBackup.inputStream().buffered(), digest).use { input ->
                val buffer = ByteArray(64 * 1024)
                while (input.read(buffer) >= 0) job.ensureActive()
            }
            val hash = digest.digest().hex()
            return request("PUT", path(shareId, "archives/$revision"), token) { connection ->
                connection.doOutput = true
                connection.setFixedLengthStreamingMode(size)
                connection.setRequestProperty("Content-Type", "application/octet-stream")
                connection.setRequestProperty("X-Care-Epoch", epoch.toString())
                connection.setRequestProperty("X-Content-SHA256", hash)
                connection.outputStream.buffered().use { output ->
                    val copied = encryptedBackup.inputStream().buffered().use { it.copyLimited(output, size, job::ensureActive) }
                    check(copied == size)
                }
                readJson<SharedArchiveVersion>(connection).also {
                    require(it == SharedArchiveVersion(epoch, revision, size, hash)) { "服务器返回的备份信息有误。" }
                }
            }
        }

        override suspend fun latest(shareId: String): SharedArchiveVersion? =
            json<RelayLatest>("GET", path(shareId, "latest"), token).archive?.also(::validate)

        override suspend fun download(shareId: String, version: SharedArchiveVersion, encryptedBackup: OutputStream) {
            validate(version)
            val job = currentCoroutineContext()
            request("GET", path(shareId, "archives/${version.revision}"), token) { connection ->
                checked(connection)
                if (connection.contentLengthLong >= 0 && connection.contentLengthLong != version.sizeBytes) {
                    throw IOException("Archive response size changed")
                }
                val digest = MessageDigest.getInstance("SHA-256")
                val count = DigestInputStream(connection.inputStream.buffered(), digest).use {
                    it.copyLimited(encryptedBackup, version.sizeBytes, job::ensureActive)
                }
                if (count != version.sizeBytes || digest.digest().hex() != version.sha256) {
                    throw IOException("Archive response checksum changed")
                }
            }
        }

        private fun validate(version: SharedArchiveVersion) {
            require(version.epoch == epoch && version.revision > 0 && version.sizeBytes in 1..MAX_ENCRYPTED_ARCHIVE_BYTES &&
                sha256Hex.matches(version.sha256)) { "服务器备份信息无效，或共享密钥已更换。" }
        }
    }

    private fun path(share: String, operation: String): String {
        require(relayId.matches(share))
        return "/v1/shares/$share/$operation"
    }

    private inline fun <reified T> json(method: String, route: String, token: String? = null, body: String? = null): T =
        request(method, route, token) { connection ->
            if (body != null) {
                val data = body.toByteArray(Charsets.UTF_8)
                connection.doOutput = true
                connection.setFixedLengthStreamingMode(data.size)
                connection.setRequestProperty("Content-Type", "application/json")
                connection.outputStream.use { it.write(data) }
            }
            readJson(connection)
        }

    private inline fun <reified T> readJson(connection: HttpURLConnection): T {
        checked(connection)
        return careJson.decodeFromString(connection.inputStream.use { it.readBounded() })
    }

    private fun checked(connection: HttpURLConnection) {
        val code = connection.responseCode
        if (code != HttpURLConnection.HTTP_OK) {
            val reason = runCatching { connection.errorStream?.use { careJson.decodeFromString<RelayError>(it.readBounded()).error } }
                .getOrNull()
            throw RelayResponseError(code, reason)
        }
    }

    private inline fun <T> request(method: String, route: String, token: String?, perform: (HttpURLConnection) -> T): T {
        val connection = URL(address + route).openConnection() as HttpURLConnection
        try {
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 12_000
            connection.readTimeout = 55_000
            connection.useCaches = false
            connection.requestMethod = method
            if (token != null) {
                require(relayToken.matches(token)) { "服务器凭证格式无效。" }
                connection.setRequestProperty("Authorization", "Bearer $token")
            }
            return perform(connection)
        } finally {
            connection.disconnect()
        }
    }
}

private fun InputStream.readBounded(): String {
    val bytes = ByteArrayOutputStream()
    copyLimited(bytes, MAX_REPLY_BYTES)
    return bytes.toString(Charsets.UTF_8.name())
}

private fun ByteArray.hex(): String = joinToString("") { "%02x".format(it.toInt() and 255) }
