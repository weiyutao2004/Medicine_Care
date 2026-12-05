package com.medicinecare.app

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

internal const val MAX_ATTACHMENT_BYTES = 25L * 1024 * 1024
internal const val MAX_BACKUP_BYTES = 250L * 1024 * 1024
private const val MAX_RECORD_BYTES = 16L * 1024 * 1024
private const val RECORDS = "records.json"
private const val ATTACHMENTS = "attachments/"
private val attachmentName = Regex("[a-zA-Z0-9_-]{1,100}\\.(media|m4a)")

internal fun attachmentDirectory(context: Context): File =
    File(context.filesDir, "visit-attachments").also { check(it.isDirectory || it.mkdirs()) }

internal fun Attachment.localFile(context: Context, directory: File? = null): File? =
    path?.takeIf(attachmentName::matches)?.let { File(directory ?: attachmentDirectory(context), it) }

@Serializable
private data class BackupRecords(val version: Int, val state: CareState)

internal object CareBackup {
    fun canIdentifyBackup(source: InputStream): Boolean {
        val input = source.buffered()
        input.mark(6)
        val header = ByteArray(6)
        java.io.DataInputStream(input).readFully(header)
        if (header.contentEquals("MCARE\u0001".toByteArray(Charsets.US_ASCII)) ||
            header.contentEquals("MCARE\u0002".toByteArray(Charsets.US_ASCII))) return true
        input.reset()
        return ZipInputStream(input).use { zip ->
            if (zip.nextEntry?.name != RECORDS) return@use false
            val bytes = ByteArrayOutputStream()
            zip.copyLimited(bytes, MAX_RECORD_BYTES)
            careJson.decodeFromString<BackupRecords>(bytes.toString(Charsets.UTF_8.name())).version in 1..2
        }
    }

    suspend fun export(context: Context, uri: Uri, state: CareState) = withContext(Dispatchers.IO) {
        requireNotNull(context.contentResolver.openOutputStream(uri, "wt")).use { write(context, it, state) }
    }

    fun write(context: Context, output: OutputStream, state: CareState, checkActive: () -> Unit = {}) {
        val attachments = state.attachments().mapNotNull { it.localFile(context) }.distinctBy { it.name }
        val records = careJson.encodeToString(BackupRecords.serializer(), BackupRecords(2, state.copy(deviceLockEnabled = false)))
            .toByteArray(Charsets.UTF_8)
        require(records.size <= MAX_RECORD_BYTES && attachments.sumOf(File::length) + records.size <= MAX_BACKUP_BYTES) {
            "备份超出 250 MB 或记录大小上限。"
        }
        ZipOutputStream(output.buffered()).use { zip ->
            zip.putNextEntry(ZipEntry(RECORDS))
            zip.write(records)
            zip.closeEntry()
            attachments.forEach { file ->
                zip.putNextEntry(ZipEntry(ATTACHMENTS + file.name))
                file.inputStream().use { it.copyLimited(zip, MAX_ATTACHMENT_BYTES, checkActive) }
                zip.closeEntry()
            }
        }
    }

    suspend fun restore(context: Context, uri: Uri, store: CareStore, authorized: () -> Unit = {}) {
        val staged = mutableMapOf<String, File>()
        try {
            val snapshot = withContext(Dispatchers.IO) {
                val directory = attachmentDirectory(context)
                val coroutine = kotlin.coroutines.coroutineContext
                requireNotNull(context.contentResolver.openInputStream(uri)).use { source ->
                    read(source, directory, staged, coroutine::ensureActive)
                }
            }
            val restored = store.update { current ->
                authorized()
                snapshot.discardEarlySnoozes().copy(deviceLockEnabled = current.deviceLockEnabled)
            }
            val active = restored.attachments().mapNotNull { it.path }.toSet()
            withContext(Dispatchers.IO) { staged.values.filterNot { it.name in active }.forEach { it.delete() } }
        } catch (failure: Exception) {
            // Cancelled after a successful commit still leaves the files referenced by the database.
            val active = store.state.value?.attachments().orEmpty().mapNotNull { it.path }.toSet()
            withContext(Dispatchers.IO + kotlinx.coroutines.NonCancellable) {
                staged.values.filterNot { it.name in active }.forEach { it.delete() }
            }
            if (failure is CancellationException) throw failure
            throw IllegalArgumentException("备份文件无效或读取失败，本机现有记录未被覆盖。", failure)
        }
    }

