package com.medicinecare.app

import android.app.KeyguardManager
import android.content.Context
import android.net.Uri
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeFalse
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDateTime
import java.time.LocalTime
import javax.net.ssl.HttpsURLConnection

class SharedArchiveUiTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun canReadImportedVisitMediaAndStockFromSettings() {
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
        try {
            runBlocking { repository.import(Uri.fromFile(file), password.toCharArray()) }
            compose.waitUntil(20_000) { compose.onAllNodesWithTag("page-TODAY").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("tab-SETTINGS").performTouchInput { click() }
            tap("异地档案")
            compose.waitUntil(30_000) { compose.onAllNodesWithText(info.displayName).fetchSemanticsNodes().isNotEmpty() }
            tap("查看档案")
            compose.waitUntil(15_000) { compose.onAllNodesWithText("只读档案").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("只读档案").assertIsDisplayed()
            compose.onNode(hasText("数据截至 2026-12-04 09:00（备份时区）") and hasAnyAncestor(isDialog()))
                .assertIsDisplayed()
            compose.onNodeWithTag("archive-page-库存").performScrollTo().performTouchInput { click() }
            compose.onNodeWithText("药品库存").performScrollTo().assertIsDisplayed()
            compose.onNodeWithText("排序").assertDoesNotExist()
            compose.onNodeWithTag("archive-page-日志").performScrollTo().performTouchInput { click() }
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
        } finally {
            runBlocking { repository.remove(info.sourceId) }
            file.delete()
            photo.delete()
            audio.delete()
        }
    }

    @Test
    fun switchesReadOnlyProfilesAndRefreshesInPlaceBeforeReturningToOwnToday() {
        val context = compose.activity
        assumeFalse(context.getSystemService(KeyguardManager::class.java).isDeviceSecure)
        assumeFalse(AdminAccess(context).configured)
        val prefs = context.getSharedPreferences("administrator", Context.MODE_PRIVATE)
        val store = CareStore.get(context)
        val original = runBlocking { store.load() }
        check(original.attachments().isEmpty()) { "Use an installation without personal attachments." }
        val repository = SharedArchiveRepository(context)
        val backupAt = Instant.parse("2026-12-03T17:00:00Z")
        val snapshotTime = LocalDateTime.of(2026, 12, 4, 1, 0)
        val first = SharedArchiveInfo(id(), 1, "妈妈档案", backupAt.toEpochMilli(), "Asia/Singapore")
        val manualSecond = first.copy(sourceId = id(), displayName = "爸爸档案")
        val password = "example-shared-phrase-2026"
        val remoteMedicine = Medicine(name = "妈妈的药", unit = "片", stock = BigDecimal.TEN,
            plan = Plan(dose = BigDecimal.ONE, times = listOf(LocalTime.of(0, 30)), start = snapshotTime.toLocalDate()))
        val own = CareState(medicines = listOf(remoteMedicine.copy(name = "自己的药", plan = null)), remindersEnabled = false)
        val second = CareState(medicines = listOf(remoteMedicine.copy(id = id(), name = "爸爸的药")), remindersEnabled = false)
        val photo = File.createTempFile("archive-perspective-photo-", ".media", attachmentDirectory(context))
        context.resources.openRawResource(R.raw.example_visit_photo).use { source -> photo.outputStream().use { source.copyTo(it) } }
        val firstState = CareState(medicines = listOf(remoteMedicine), remindersEnabled = false, visits = listOf(
            Visit(date = snapshotTime.toLocalDate(), hospital = "妈妈的诊所", department = "内科", notes = "复查", advice = "",
                attachments = listOf(Attachment(name = "妈妈的照片", kind = AttachmentKind.PHOTO, path = photo.name))),
        ))
        val arguments = InstrumentationRegistry.getArguments()
        val relayUrl = arguments.getString("relayUrl")
        val publishCode = arguments.getString("relayPublishCode")
        val ca = arguments.getString("relayTestCertificate")
        val sender = if (relayUrl != null && publishCode != null && ca != null) RelayFixtureProfile(context) else null
        val publisher = sender?.let(::ArchiveSyncRepository)
        val receiver = ArchiveSyncRepository(context)
        val originalTls = HttpsURLConnection.getDefaultSSLSocketFactory()
        val temporaryFiles = mutableListOf<File>()
        var pairedSource: String? = null
        suspend fun importSample(info: SharedArchiveInfo, snapshot: CareState) {
            val backup = createExchange(context, info, password.toCharArray(), snapshot)
            temporaryFiles += backup
            repository.import(Uri.fromFile(backup), password.toCharArray())
        }

        try {
            if (sender != null) HttpsURLConnection.setDefaultSSLSocketFactory(relayFixtureSocketFactory(requireNotNull(ca)))
            runBlocking {
                importSample(first, firstState)
                if (publisher == null) {
                    importSample(manualSecond, second)
                } else {
                    publisher.configure(requireNotNull(relayUrl), requireNotNull(publishCode), manualSecond.displayName)
                    val source = receiver.join(ArchivePairing.parseQr(publisher.issueInvite().qr), "测试手机")
                    pairedSource = source
                    store.update { second }
                    publisher.upload()
                    receiver.refresh(source)
                }
                store.update { own }
            }
            waitFor(hasTestTag("page-TODAY"))
            tab("SETTINGS")
            tap("管理员入口")
            compose.onAllNodes(hasSetTextAction())[0].performTextInput("135790")
            compose.onAllNodes(hasSetTextAction())[1].performTextInput("135790")
            compose.onNodeWithText("设置并进入").performClick()
            waitFor(hasText("切换用户"))
            tap("切换用户")
            waitFor(hasText(first.displayName))
            tap(first.displayName)
            waitFor(hasTestTag("archive-perspective-title"))
            compose.onNodeWithTag("archive-perspective-title").assertTextEquals("妈妈档案")
            compose.onNodeWithText("只读档案").assertIsDisplayed()
            compose.onNodeWithText("12月4日的用药情况").performScrollTo().assertIsDisplayed()
            compose.onNodeWithText("数据截至 2026-12-04 01:00（备份时区）").assertIsDisplayed()
            compose.onNodeWithText("备份时待确认").assertExists()
            compose.onNode(hasText("已服用") and hasClickAction()).assertDoesNotExist()
            compose.onNodeWithText("稍后提醒").assertDoesNotExist()
            compose.onNodeWithText("跳过").assertDoesNotExist()
            val model = ViewModelProvider(context)[CareViewModel::class.java]
            compose.runOnIdle { model.respondToDose(firstState.tasksOn(snapshotTime.toLocalDate()).single(), postpone = true) }
            compose.waitUntil(15_000) { model.error?.contains("只读档案") == true }
            compose.runOnIdle { model.clearError() }
            assertEquals(own, runBlocking { store.load() })

            tab("RECORD")
            tap("就诊")
            tap("查看详情")
            compose.onNode(hasText("妈妈的诊所") and hasAnyAncestor(isDialog())).assertIsDisplayed()
            compose.onNodeWithText("更正就诊").assertDoesNotExist()
            tap("查看照片 · 妈妈的照片")
            waitFor(hasTestTag("photo-viewer"))
            compose.onNodeWithContentDescription("返回记录").performClick()
            compose.onNodeWithText("关闭").performClick()
            tab("SETTINGS")
            tap("切换用户")
            waitFor(hasText(manualSecond.displayName))
            tap(manualSecond.displayName)
            waitFor(hasTestTag("archive-perspective-title") and hasText("爸爸档案"))
            tab("INVENTORY")
            compose.onNodeWithText("爸爸的药").performScrollTo().assertIsDisplayed()
            compose.onNodeWithText("妈妈的药").assertDoesNotExist()
            compose.onNodeWithText("自己的药").assertDoesNotExist()
            compose.onNodeWithText("排序").assertDoesNotExist()
            if (publisher != null) {
                runBlocking {
                    val updated = second.copy(medicines = second.medicines.map { it.copy(stock = BigDecimal("16")) })
                    store.update { updated }
                    publisher.upload()
                    store.update { own }
                }
                waitFor(hasText("刷新档案"))
                compose.onNodeWithText("刷新档案").performClick()
                waitFor(hasText("16 片"))
                compose.onNodeWithTag("page-INVENTORY").assertIsDisplayed()
                compose.onNodeWithTag("archive-perspective-title").assertTextEquals("爸爸档案")
            }

            tab("SETTINGS")
            tap("退出管理")
            compose.onNodeWithTag("archive-perspective-title").assertDoesNotExist()
            compose.onNodeWithTag("page-TODAY").assertIsDisplayed()
            tab("INVENTORY")
            compose.onNodeWithText("自己的药").performScrollTo().assertIsDisplayed()
            tab("SETTINGS")
            compose.onNodeWithText("管理员入口").assertIsDisplayed()
            assertEquals(own, runBlocking { store.load() })
        } finally {
            runBlocking {
                store.update { original }
                repository.remove(first.sourceId)
                repository.remove(manualSecond.sourceId)
                pairedSource?.let { receiver.forget(it, removeLocalCopy = true) }
                publisher?.overview()?.publisher?.let { publisher.endPublishing(it.address, it.shareId) {} }
            }
            sender?.clean()
            HttpsURLConnection.setDefaultSSLSocketFactory(originalTls)
            prefs.edit().clear().apply()
            temporaryFiles.forEach(File::delete)
            photo.delete()
        }
    }

    private fun waitFor(matcher: SemanticsMatcher) {
        compose.waitUntil(30_000) { compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun tab(name: String) {
        compose.onNodeWithTag("tab-$name").performTouchInput { click() }
    }

    private fun tap(label: String) {
        compose.onNodeWithText(label).performScrollTo().performTouchInput { click() }
    }
}
