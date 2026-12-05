package com.medicinecare.app

import android.app.KeyguardManager
import android.content.Context
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeFalse
import org.junit.Rule
import org.junit.Test

class AdminModeTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun ordinaryModeCanRecordAndManagementRequiresThePasscode() {
        val context = compose.activity
        assumeFalse(context.getSystemService(KeyguardManager::class.java).isDeviceSecure)
        assumeFalse(AdminAccess(context).configured)
        val prefs = context.getSharedPreferences("administrator", Context.MODE_PRIVATE)
        val store = CareStore.get(context)
        val originalSymptoms = runBlocking { store.load().symptoms }
        val originalAlarm = AlarmPreferences.read(context)
        val symptomText = "测试病情 ${id().take(8)}"
        try {
            compose.waitUntil(15_000) {
                compose.onAllNodesWithTag("page-TODAY").fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithTag("tab-RECORD").performClick()
            compose.onNodeWithText("记不舒服").performClick()
            compose.onNodeWithText("开始录音").assertExists()
            compose.onAllNodes(hasSetTextAction())[2].performScrollTo().performTextInput(symptomText)
            compose.onNodeWithText("保存").performClick()
            compose.waitUntil(15_000) {
                compose.onAllNodesWithText("病情详情").fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithText(symptomText).assertExists()
            compose.onNodeWithText("更正记录").assertDoesNotExist()
            compose.onNodeWithText("关闭").performClick()
            compose.onNodeWithTag("tab-LOG").performClick()
            compose.onNodeWithText(symptomText).assertExists()

            compose.onNodeWithTag("tab-SETTINGS").performClick()
            compose.onNodeWithText("添加药品").assertDoesNotExist()
            compose.onNodeWithText("管理员入口").performClick()
            val inputs = compose.onAllNodes(hasSetTextAction())
            inputs[0].performTextInput("135790")
            inputs[1].performTextInput("135790")
            compose.onNodeWithText("设置并进入").performClick()
            compose.waitUntil(45_000) {
                compose.onAllNodesWithText("添加药品").fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithText("退出管理").performClick()
            compose.onNodeWithTag("tab-SETTINGS").performClick()
            compose.onNodeWithText("添加药品").assertDoesNotExist()
            compose.onNodeWithText("管理员入口").performClick()
            compose.onAllNodes(hasSetTextAction())[0].performTextInput("000000")
            compose.onNodeWithText("进入管理").performClick()
            compose.waitUntil(45_000) {
                compose.onAllNodesWithText("管理员口令不正确。").fetchSemanticsNodes().isNotEmpty()
            }

            val beforeRecovery = runBlocking { store.load() }
            compose.onNodeWithText("忘记口令").performClick()
            val hold = compose.onNodeWithText("按住 3 秒开始重设")
            hold.performClick()
            compose.onNodeWithText("确认重设").assertDoesNotExist()
            hold.performSemanticsAction(SemanticsActions.OnLongClick)
            compose.onNodeWithText("确认重设").performClick()
            compose.onAllNodes(hasSetTextAction())[0].performTextInput("246802")
            compose.onAllNodes(hasSetTextAction())[1].performTextInput("246802")
            compose.onNodeWithText("保存新口令").performClick()
            compose.waitUntil(45_000) {
                compose.onAllNodesWithText("管理员口令已重设").fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithText("添加药品").assertDoesNotExist()
            assertEquals(beforeRecovery, runBlocking { store.load() })

            compose.onNodeWithText("管理员入口").performClick()
            compose.onAllNodes(hasSetTextAction())[0].performTextInput("135790")
            compose.onNodeWithText("进入管理").performClick()
            compose.waitUntil(45_000) {
                compose.onAllNodesWithText("管理员口令不正确。").fetchSemanticsNodes().isNotEmpty()
            }
            compose.onAllNodes(hasSetTextAction())[0].performTextInput("246802")
            compose.onNodeWithText("进入管理").performClick()
            compose.waitUntil(45_000) {
                compose.onAllNodesWithText("添加药品").fetchSemanticsNodes().isNotEmpty()
            }

            AlarmPreferences.setConfirmOnDismiss(context, false)
            AlarmPreferences.setAutoSnooze(context, AlarmAutoSnooze())
            AlarmPreferences.setVolume(context, 100)
            compose.onNodeWithText("应用设置").performClick()
            compose.waitUntil(15_000) {
                compose.onAllNodesWithText("管理员口令已重设").fetchSemanticsNodes().isEmpty()
            }
            val autoConfirm = compose.onNodeWithText("关闭服药闹钟时确认服药").performScrollTo()
            autoConfirm.assertIsOff().performTouchInput { click() }
            compose.waitUntil(10_000) { AlarmPreferences.read(context).confirmOnDismiss }
            autoConfirm.assertIsOn().performScrollTo().performTouchInput { click() }
            compose.waitUntil(10_000) { !AlarmPreferences.read(context).confirmOnDismiss }
            autoConfirm.assertIsOff()

            compose.onNodeWithText("闹钟超时后自动延后").performScrollTo().assertIsOff().performClick()
            compose.waitUntil(10_000) { AlarmPreferences.read(context).autoSnooze.enabled }
            compose.onNodeWithText("自动 15 分钟").performScrollTo().performClick()
            compose.waitUntil(10_000) { AlarmPreferences.read(context).autoSnooze.minutes == 15 }
            assertEquals(1, AlarmPreferences.read(context).autoSnooze.limit)
            compose.onNodeWithContentDescription("应用闹钟音量").performScrollTo()
                .performSemanticsAction(SemanticsActions.SetProgress) { it(35f) }
            compose.waitUntil(10_000) { AlarmPreferences.read(context).volumePercent == 35 }
        } finally {
            runBlocking { store.update { it.copy(symptoms = originalSymptoms) } }
            AlarmPreferences.setConfirmOnDismiss(context, originalAlarm.confirmOnDismiss)
            AlarmPreferences.setAutoSnooze(context, originalAlarm.autoSnooze)
            AlarmPreferences.setVolume(context, originalAlarm.volumePercent)
            prefs.edit().clear().apply()
        }
    }
}
