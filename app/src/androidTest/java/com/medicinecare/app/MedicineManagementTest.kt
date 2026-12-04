package com.medicinecare.app

import android.app.KeyguardManager
import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assume.assumeFalse
import org.junit.Rule
import org.junit.Test
import java.math.BigDecimal
import java.time.LocalDateTime

class MedicineManagementTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun managementCanSkipAndDeleteWhileStockAndHistoryRemainReadable() {
        val context = compose.activity
        assumeFalse(context.getSystemService(KeyguardManager::class.java).isDeviceSecure)
        assumeFalse(AdminAccess(context).configured)
        val prefs = context.getSharedPreferences("administrator", Context.MODE_PRIVATE)
        val store = CareStore.get(context)
        val original = runBlocking { store.load() }
        check(original.attachments().isEmpty()) { "Run this test on an installation without personal attachments." }
        val now = LocalDateTime.now().withSecond(0).withNano(0)
        val medication = Medicine(name = "库存测试药", unit = "片", packaging = Packaging(6, 2),
            plan = Plan(dose = BigDecimal.ONE, times = listOf(now.toLocalTime()), start = now.toLocalDate()))
        val stock = StockCount(SealedStock(1, 1), BigDecimal("0.5"))
        val seeded = CareState(medicines = listOf(medication), remindersEnabled = false).countStock(medication.id, stock, now)
        try {
            runBlocking { store.update { seeded } }
            compose.waitUntil(15_000) {
                compose.onAllNodesWithText("库存测试药 · 1 片").fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithText("跳过").assertDoesNotExist()
            compose.onNodeWithText("稍后提醒").performScrollTo().assertIsDisplayed()
            tab("RECORD")
            compose.onNodeWithText("18.5 片").performScrollTo().assertIsDisplayed()
            compose.onNodeWithText("1 盒 · 1 板 · 散装 1/2 片").performScrollTo().assertIsDisplayed()
            compose.onNodeWithText("删除药品").assertDoesNotExist()

            tab("SETTINGS")
            tap("管理员入口")
            compose.onAllNodes(hasSetTextAction())[0].performTextInput("135790")
            compose.onAllNodes(hasSetTextAction())[1].performTextInput("135790")
            tap("设置并进入", scroll = false)
            compose.waitUntil(45_000) { compose.onAllNodesWithText("添加药品").fetchSemanticsNodes().isNotEmpty() }
            tap("就医安排")
            compose.onNodeWithText("添加配药").assertIsDisplayed()
            compose.onNodeWithText("添加取药").assertDoesNotExist()
            tab("RECORD")
            tap("补记服药")
            compose.onNodeWithText("选择要补记的药").assertIsDisplayed()
            tap("关闭", scroll = false)
            tab("TODAY")
            tap("跳过")
            compose.waitUntil(10_000) { store.state.value?.doses?.values?.singleOrNull()?.status == DoseStatus.SKIPPED }
            assertEquals(seeded.stockChanges, store.state.value?.stockChanges)
            tab("SETTINGS")
            tap("药品与计划")
            tap("删除药品")
            tap("取消", scroll = false)
            assertFalse(store.state.value!!.medicine(medication.id).deleted)
            tap("删除药品")
            tap("确认删除", scroll = false)
            compose.waitUntil(10_000) { store.state.value?.medicine(medication.id)?.deleted == true }
            compose.onNodeWithText(medication.name).assertDoesNotExist()

            tab("RECORD")
            compose.onNodeWithText(medication.name).assertDoesNotExist()
            compose.onNodeWithText("暂无药品库存").performScrollTo().assertIsDisplayed()
            tab("LOG")
            tap("服药")
            compose.onNodeWithText("已跳过").assertIsDisplayed()
            tap("查看详情")
            compose.onNodeWithText("药品已删除").assertIsDisplayed()
        } finally {
            runBlocking { store.update { original } }
            prefs.edit().clear().apply()
        }
    }

    private fun tap(label: String, scroll: Boolean = true) {
        val button = compose.onNodeWithText(label)
        if (scroll) button.performScrollTo()
        button.performTouchInput { click() }
    }

    private fun tab(id: String) {
        compose.onNodeWithTag("tab-$id").performTouchInput { click() }
    }
}
