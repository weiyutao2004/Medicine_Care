package com.medicinecare.app

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.view.KeyEvent
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.time.Instant
import java.time.LocalDateTime

class SharedArchiveUiTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun canImportAnEncryptedDocumentAndReadVisitMediaAndStockFromSettings() {
        val context = compose.activity
        val repository = SharedArchiveRepository(context)
        val password = "example-shared-phrase-2026"
        val info = SharedArchiveInfo(id(), 1, "家庭测试档案", Instant.parse("2026-12-04T01:00:00Z").toEpochMilli(), "Asia/Singapore")
        val photo = File.createTempFile("viewer-source-photo-", ".media", attachmentDirectory(context))
        val audio = File.createTempFile("viewer-source-audio-", ".media", attachmentDirectory(context))
        context.resources.openRawResource(R.raw.example_visit_photo).use { source -> photo.outputStream().use { source.copyTo(it) } }
        context.resources.openRawResource(R.raw.example_visit).use { source -> audio.outputStream().use { source.copyTo(it) } }
        val state = exampleState(LocalDateTime.of(2026, 12, 4, 9, 0))
        val visit = state.visits.single().copy(hospital = "异地测试诊所", attachments = listOf(
            Attachment(name = "异地照片", kind = AttachmentKind.PHOTO, path = photo.name),
            Attachment(name = "异地录音", kind = AttachmentKind.AUDIO, path = audio.name),
        ))
        val file = runBlocking { createExchange(context, info, password.toCharArray(), state.saveVisit(visit)) }
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val monitor = instrumentation.addMonitor(IntentFilter(Intent.ACTION_OPEN_DOCUMENT),
            Instrumentation.ActivityResult(Activity.RESULT_OK, Intent().setData(Uri.fromFile(file))), true)
        try {
            compose.waitUntil(20_000) { compose.onAllNodesWithTag("page-TODAY").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("tab-SETTINGS").performTouchInput { click() }
            tap("异地档案")
            tap("导入加密备份")
            compose.waitUntil(15_000) { compose.onAllNodesWithText("解密共享备份").fetchSemanticsNodes().isNotEmpty() }
            compose.onNode(hasSetTextAction()).performTextInput(password)
            tap("解密并导入")
            compose.waitUntil(30_000) { compose.onAllNodesWithText(info.displayName).fetchSemanticsNodes().isNotEmpty() }
            tap("查看档案")
            compose.onNodeWithText("只读档案").assertIsDisplayed()
            compose.onNode(hasText("数据截至 2026-12-04 09:00（备份时区）") and hasAnyAncestor(isDialog()))
                .assertIsDisplayed()
            tap("就诊")
            tap("查看详情")
            compose.onNodeWithText("就诊详情").assertIsDisplayed()
            compose.onNodeWithText("更正就诊").assertDoesNotExist()
            tap("查看照片 · 异地照片")
            compose.waitUntil(15_000) { compose.onAllNodesWithTag("photo-viewer").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("photo-viewer").assertIsDisplayed()
            compose.onNodeWithContentDescription("返回记录").performTouchInput { click() }
            tap("播放录音 · 异地录音")
            val play = hasText("播放") and hasClickAction() and isEnabled()
            compose.waitUntil(15_000) { compose.onAllNodes(play).fetchSemanticsNodes().isNotEmpty() }
            compose.onNode(play).assertIsDisplayed()
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            compose.onNodeWithTag("archive-page-库存").performScrollTo().performTouchInput { click() }
            compose.onNodeWithText("药品库存").performScrollTo().assertIsDisplayed()
            compose.onNodeWithText("排序").assertDoesNotExist()
        } finally {
            instrumentation.removeMonitor(monitor)
            runBlocking { repository.remove(info.sourceId) }
            file.delete()
            photo.delete()
            audio.delete()
        }
    }

    private fun tap(label: String) {
        compose.onNodeWithText(label).performScrollTo().performTouchInput { click() }
    }
}
