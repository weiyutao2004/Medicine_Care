package com.medicinecare.app

import android.app.KeyguardManager
import android.content.Context
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Rule
import org.junit.Test
import java.math.BigDecimal
import java.time.LocalDate
import java.time.LocalTime

class PreparationUiTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val at = LocalTime.of(8, 0)

    @Test
    fun bothEntrancesCanRecordPreparationAndLeaveInventoryAlone() {
        val store = CareStore.get(compose.activity)
        val original = runBlocking { store.load() }
        check(original.attachments().isEmpty()) { "Use a test installation without personal attachments." }
        val medicine = Medicine(name = "分药测试甲", unit = "片", stock = BigDecimal("35"),
            plan = Plan(dose = BigDecimal("0.5"), times = listOf(at), start = LocalDate.now()))
        try {
            runBlocking { store.update { CareState(medicines = listOf(medicine), remindersEnabled = false) } }
            waitFor(hasTestTag("page-TODAY"))
            tab("PREPARATION")
            compose.onNodeWithText("1/2").performScrollTo().assertIsDisplayed()
            compose.onNodeWithText("导出 CSV").performScrollTo().assertIsDisplayed()
            compose.onNodeWithText("分享分药表").assertExists()
            compose.onNodeWithText("添加药盒").assertDoesNotExist()
            tap("记录分药")
            tap("保存", scroll = false)
            waitFor(hasText("分药记录") and hasAnyAncestor(isDialog()))
            tap("关闭", scroll = false)
            assertEquals(null, store.state.value?.preparations?.single()?.days)

            tab("RECORD")
            tap("记录分药")
            val fields = compose.onAllNodes(hasSetTextAction() and hasAnyAncestor(isDialog()))
            fields[0].performTextInput("3")
            fields[1].performTextInput("测试备注")
            tap("保存", scroll = false)
            waitFor(hasText("分了 3 天的药") and hasAnyAncestor(isDialog()))
            tap("关闭", scroll = false)
            assertEquals(medicine.stock, store.state.value?.medicine(medicine.id)?.stock)
            assertEquals(emptyList<StockChange>(), store.state.value?.stockChanges)

            tab("LOG")
            compose.onNode(hasText("分药") and hasAnyAncestor(hasTestTag("page-LOG")) and hasClickAction())
                .performScrollTo().performClick()
            compose.onNodeWithText("分了 3 天的药 · 测试备注").performScrollTo().assertIsDisplayed()
        } finally {
            runBlocking { store.update { original } }
        }
    }

    @Test
    fun aSavedBoxDisplaysItsDoseAndNeedsThePasswordToDelete() {
        val context = compose.activity
        assumeFalse(context.getSystemService(KeyguardManager::class.java).isDeviceSecure)
        assumeFalse(AdminAccess(context).configured)
        val prefs = context.getSharedPreferences("administrator", Context.MODE_PRIVATE)
        val store = CareStore.get(context)
        val original = runBlocking { store.load() }
        check(original.attachments().isEmpty()) { "Use a test installation without personal attachments." }
        val medicine = Medicine(name = "药盒测试药", unit = "片",
            plan = Plan(dose = BigDecimal("0.25"), times = listOf(at), start = LocalDate.now()))
        try {
            runBlocking { store.update { CareState(medicines = listOf(medicine), remindersEnabled = false) } }
            waitFor(hasTestTag("page-TODAY"))
            tab("SETTINGS")
            tap("管理员入口")
            val model = compose.runOnIdle {
                ViewModelProvider(context)[CareViewModel::class.java].apply {
                    enterAdmin("135790", "135790", ownerVerified = true)
                }
            }
            compose.waitUntil(60_000) { model.isAdmin || model.authError != null }
            assertTrue(model.authError ?: "Administrator setup did not complete", model.isAdmin)
            tab("PREPARATION")
            tap("添加药盒")
            compose.onAllNodes(hasSetTextAction() and hasAnyAncestor(isDialog()))[0].performTextReplacement("测试药盒")
            compose.onNodeWithTag("pill-box-time-08:00").performScrollTo().performClick().assertIsSelected()
            compose.onNodeWithTag("pill-box-slot-0").performScrollTo().performClick()
            tap("保存", scroll = false)
            compose.waitUntil(15_000) { model.sheet == null && store.state.value?.pillBoxes?.size == 1 }
            val box = requireNotNull(store.state.value).pillBoxes.single()
            assertEquals(at, box.slots.first().time)
            assertEquals(listOf("药盒测试药 · 1/4 片"), box.slots.first().contents)
            runBlocking {
                store.update {
                    it.saveMedicine(medicine.copy(plan = medicine.plan!!.copy(dose = BigDecimal("0.5"))))
                }
            }
            assertEquals(box, store.state.value?.pillBoxes?.single())
            // Bring the whole card into view vertically before checking the first column of its horizontal grid.
            compose.onNodeWithText("编辑药盒").performScrollTo().assertIsDisplayed()
            compose.onNode(hasText("药盒测试药 · 1/4 片") and hasAnyAncestor(hasTestTag("pill-box-${box.id}")))
                .assertIsDisplayed()
            tap("删除药盒")
            compose.onNodeWithTag("permanent-action-password").performTextReplacement("135790")
            tap("确认删除", scroll = false)
            compose.waitUntil(15_000) { store.state.value?.pillBoxes?.isEmpty() == true }
            compose.onNodeWithText("测试药盒").assertDoesNotExist()
        } finally {
            runBlocking { store.update { original } }
            prefs.edit().clear().apply()
        }
    }

    private fun waitFor(matcher: SemanticsMatcher) {
        compose.waitUntil(30_000) { compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun tap(label: String, scroll: Boolean = true) {
        val button = compose.onNode(hasText(label) and hasClickAction())
        if (scroll) button.performScrollTo()
        button.performClick()
    }

    private fun tab(name: String) {
        compose.onNodeWithTag("tab-$name").performTouchInput { click() }
    }
}
