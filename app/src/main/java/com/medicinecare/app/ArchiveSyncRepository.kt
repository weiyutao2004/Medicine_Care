package com.medicinecare.app

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

internal data class SharedPublisherView(
    val address: String,
    val displayName: String,
    val automatic: Boolean,
    val rotationPending: Boolean,
    val lastUploadAt: Long?,
    val lastIssue: String?,
)

internal data class SharedReaderView(val sourceId: String, val displayName: String)
internal data class ArchiveSyncOverview(
    val publisher: SharedPublisherView?,
    val readers: List<SharedReaderView>,
    val localAutoBackupEnabled: Boolean,
)
internal data class SharedInviteView(val qr: String, val expiresAt: Long)
internal enum class ArchiveRefresh { NO_UPLOAD, CURRENT, UPDATED }

internal class ArchiveSyncRepository(private val context: Context) {
    private val settings = ArchiveSyncSettingsStore(context)
    private val archives = SharedArchiveRepository(context)

    suspend fun overview(): ArchiveSyncOverview = operation {
        val state = settings.read()
        ArchiveSyncOverview(
            state.publisher?.let { SharedPublisherView(it.address, it.displayName, it.automatic,
                it.pendingKey != null, it.lastUploadAt, it.lastIssue) },
            state.readers.map { SharedReaderView(it.sourceId, it.displayName) },
            AutoBackup.config(context).enabled,
        )
    }

    suspend fun test(address: String) = withContext(Dispatchers.IO) { ArchiveRelayApi(address).health() }

    suspend fun configure(address: String, code: String, name: String) = operation {
        val state = settings.read()
        require(state.publisher == null) { "这台手机已配置发布档案。" }
        val displayName = name.trim()
        require(displayName.length in 1..60 && displayName.none(Char::isISOControl)) { "请填写有效的档案名称。" }
        val api = ArchiveRelayApi(address)
        api.health()
        val relay = api.create(code.trim())
        archives.sourceId()
        settings.write(state.copy(publisher = PublisherSettings(
            api.address, relay.shareId, relay.ownerToken, relay.epoch, newArchiveKey(), displayName,
        )))
    }

    suspend fun issueInvite(): SharedInviteView = operation {
        val publisher = settings.read().activePublisher()
        val invite = ArchiveRelayApi(publisher.address).invite(publisher.shareId, publisher.ownerToken, publisher.epoch)
        val qr = ArchivePairing(publisher.address, publisher.shareId, archives.sourceId(), publisher.displayName,
            invite.invite, publisher.epoch, publisher.key).asQr()
        SharedInviteView(qr, invite.expiresAt)
    }

    suspend fun join(pairing: ArchivePairing, name: String): String = operation {
        val state = settings.read()
        require(pairing.sourceId != archives.sourceId()) { "请在接收档案的另一台手机扫码。" }
        val deviceName = name.trim()
        require(deviceName.length in 1..40 && deviceName.none(Char::isISOControl)) { "请为这台接收手机填写名称。" }
        val previous = state.readers.firstOrNull { it.sourceId == pairing.sourceId }
        if (previous != null && previous.address == pairing.address && previous.shareId == pairing.shareId) {
            require(pairing.epoch >= previous.epoch) { "这是旧版邀请，请使用分享人提供的最新二维码。" }
        }
        val api = ArchiveRelayApi(pairing.address)
        val joined = api.join(pairing.shareId, pairing.invite, deviceName)
        require(joined.epoch == pairing.epoch) { "共享密钥已更换，请重新扫码。" }
        val reader = ReaderSettings(api.address, pairing.shareId, pairing.sourceId, pairing.displayName,
            joined.readerToken, joined.epoch, pairing.key)
        settings.write(state.copy(readers = state.readers.filterNot { it.sourceId == reader.sourceId } + reader))
        reader.sourceId
    }

    suspend fun devices(): List<RelayDevice> = operation {
        val publisher = settings.read().publisher ?: return@operation emptyList()
        ArchiveRelayApi(publisher.address).devices(publisher.shareId, publisher.ownerToken)
    }

    suspend fun revoke(deviceId: String) = operation {
        val publisher = settings.read().activePublisher()
        ArchiveRelayApi(publisher.address).revoke(publisher.shareId, publisher.ownerToken, deviceId)
    }

