package com.medicinecare.app

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.FilterOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.UUID
import kotlin.coroutines.coroutineContext

private class OlderArchive : IllegalArgumentException("这是旧版备份，已保留较新的异地档案。")

private const val MAX_METADATA_BYTES = 4 * 1024
private const val MAX_SHARED_ZIP_BYTES = MAX_BACKUP_BYTES + 8 * 1024 * 1024
private val archiveTimeFormat = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
private val uuidName = Regex("[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}")

@Serializable
internal data class SharedArchiveInfo(
    val sourceId: String,
    val revision: Long,
    val displayName: String,
    val generatedAt: Long,
    val timeZone: String,
) {
    fun backupTime() = Instant.ofEpochMilli(generatedAt).atZone(ZoneId.of(timeZone))
    fun timeLabel() = backupTime().format(archiveTimeFormat)

    fun validate() {
        require(uuidName.matches(sourceId) && revision > 0)
        require(displayName.isNotBlank() && displayName.length <= 60)
        // Check the timestamp and time zone before persisting or displaying them.
        require(backupTime().year in 1..9999)
    }
}

@Serializable
private data class ArchiveEntry(val info: SharedArchiveInfo, val folder: String)

internal data class OpenSharedArchive(val info: SharedArchiveInfo, val state: CareState, val attachments: File)

internal enum class ArchiveImportResult { ADDED, UPDATED, ALREADY_CURRENT }

