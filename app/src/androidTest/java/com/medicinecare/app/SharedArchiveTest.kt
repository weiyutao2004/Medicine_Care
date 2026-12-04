package com.medicinecare.app

import android.content.Context
import android.net.Uri
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDateTime

class SharedArchiveTest {
    @Test
    fun fullBackupCanBeMovedAndUpdatedWhileInvalidFilesPreserveBothArchives() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val recipientFolder = File(context.cacheDir, "recipient-${id()}")
        val receiver = SharedArchiveRepository(context, recipientFolder)
        val photo = File.createTempFile("share-test-photo-", ".media", attachmentDirectory(context))
        val audio = File.createTempFile("share-test-audio-", ".m4a", attachmentDirectory(context))
        val sender = CareStore.get(context)
        val original = sender.load()
        val password = "周五晚上的共享口令-2026".toCharArray()
        val now = LocalDateTime.of(2026, 12, 4, 8, 0)
        val newestTime = Instant.parse("2026-12-04T01:00:00Z").toEpochMilli()
        val sharedPhoto = Attachment(name = "诊所照片", kind = AttachmentKind.PHOTO, path = photo.name)
        val sharedAudio = Attachment(name = "诊所录音", kind = AttachmentKind.AUDIO, path = audio.name)
        // Exercise multiple AEAD segments with bytes that do not compress to a small ZIP.
        photo.writeBytes(java.util.Random(17).let { random -> ByteArray(180_000).also(random::nextBytes) })
        audio.writeBytes(byteArrayOf(3, 1, 4, 1, 5))
        val example = exampleState(now)
        val visit = example.visits.single().copy(attachments = listOf(sharedPhoto, sharedAudio))
        val medication = example.medicines.first().copy(attachments = listOf(sharedPhoto.copy(id = id())))
        val initial = example.saveMedicine(medication).saveVisit(visit).copy(remindersEnabled = false)
        val info = SharedArchiveInfo(id(), 1, "长辈用药档案", newestTime, "Asia/Singapore")
        try {
            val first = createExchange(context, info, password, initial)
            val secondState = initial.take(initial.tasksOn(now.toLocalDate()).first(), BigDecimal.ONE, now, now)
            val second = createExchange(context, info.copy(revision = 2, generatedAt = newestTime + 60_000), password, secondState)
            val another = createExchange(context, info.copy(sourceId = id(), displayName = "另一人的档案"), password, initial)
            try {
                assertFalse(first.readBytes().toString(Charsets.UTF_8).contains("长辈用药档案"))
                assertEquals(ArchiveImportResult.ADDED, receiver.import(Uri.fromFile(first), password))
                val decoded = receiver.open(info.sourceId)
                assertEquals("2026-12-04 09:00", decoded.info.timeLabel())
                assertEquals(initial.medicines.map { it.stock }, decoded.state.medicines.map { it.stock })
                val copied = decoded.state.visits.single().attachments
                assertArrayEquals(photo.readBytes(), copied[0].localFile(context, decoded.attachments)?.readBytes())
                assertArrayEquals(audio.readBytes(), copied[1].localFile(context, decoded.attachments)?.readBytes())
                assertFalse(copied[0].localFile(context)!!.exists())
                assertEquals(ArchiveImportResult.ALREADY_CURRENT, receiver.import(Uri.fromFile(first), password))
                assertEquals(ArchiveImportResult.ADDED, receiver.import(Uri.fromFile(another), password))
                assertEquals(ArchiveImportResult.UPDATED, receiver.import(Uri.fromFile(second), password))
                assertEquals(2, receiver.list().size)
                assertEquals(secondState.doses, receiver.open(info.sourceId).state.doses)
                assertFalse(decoded.attachments.exists())
                val badPassword = "incorrect-shared-password".toCharArray()
                assertTrue(runCatching { receiver.import(Uri.fromFile(second), badPassword) }.isFailure)
                assertTrue(runCatching { receiver.import(Uri.fromFile(first), password) }.isFailure)
                val damaged = second.readBytes().also { it[it.lastIndex] = (it.last().toInt() xor 1).toByte() }
                assertTrue(runCatching { receiver.import(password) { damaged.inputStream() } }.isFailure)
                assertTrue(runCatching { receiver.import(password) { damaged.copyOf(damaged.size - 10).inputStream() } }.isFailure)
                assertEquals(2L, receiver.open(info.sourceId).info.revision)
                assertEquals(secondState.doses, receiver.open(info.sourceId).state.doses)
                assertEquals(original, sender.load())
                receiver.remove(info.sourceId)
                assertEquals(1, receiver.list().size)
            } finally {
                first.delete()
                second.delete()
                another.delete()
            }
        } finally {
            recipientFolder.deleteRecursively()
            photo.delete()
            audio.delete()
            password.fill('\u0000')
        }
    }
}

internal suspend fun createExchange(context: Context, info: SharedArchiveInfo, password: CharArray, state: CareState): File {
    val file = File.createTempFile("handoff-", ".mcare", context.cacheDir)
    try {
        file.outputStream().use { output ->
            writeSharedArchive(output, info, password) { CareBackup.write(context, it, state) }
        }
        return file
    } catch (failure: Exception) {
        file.delete()
        throw failure
    }
}
