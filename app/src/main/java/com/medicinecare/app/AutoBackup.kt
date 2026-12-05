package com.medicinecare.app

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import androidx.core.content.edit
import androidx.core.net.toUri
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.time.LocalDateTime
import java.util.UUID
import java.util.concurrent.TimeUnit

internal data class AutoBackupArchive(val uri: Uri, val displayName: String, val sizeBytes: Long?)
internal data class PickedBackup(val uri: Uri, val displayName: String, val size: Long?, val modified: Long?)

internal data class AutoBackupStatus(val lastBackup: String?, val fileCount: Int, val message: String?)

internal object AutoBackup {
    private const val PERIODIC = "medicine-care-auto-backup"
    private const val IMMEDIATE = "medicine-care-auto-backup-now"
    val archiveLock = Mutex()

    fun preferences(context: Context): SharedPreferences =
        context.getSharedPreferences("automatic-backup", Context.MODE_PRIVATE)

    fun config(context: Context): AutoBackupConfig = preferences(context).let { prefs ->
        val interval = BackupInterval.entries.firstOrNull { it.name == prefs.getString("interval", null) }
        AutoBackupConfig(
            folder = prefs.getString("folder", null),
            folderName = prefs.getString("folder-name", null),
            enabled = prefs.getBoolean("enabled", false),
            interval = interval ?: BackupInterval.DAILY,
            keepDays = prefs.getInt("retention", 5).coerceIn(1, 365),
        )
    }

    fun status(context: Context): AutoBackupStatus = preferences(context).let { prefs ->
        if (prefs.getString("status-folder", null) != prefs.getString("folder", null)) return AutoBackupStatus(null, 0, null)
        AutoBackupStatus(prefs.getString("last-write", null), prefs.getInt("file-count", 0), prefs.getString("error", null))
    }

    suspend fun selectFolder(context: Context, uri: Uri) = withContext(Dispatchers.IO) {
        require(DocumentsContract.isTreeUri(uri)) { "请选择一个文件夹。" }
        val resolver = context.contentResolver
        try {
            resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        } catch (failure: SecurityException) {
            throw IllegalArgumentException("无法获得此文件夹的写入权限，请选择其他文件夹。", failure)
        }
        val root = DocumentsContract.buildDocumentUriUsingTree(uri, DocumentsContract.getTreeDocumentId(uri))
        val name = resolver.query(root, arrayOf(Document.COLUMN_DISPLAY_NAME, Document.COLUMN_FLAGS), null, null, null)?.use {
            if (!it.moveToFirst() || it.getInt(1) and Document.FLAG_DIR_SUPPORTS_CREATE == 0) null else it.getString(0)
        }
        require(!name.isNullOrBlank()) { "这个文件夹无法创建文件，请选择其他文件夹。" }
        val current = config(context)
        val path = if (uri.authority == "com.android.externalstorage.documents" &&
            DocumentsContract.getTreeDocumentId(uri).startsWith("primary:", ignoreCase = true)) {
            "内部存储 / " + DocumentsContract.getTreeDocumentId(uri).substringAfter(':').replace("/", " / ")
        } else name
        update(context, current.copy(folder = uri.toString(), folderName = path))
        if (current.enabled) runNow(context)
    }