    suspend fun rotate() = operation {
        val state = settings.read()
        val publisher = requireNotNull(state.publisher)
        // Persist the pending key before contacting the server. If the response
        // is lost, retrying the same generation finishes with the same key.
        val pending = publisher.pendingKey ?: newArchiveKey().also { key ->
            settings.write(state.copy(publisher = publisher.copy(pendingKey = key)))
        }
        val next = Math.addExact(publisher.epoch, 1)
        ArchiveRelayApi(publisher.address).rotate(publisher.shareId, publisher.ownerToken, next)
        settings.write(state.copy(publisher = publisher.copy(
            epoch = next, key = pending, pendingKey = null, lastUploadAt = null, lastIssue = null,
        )))
    }

    suspend fun automatic(enabled: Boolean) = operation {
        require(!enabled || AutoBackup.config(context).enabled) { "请先在应用设置中开启本机自动备份。" }
        val state = settings.read()
        val publisher = state.activePublisher()
        settings.write(state.copy(publisher = publisher.copy(automatic = enabled)))
    }

    suspend fun upload(automatic: Boolean = false): Boolean = operation {
        val state = settings.read()
        if (automatic && (state.publisher?.automatic != true || !AutoBackup.config(context).enabled ||
                state.publisher.pendingKey != null)) return@operation false
        val publisher = state.activePublisher()
        val file = File.createTempFile("relay-upload-", ".mcare", context.cacheDir)
        val key = publisher.key.archiveKey()
        try {
            val scope = "${publisher.shareId}:${publisher.epoch}"
            val info = archives.writeForSync(file, publisher.displayName, key, scope, CareStore.get(context))
            ArchiveRelayApi(publisher.address).transport(publisher.ownerToken, publisher.epoch)
                .upload(publisher.shareId, info.revision, file)
            settings.write(state.copy(publisher = publisher.copy(lastUploadAt = System.currentTimeMillis(), lastIssue = null)))
            true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            val message = if (failure is RelayResponseError) failure.message else "上传未完成，请检查网络和可用存储。"
            runCatching { settings.write(state.copy(publisher = publisher.copy(lastIssue = message))) }
            throw failure
        } finally {
            key.fill(0)
            file.delete()
        }
    }

    suspend fun refresh(sourceId: String): ArchiveRefresh = operation {
        val reader = requireNotNull(settings.read().readers.firstOrNull { it.sourceId == sourceId }) { "找不到这个共享连接。" }
        val transport = ArchiveRelayApi(reader.address).transport(reader.readerToken, reader.epoch)
        val version = transport.latest(reader.shareId) ?: return@operation ArchiveRefresh.NO_UPLOAD
        val current = archives.localRevision(reader.sourceId)
        if (current != null) {
            require(version.revision >= current) { "服务器提供的是较旧的备份，已保留本机新版。" }
            if (version.revision == current) return@operation ArchiveRefresh.CURRENT
        }
        val file = File.createTempFile("relay-download-", ".mcare", context.cacheDir)
        val key = reader.key.archiveKey()
        try {
            file.outputStream().buffered().use { transport.download(reader.shareId, version, it) }
            archives.importForSync(file, key, "${reader.shareId}:${reader.epoch}", reader.sourceId, version.revision)
            ArchiveRefresh.UPDATED
        } finally {
            key.fill(0)
            file.delete()
        }
    }

    suspend fun forget(sourceId: String) = operation {
        val state = settings.read()
        settings.write(state.copy(readers = state.readers.filterNot { it.sourceId == sourceId }))
    }

    private fun ArchiveSyncSettings.activePublisher(): PublisherSettings {
        val value = requireNotNull(publisher) { "请先配置服务器发布档案。" }
        require(value.pendingKey == null) { "请先完成正在进行的密钥更换。" }
        return value
    }

    private suspend fun <T> operation(task: suspend () -> T): T = withContext(Dispatchers.IO) {
        lock.withLock { task() }
    }

    companion object {
        private val lock = Mutex()

        fun afterLocalBackup(context: Context) {
            if (ArchiveSyncSettingsStore(context).read().publisher?.automatic != true) return
            val request = OneTimeWorkRequestBuilder<ArchiveSyncUploadWorker>()
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()).build()
            WorkManager.getInstance(context).enqueueUniqueWork("archive-relay-upload", ExistingWorkPolicy.REPLACE, request)
        }
    }
}

class ArchiveSyncUploadWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = try {
        ArchiveSyncRepository(applicationContext).upload(automatic = true)
        Result.success()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: RelayResponseError) {
        if (error.status in 500..599 && runAttemptCount < 2) Result.retry() else Result.failure()
    } catch (_: IOException) {
        if (runAttemptCount < 2) Result.retry() else Result.failure()
    } catch (_: Exception) {
        Result.failure()
    }
}