internal class SharedArchiveRepository(
    private val context: Context,
    private val root: File = File(context.noBackupFilesDir, "shared-archives"),
) {
    suspend fun senderName(): String = withContext(Dispatchers.IO) {
        senderPreferences().getString("name", "").orEmpty()
    }

    private fun senderPreferences() = context.getSharedPreferences("shared-archive-sender", Context.MODE_PRIVATE)

    private fun persistentSourceId(): String {
        val settings = senderPreferences()
        return settings.getString("source", null) ?: UUID.randomUUID().toString().also {
            check(settings.edit().putString("source", it).commit())
        }
    }

    suspend fun sourceId(): String = withContext(Dispatchers.IO) { lock.withLock { persistentSourceId() } }

    private fun nextBackupInfo(displayName: String): SharedArchiveInfo {
        val settings = senderPreferences()
        val info = SharedArchiveInfo(
            sourceId = persistentSourceId(),
            revision = Math.addExact(settings.getLong("revision", 0), 1),
            displayName = displayName.trim(),
            generatedAt = System.currentTimeMillis(),
            timeZone = ZoneId.systemDefault().id,
        )
        info.validate()
        // Assign the revision before writing so a cancelled export never reuses a version.
        check(settings.edit().putLong("revision", info.revision).putString("name", info.displayName).commit())
        return info
    }

    suspend fun export(uri: Uri, displayName: String, password: CharArray, store: CareStore) = withContext(Dispatchers.IO) {
        lock.withLock {
            val info = nextBackupInfo(displayName)
            val parent = prepareRoot()
            val staged = File.createTempFile("export-", ".mcare", parent)
            try {
                staged.outputStream().buffered().use { target ->
                    writeSharedArchive(target, info, password, store::writeBackup)
                }
                val job = coroutineContext
                check(staged.length() > 0)
                requireNotNull(context.contentResolver.openOutputStream(uri, "wt")).buffered().use { target ->
                    staged.inputStream().buffered().use { it.copyLimited(target, staged.length(), job::ensureActive) }
                }
            } finally {
                staged.delete()
            }
        }
    }

    suspend fun writeForSync(target: File, displayName: String, key: ByteArray, scope: String, store: CareStore): SharedArchiveInfo =
        withContext(Dispatchers.IO) {
            lock.withLock {
                val info = nextBackupInfo(displayName)
                target.outputStream().buffered().use { output ->
                    writeSharedPayload(SharedArchiveCipher.encryptForSync(output, key, scope), info, store::writeBackup)
                }
                info
            }
        }

    suspend fun localRevision(sourceId: String): Long? = withContext(Dispatchers.IO) {
        lock.withLock { index().firstOrNull { it.info.sourceId == sourceId }?.info?.revision }
    }

    suspend fun list(): List<SharedArchiveInfo> = withContext(Dispatchers.IO) {
        lock.withLock {
            val entries = index()
            // Remove work left by an interrupted import, keeping the committed revisions.
            val active = entries.mapTo(hashSetOf()) { it.folder }
            root.listFiles().orEmpty().filter { file ->
                (file.isDirectory && uuidName.matches(file.name) && file.name !in active) ||
                    (file.isFile && ((file.name.startsWith("export-") && file.extension == "mcare") ||
                        (file.name.startsWith("index-") && file.extension == "tmp")))
            }.forEach { it.deleteRecursively() }
            entries.map { it.info }.sortedByDescending { it.generatedAt }
        }
    }

    suspend fun open(sourceId: String): OpenSharedArchive = withContext(Dispatchers.IO) {
        lock.withLock {
            val entry = requireNotNull(index().firstOrNull { it.info.sourceId == sourceId }) { "找不到这份档案。" }
            val folder = File(root, entry.folder)
            val snapshot = careJson.decodeFromString(CareState.serializer(), File(folder, "records.json").readText())
            OpenSharedArchive(entry.info, snapshot, folder)
        }
    }

    suspend fun remove(sourceId: String) = withContext(Dispatchers.IO) {
        lock.withLock {
            val entries = index()
            val previous = entries.firstOrNull { it.info.sourceId == sourceId } ?: return@withLock
            saveIndex(entries.filterNot { it.info.sourceId == sourceId })
            File(root, previous.folder).deleteRecursively()
        }
    }

    suspend fun import(uri: Uri, password: CharArray): ArchiveImportResult =
        import(password) { requireNotNull(context.contentResolver.openInputStream(uri)) }

    suspend fun import(password: CharArray, openSource: () -> InputStream): ArchiveImportResult =
        readArchive(openSource, { SharedArchiveCipher.decrypt(it, password) })

    suspend fun importForSync(file: File, key: ByteArray, scope: String, sourceId: String, revision: Long): ArchiveImportResult =
        readArchive(file::inputStream, { SharedArchiveCipher.decryptForSync(it, key, scope) }) { metadata ->
            require(metadata.sourceId == sourceId && metadata.revision == revision)
        }

    private suspend fun readArchive(
        openSource: () -> InputStream,
        decrypt: (InputStream) -> InputStream,
        validate: (SharedArchiveInfo) -> Unit = {},
    ): ArchiveImportResult = withContext(Dispatchers.IO) {
        lock.withLock {
            val current = index()
            val folder = File(prepareRoot(), UUID.randomUUID().toString())
            check(folder.mkdir())
            var committed = false
            try {
                val zipFile = File(folder, "backup.tmp")
                val job = coroutineContext
                val metadata = openSource().buffered().use { source ->
                    decrypt(source).use { plaintext ->
                        val input = DataInputStream(plaintext)
                        val size = input.readInt()
                        require(size in 1..MAX_METADATA_BYTES)
                        val json = ByteArray(size).also(input::readFully)
                        val info = careJson.decodeFromString(SharedArchiveInfo.serializer(), json.toString(Charsets.UTF_8))
                        info.validate()
                        zipFile.outputStream().buffered().use { input.copyLimited(it, MAX_SHARED_ZIP_BYTES, job::ensureActive) }
                        info
                    }
                }
                // Consume the entire AEAD stream before opening its ZIP so the final tag is verified.
                validate(metadata)
                val previous = current.firstOrNull { it.info.sourceId == metadata.sourceId }
                if (previous != null && metadata.revision < previous.info.revision) {
                    throw OlderArchive()
                }
                if (previous != null && metadata.revision == previous.info.revision) {
                    return@withLock ArchiveImportResult.ALREADY_CURRENT
                }
                val assets = mutableMapOf<String, File>()
                val snapshot = zipFile.inputStream().use {
                    CareBackup.read(it, folder, assets, job::ensureActive, syncAttachments = true)
                }
                check(zipFile.delete())
                val used = snapshot.attachments().mapNotNullTo(hashSetOf()) { it.path }
                assets.values.filterNot { it.name in used }.forEach { it.delete() }
                writeSynced(File(folder, "records.json"), careJson.encodeToString(CareState.serializer(), snapshot))
                val next = current.filterNot { it.info.sourceId == metadata.sourceId } + ArchiveEntry(metadata, folder.name)
                job.ensureActive()
                saveIndex(next)
                committed = true
                previous?.let { File(root, it.folder).deleteRecursively() }
                if (previous == null) ArchiveImportResult.ADDED else ArchiveImportResult.UPDATED
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                if (failure is OlderArchive) throw failure
                throw IllegalArgumentException("无法导入档案，请检查共享口令、文件完整性和可用存储。", failure)
            } finally {
                if (!committed) folder.deleteRecursively()
            }
        }
    }

    private fun prepareRoot(): File = root.also { check(it.isDirectory || it.mkdirs()) }

    private fun indexFile() = File(root, "index.json")

    private fun index(): List<ArchiveEntry> {
        val file = indexFile()
        if (!file.exists()) return emptyList()
        return careJson.decodeFromString<List<ArchiveEntry>>(file.readText()).also { entries ->
            require(entries.all { uuidName.matches(it.folder) })
        }
    }

    private fun saveIndex(entries: List<ArchiveEntry>) {
        val staged = File.createTempFile("index-", ".tmp", root)
        try {
            writeSynced(staged, careJson.encodeToString(entries))
            Files.move(staged.toPath(), indexFile().toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            staged.delete()
        }
    }

    private fun writeSynced(file: File, contents: String) {
        FileOutputStream(file).use {
            it.write(contents.toByteArray(Charsets.UTF_8))
            it.fd.sync()
        }
    }

    companion object {
        private val lock = Mutex()
    }
}

internal suspend fun writeSharedArchive(
    output: OutputStream,
    info: SharedArchiveInfo,
    password: CharArray,
    writeBackup: suspend (OutputStream) -> Unit,
) = writeSharedPayload(SharedArchiveCipher.encrypt(output, password), info, writeBackup)

private suspend fun writeSharedPayload(
    stream: OutputStream,
    info: SharedArchiveInfo,
    writeBackup: suspend (OutputStream) -> Unit,
) {
    info.validate()
    val metadata = careJson.encodeToString(SharedArchiveInfo.serializer(), info).toByteArray(Charsets.UTF_8)
    DataOutputStream(stream).use { encrypted ->
        encrypted.writeInt(metadata.size)
        encrypted.write(metadata)
        writeBackup(object : FilterOutputStream(encrypted) {
            override fun write(bytes: ByteArray, offset: Int, count: Int) = out.write(bytes, offset, count)
            override fun close() = flush()
        })
    }
}

/** Transport of opaque encrypted files. The caller supplies access credentials via the transport implementation. */
internal interface SharedArchiveTransport {
    suspend fun upload(shareId: String, revision: Long, encryptedBackup: File): SharedArchiveVersion
    suspend fun latest(shareId: String): SharedArchiveVersion?
    suspend fun download(shareId: String, version: SharedArchiveVersion, encryptedBackup: OutputStream)
}

@Serializable
internal data class SharedArchiveVersion(val epoch: Long, val revision: Long, val sizeBytes: Long, val sha256: String)