    fun update(context: Context, new: AutoBackupConfig) {
        require(!new.enabled || new.folder != null) { "请先选择自动备份文件夹。" }
        val previous = config(context)
        if (previous == new) return
        preferences(context).edit {
            putString("folder", new.folder)
            putString("folder-name", new.folderName)
            putBoolean("enabled", new.enabled)
            putString("interval", new.interval.name)
            putInt("retention", new.keepDays)
            if (new.folder != previous.folder) {
                remove("last-write")
                remove("file-count")
                remove("error")
                remove("status-folder")
            }
        }
        val work = WorkManager.getInstance(context)
        if (!new.enabled) {
            work.cancelUniqueWork(PERIODIC)
            work.cancelUniqueWork(IMMEDIATE)
        } else if (!previous.enabled || previous.interval != new.interval || previous.folder != new.folder) {
            val request = PeriodicWorkRequestBuilder<AutoBackupWorker>(new.interval.hours, TimeUnit.HOURS).build()
            work.enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.UPDATE, request)
        }
    }

    fun resume(context: Context) {
        val current = config(context)
        if (current.enabled && current.folder != null) {
            val request = PeriodicWorkRequestBuilder<AutoBackupWorker>(current.interval.hours, TimeUnit.HOURS).build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.KEEP, request)
        }
    }

    suspend fun archives(context: Context): List<AutoBackupArchive> = withContext(Dispatchers.IO) {
        val path = config(context).folder ?: return@withContext emptyList()
        ownedArchives(context, path.toUri())
    }

    suspend fun archivesIn(context: Context, tree: Uri): List<AutoBackupArchive> = withContext(Dispatchers.IO) {
        require(DocumentsContract.isTreeUri(tree)) { "请选择备份所在的文件夹。" }
        archiveLock.withLock { ownedArchives(context, tree) }
    }

    suspend fun deleteArchive(
        context: Context,
        tree: Uri,
        target: Uri,
        authorize: () -> Unit,
    ): List<AutoBackupArchive> = withContext(Dispatchers.IO) {
        require(DocumentsContract.isTreeUri(tree))
        archiveLock.withLock {
            authorize()
            val entries = ownedArchives(context, tree)
            require(entries.any { it.uri == target }) { "找不到选中的自动备份，请刷新列表。" }
            require(DocumentsContract.deleteDocument(context.contentResolver, target)) { "文件夹提供方拒绝删除此备份。" }
            val remaining = entries.filterNot { it.uri == target }
            val path = tree.toString()
            if (config(context).folder == path) record(context, path, null, remaining.size, null)
            remaining
        }
    }

    suspend fun inspectPickedBackup(context: Context, uri: Uri): PickedBackup = withContext(Dispatchers.IO) {
        inspectDocument(context, uri)
    }

    suspend fun deletePickedBackup(context: Context, file: PickedBackup, authorize: () -> Unit) = withContext(Dispatchers.IO) {
        archiveLock.withLock {
            authorize()
            require(inspectDocument(context, file.uri) == file) { "所选文件已变动，请重新选择。" }
            authorize()
            require(DocumentsContract.deleteDocument(context.contentResolver, file.uri)) { "文件提供方拒绝删除此备份。" }
            val folder = config(context).folder
            if (folder != null) runCatching {
                record(context, folder, null, ownedArchives(context, folder.toUri()).size, null)
            }
            Unit
        }
    }

    private fun inspectDocument(context: Context, uri: Uri): PickedBackup {
        require(DocumentsContract.isDocumentUri(context, uri)) { "请从系统文件管理器选择单个备份包。" }
        val resolver = context.contentResolver
        val columns = arrayOf(Document.COLUMN_DISPLAY_NAME, Document.COLUMN_FLAGS, Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED)
        val file = resolver.query(uri, columns, null, null, null)?.use {
            require(it.moveToFirst() && it.getInt(1) and Document.FLAG_SUPPORTS_DELETE != 0) { "此文件提供方不允许应用删除该文件。" }
            val name = it.getString(0)
            require(!name.isNullOrBlank()) { "找不到选中的备份包。" }
            fun value(column: String): Long? {
                val index = it.getColumnIndex(column)
                return if (index < 0 || it.isNull(index)) null else it.getLong(index)
            }
            PickedBackup(uri, name, value(Document.COLUMN_SIZE), value(Document.COLUMN_LAST_MODIFIED))
        }
        requireNotNull(file) { "找不到选中的备份包。" }
        val matches = runCatching { resolver.openInputStream(uri)?.use(CareBackup::canIdentifyBackup) == true }.getOrDefault(false)
        require(matches) { "无法识别为用药管家的备份包，请重新选择。" }
        return file
    }

    private fun ownedArchives(context: Context, tree: Uri): List<AutoBackupArchive> {
        val policy = AutoBackupPolicy(owner(context))
        return BackupDocuments(context.contentResolver, tree).files()
            .filter { policy.isArchive(it.displayName) }
            .sortedByDescending { it.displayName }
    }

    fun runNow(context: Context) {
        val settings = config(context)
        require(settings.enabled && settings.folder != null) { "请先开启自动备份。" }
        WorkManager.getInstance(context).enqueueUniqueWork(
            IMMEDIATE, ExistingWorkPolicy.KEEP, OneTimeWorkRequestBuilder<AutoBackupWorker>().build(),
        )
    }

    fun record(context: Context, folder: String, at: LocalDateTime?, count: Int, problem: String?) {
        if (config(context).folder != folder) return
        preferences(context).edit {
            putString("status-folder", folder)
            if (at != null) putString("last-write", at.readable())
            if (count >= 0) putInt("file-count", count)
            putString("error", problem)
        }
    }

    @Synchronized
    @android.annotation.SuppressLint("UseKtx")
    fun owner(context: Context): String {
        val prefs = preferences(context)
        return prefs.getString("owner", null) ?: UUID.randomUUID().toString().replace("-", "").also {
            // Keep the ownership marker on disk before creating any external documents.
            check(prefs.edit().putString("owner", it).commit())
        }
    }
}

class AutoBackupWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        AutoBackup.archiveLock.withLock {
            val context = applicationContext
            val settings = AutoBackup.config(context)
            val folder = settings.folder?.takeIf { settings.enabled } ?: return@withLock Result.success()
            val tree = folder.toUri()
            val resolver = context.contentResolver
            val canWrite = resolver.persistedUriPermissions.any {
                it.uri == tree && it.isReadPermission && it.isWritePermission
            }
            if (!canWrite) {
                AutoBackup.record(context, folder, null, -1, "文件夹权限已失效，请重新选择备份目录。")
                return@withLock Result.failure()
            }
            val staged = File.createTempFile("auto-backup-", ".zip", context.cacheDir)
            try {
                CareStore.get(context).exportBackup(Uri.fromFile(staged))
                ensureActive()
                if (!stillUses(context, folder)) return@withLock Result.success()
                val now = LocalDateTime.now()
                val policy = AutoBackupPolicy(AutoBackup.owner(context))
                val name = policy.name(now, UUID.randomUUID().toString().take(8))
                val destination = BackupDocuments(resolver, tree)
                val saved = destination.write(staged, name) { ensureActive() }
                // A failed or offline relay upload must not mark the local backup as failed.
                runCatching { ArchiveSyncRepository.afterLocalBackup(context) }
                try {
                    val current = AutoBackup.config(context)
                    val count = if (current.enabled && current.folder == folder) {
                        destination.prune(policy, saved, name, now, current) { ensureActive() }
                    } else -1
                    AutoBackup.record(context, folder, now, count, null)
                } catch (failure: CancellationException) {
                    throw failure
                } catch (failure: Exception) {
                    AutoBackup.record(context, folder, now, -1, "已备份，部分旧文件未能清理。")
                }
                Result.success()
            } catch (failure: CancellationException) {
                throw failure
            } catch (_: SecurityException) {
                AutoBackup.record(context, folder, null, -1, "无法写入所选目录，请重新授权。")
                Result.failure()
            } catch (failure: Exception) {
                AutoBackup.record(context, folder, null, -1, "自动备份未完成，请检查文件夹和剩余空间。")
                if (failure is IOException && runAttemptCount < 2) Result.retry() else Result.failure()
            } finally {
                staged.delete()
            }
        }
    }

    private fun stillUses(context: Context, folder: String): Boolean =
        AutoBackup.config(context).let { it.enabled && it.folder == folder }

}

private class BackupDocuments(private val resolver: ContentResolver, private val tree: Uri) {
    private val rootId = DocumentsContract.getTreeDocumentId(tree)
    private val root = DocumentsContract.buildDocumentUriUsingTree(tree, rootId)

    fun write(file: File, name: String, checkActive: () -> Unit): Uri {
        val temporary = DocumentsContract.createDocument(resolver, root, "application/octet-stream", name.removeSuffix(".zip") + ".part")
            ?: throw IOException("Could not create a temporary backup document")
        var temporaryExists = true
        try {
            stream(file, temporary, checkActive)
            checkActive()
            val renamed = try {
                DocumentsContract.renameDocument(resolver, temporary, name)
            } catch (_: UnsupportedOperationException) {
                null
            }
            if (renamed != null) {
                temporaryExists = false
                return renamed
            }
            val final = DocumentsContract.createDocument(resolver, root, "application/zip", name)
                ?: throw IOException("Could not create a ZIP backup document")
            try {
                stream(file, final, checkActive)
                checkActive()
                return final
            } catch (failure: Exception) {
                deleteQuietly(final)
                throw failure
            }
        } finally {
            if (temporaryExists) deleteQuietly(temporary)
        }
    }

    fun prune(policy: AutoBackupPolicy, newestUri: Uri, newestName: String, now: LocalDateTime,
              config: AutoBackupConfig, checkActive: () -> Unit): Int {
        val documents = files()
        val newestId = DocumentsContract.getDocumentId(newestUri)
        val protected = documents.firstOrNull { DocumentsContract.getDocumentId(it.uri) == newestId }?.displayName ?: newestName
        var count = 0
        var cleanupFailed = false
        documents.forEach { (uri, name) ->
            checkActive()
            if (DocumentsContract.getDocumentId(uri) != newestId && policy.shouldRemove(name, protected, now.toLocalDate(), config)) {
                if (!deleteQuietly(uri)) cleanupFailed = true
            } else if (policy.isArchive(name)) count += 1
        }
        if (cleanupFailed) throw IOException("Could not remove some old backups")
        return count
    }

    fun files(): List<AutoBackupArchive> {
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, rootId)
        return resolver.query(children, arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE, Document.COLUMN_SIZE), null, null, null)?.use {
            val sizeColumn = it.getColumnIndex(Document.COLUMN_SIZE)
            buildList {
                while (it.moveToNext()) {
                    val id = it.getString(0) ?: continue
                    val name = it.getString(1) ?: continue
                    if (it.getString(2) != Document.MIME_TYPE_DIR) {
                        val size = if (sizeColumn < 0 || it.isNull(sizeColumn)) null
                            else it.getLong(sizeColumn).takeIf { bytes -> bytes >= 0 }
                        add(AutoBackupArchive(DocumentsContract.buildDocumentUriUsingTree(tree, id), name, size))
                    }
                }
            }
        } ?: throw IOException("Could not list backup documents")
    }

    private fun stream(file: File, target: Uri, checkActive: () -> Unit) {
        val sink = resolver.openOutputStream(target, "wt") ?: throw IOException("Could not open backup document")
        sink.buffered().use { output ->
            file.inputStream().use { input ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    checkActive()
                    val read = input.read(buffer)
                    if (read == -1) break
                    output.write(buffer, 0, read)
                }
            }
        }
    }

    private fun deleteQuietly(uri: Uri): Boolean =
        runCatching { DocumentsContract.deleteDocument(resolver, uri) }.getOrDefault(false)
}
