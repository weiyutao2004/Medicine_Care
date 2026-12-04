package com.medicinecare.app

import android.net.Uri
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File
import java.time.LocalDateTime

class CarePersistenceTest {
    @Test
    fun zipRestoreRecoversRecordedStockAndVisitAttachments() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val store = CareStore.get(context)
        val original = store.load()
        val timestamp = LocalDateTime.of(2026, 12, 3, 8, 15)
        val local = File.createTempFile("instrumentation-", ".media", attachmentDirectory(context))
        local.writeBytes(byteArrayOf(1, 2, 3))
        val example = exampleState(timestamp)
        val visit = example.visits.single()
        val photo = Attachment(name = "测试附件", kind = AttachmentKind.PHOTO, path = local.name)
        val medicine = example.medicines.first().copy(attachments = listOf(photo.copy(id = id())))
        val pickup = Pickup(date = timestamp.toLocalDate(), location = "药房",
            lines = listOf(PickupLine(medicine.id, java.math.BigDecimal.ONE)),
            attachments = listOf(photo.copy(id = id())))
        val snapshot = example.copy(remindersEnabled = false)
            .saveMedicine(medicine)
            .saveVisit(visit.copy(attachments = listOf(photo)))
            .receive(pickup, timestamp)
            .saveSymptom(Symptom(at = timestamp, notes = "测试病情", attachments = listOf(photo.copy(id = id()))))
        val backup = File.createTempFile("care-backup-", ".zip", context.cacheDir)
        try {
            store.update { snapshot }
            store.exportBackup(Uri.fromFile(backup))
            store.update { CareState(remindersEnabled = false) }
            CareBackup.restore(context, Uri.fromFile(backup), store)
            val restored = store.load()
            assertEquals(snapshot.medicines.map { it.name }, restored.medicines.map { it.name })
            assertEquals(snapshot.medicines.map { it.stock }, restored.medicines.map { it.stock })
            assertEquals(4, restored.attachments().size)
            assertEquals(1, restored.attachments().map { it.path }.distinct().size)
            restored.attachments().forEach {
                assertEquals(listOf<Byte>(1, 2, 3), it.localFile(context)?.readBytes()?.toList())
            }
            assertEquals(snapshot.stockChanges, restored.stockChanges)
            val recovered = restored.visits.single().attachments.single()
            assertEquals("测试附件", recovered.name)
            assertEquals(listOf<Byte>(1, 2, 3), recovered.localFile(context)?.readBytes()?.toList())
        } finally {
            store.update { original }
            backup.delete()
            local.delete()
        }
        Unit
    }
}