    fun read(
        source: InputStream,
        directory: File,
        staged: MutableMap<String, File>,
        checkActive: () -> Unit = {},
        syncAttachments: Boolean = false,
    ): CareState {
        var snapshot: BackupRecords? = null
        var consumed = 0L
        ZipInputStream(source.buffered()).use { zip ->
            var entry = zip.nextEntry
            while (entry != null) {
                val name = entry.name
                require(!entry.isDirectory)
                val remaining = MAX_BACKUP_BYTES - consumed
                if (name == RECORDS) {
                    require(snapshot == null)
                    val output = ByteArrayOutputStream()
                    consumed += zip.copyLimited(output, minOf(remaining, MAX_RECORD_BYTES), checkActive)
                    snapshot = careJson.decodeFromString(BackupRecords.serializer(), output.toString(Charsets.UTF_8.name()))
                } else {
                    require(name.startsWith(ATTACHMENTS) && staged.size < 4_000)
                    val filename = name.removePrefix(ATTACHMENTS)
                    require(attachmentName.matches(filename) && filename !in staged)
                    val file = File.createTempFile("restored-", "." + filename.substringAfterLast('.'), directory)
                    staged[filename] = file
                    consumed += FileOutputStream(file).use { output ->
                        val size = zip.copyLimited(output, minOf(remaining, MAX_ATTACHMENT_BYTES), checkActive)
                        if (syncAttachments) output.fd.sync()
                        size
                    }
                }
                zip.closeEntry()
                entry = zip.nextEntry
            }
        }
        val backup = requireNotNull(snapshot)
        require(backup.version in 1..2)
        backup.state.checkBackup()
        return backup.state.mapAttachments { item ->
            if (item.path == null) item else item.copy(path = staged.getValue(item.path).name)
        }
    }
}

internal fun InputStream.copyLimited(target: OutputStream, limit: Long, checkActive: () -> Unit = {}): Long {
    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
    var total = 0L
    while (true) {
        checkActive()
        val count = read(buffer)
        if (count == -1) return total
        total += count
        require(total <= limit)
        target.write(buffer, 0, count)
    }
}

private fun CareState.checkBackup() {
    val medicineIds = medicines.map { it.id }.toSet()
    require(medicineIds.size == medicines.size && events.distinctBy { it.id }.size == events.size)
    require(visits.distinctBy { it.id }.size == visits.size && pickups.distinctBy { it.id }.size == pickups.size)
    require(symptoms.distinctBy { it.id }.size == symptoms.size && managementChanges.distinctBy { it.id }.size == managementChanges.size)
    val boxIds = pillBoxes.mapTo(hashSetOf()) { it.id }
    require(boxIds.size == pillBoxes.size && preparations.distinctBy { it.id }.size == preparations.size)
    require(preparationPhotos.distinctBy { it.attachment.id }.size == preparationPhotos.size &&
        preparationPhotos.all { it.boxId == null || it.boxId in boxIds })
    require(snoozeMinutes in 1..60)
    require(medicines.all { medicine ->
        val remaining = medicine.loose
        (remaining == null || remaining.signum() >= 0) &&
            (medicine.threshold == null || medicine.threshold.signum() >= 0) &&
            (medicine.plan == null || (medicine.plan.dose.signum() > 0 && medicine.plan.times.isNotEmpty() &&
                medicine.plan.dosesByTime.all { (time, dose) -> time in medicine.plan.times && dose.signum() > 0 }))
    })
    require(doses.all { (key, record) -> key == record.task.id && record.task.medicineId in medicineIds && record.autoSnoozes >= 0 })
    require(stockChanges.all { it.medicineId in medicineIds } && stockChanges.distinctBy { it.id }.size == stockChanges.size)
    require(pickups.all { pickup -> pickup.lines.all { it.medicineId in medicineIds && it.amount.signum() > 0 } })
    require(events.all { it.leadDays in 0..365 })
}
