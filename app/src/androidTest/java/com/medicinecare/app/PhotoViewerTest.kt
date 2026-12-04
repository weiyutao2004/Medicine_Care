package com.medicinecare.app

import android.graphics.Point
import android.os.Build
import android.provider.MediaStore
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.time.LocalDateTime

class PhotoViewerTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test
    @Suppress("DEPRECATION")
    fun opensFullScreenSwipesAtFitAndSavesTheSelectedOriginal() {
        assumeTrue(Build.VERSION.SDK_INT >= 29)
        val context = compose.activity.applicationContext
        val resolver = context.contentResolver
        val album = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        val prefix = "PhotoViewer-${id().take(8)}"
        val name = "$prefix.png"
        val source = File.createTempFile("photo-test-", ".media", attachmentDirectory(context))
        val bytes = context.resources.openRawResource(R.raw.example_visit_photo).use { it.readBytes() }
        source.writeBytes(bytes)
        val symptom = Symptom(at = LocalDateTime.now(), notes = "相册测试记录", attachments = listOf(
            Attachment(name = "第一张照片", kind = AttachmentKind.PHOTO),
            Attachment(name = name, kind = AttachmentKind.PHOTO, path = source.name),
        ))
        val store = CareStore.get(context)
        try {
            runBlocking { store.update { it.saveSymptom(symptom) } }
            compose.waitUntil(15_000) {
                compose.onAllNodesWithTag("page-TODAY").fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithTag("tab-LOG").performTouchInput { click() }
            compose.onNodeWithText("病情").performTouchInput { click() }
            compose.onNodeWithText("查看详情").performScrollTo().performTouchInput { click() }
            compose.onNodeWithText("查看照片 · 第一张照片").performScrollTo().performTouchInput { click() }
            val viewer = compose.onNodeWithTag("photo-viewer").assertIsDisplayed()
            val screen = Point().also { compose.activity.windowManager.defaultDisplay.getRealSize(it) }
            assertEquals(screen.x, viewer.fetchSemanticsNode().size.width)
            assertEquals(screen.y, viewer.fetchSemanticsNode().size.height)
            compose.onNodeWithText("1 / 2").assertIsDisplayed()

            val pager = compose.onNodeWithTag("photo-pager")
            val fullScreenPhoto = hasContentDescription("第一张照片") and hasAnyAncestor(hasTestTag("photo-pager"))
            compose.waitUntil(15_000) {
                compose.onAllNodes(fullScreenPhoto).fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNode(fullScreenPhoto).assertIsDisplayed().performTouchInput { doubleClick() }
            pager.performTouchInput { swipeLeft() }
            compose.onNodeWithText("1 / 2").assertIsDisplayed()
            pager.performTouchInput { doubleClick() }
            pager.performTouchInput { swipeLeft() }
            compose.onNodeWithText("2 / 2").assertIsDisplayed()

            pager.performTouchInput { click() }
            compose.waitUntil(5_000) {
                compose.onAllNodesWithText("保存到相册").fetchSemanticsNodes().isEmpty()
            }
            pager.performTouchInput { click() }
            compose.waitUntil(5_000) {
                compose.onAllNodesWithText("保存到相册").fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithText("保存到相册").performTouchInput { click() }
            compose.waitUntil(15_000) {
                compose.onAllNodesWithText("已保存到相册").fetchSemanticsNodes().isNotEmpty()
            }

            val columns = arrayOf(MediaStore.Images.Media._ID, MediaStore.Images.Media.DISPLAY_NAME,
                MediaStore.Images.Media.MIME_TYPE, MediaStore.Images.Media.RELATIVE_PATH, MediaStore.Images.Media.IS_PENDING)
            val exported = requireNotNull(resolver.query(album, columns,
                "${MediaStore.Images.Media.DISPLAY_NAME} = ?", arrayOf("$prefix.webp"), null)).use {
                check(it.moveToFirst()) { "Saved photo was not available in MediaStore" }
                assertEquals("image/webp", it.getString(2))
                assertEquals("Pictures/$PHOTO_ALBUM", it.getString(3).trimEnd('/'))
                assertEquals(0, it.getInt(4))
                android.content.ContentUris.withAppendedId(album, it.getLong(0))
            }
            assertArrayEquals(bytes, resolver.openInputStream(exported)?.use { it.readBytes() })
            compose.onNodeWithContentDescription("返回记录").performTouchInput { click() }
            compose.onNodeWithTag("photo-viewer").assertDoesNotExist()
            compose.onNodeWithText("病情详情").assertIsDisplayed()
            assertArrayEquals(bytes, source.readBytes())
        } finally {
            resolver.delete(album, "${MediaStore.Images.Media.DISPLAY_NAME} LIKE ?", arrayOf("$prefix%"))
            runBlocking { store.update { state -> state.copy(symptoms = state.symptoms.filterNot { it.id == symptom.id }) } }
            source.delete()
        }
    }
}
