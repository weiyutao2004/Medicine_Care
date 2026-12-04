package com.medicinecare.app

import android.app.KeyguardManager
import android.content.Context
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performScrollTo
import kotlinx.coroutines.runBlocking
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
        } finally {
            runBlocking { store.update { it.copy(symptoms = originalSymptoms) } }
            prefs.edit().clear().apply()
        }
    }
}
