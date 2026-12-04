package com.medicinecare.app

import android.net.Uri
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import java.io.File

class PhotoExportTest {
    @Test
    fun repeatedSavesKeepBothOriginalCopiesInTheAlbum() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val source = File.createTempFile("album-test-", ".media", attachmentDirectory(context))
        val original = context.resources.openRawResource(R.drawable.example_visit_photo).use { it.readBytes() }
        source.writeBytes(original)
        val attachment = Attachment(name = "相册导出-${id().take(8)}.jpg", kind = AttachmentKind.PHOTO, path = source.name)
        val copies = mutableListOf<Uri>()
        try {
            copies += savePhotoToAlbum(context, attachment)
            copies += savePhotoToAlbum(context, attachment)
            assertNotEquals(copies[0], copies[1])
            for (copy in copies) {
                assertArrayEquals(original, context.contentResolver.openInputStream(copy)?.use { it.readBytes() })
            }
            assertArrayEquals(original, source.readBytes())
        } finally {
            copies.forEach { context.contentResolver.delete(it, null, null) }
            source.delete()
        }
    }
}
