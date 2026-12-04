package com.medicinecare.app

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import java.math.BigDecimal
import java.time.LocalDate
import java.time.LocalDateTime

class TapFeedbackTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private lateinit var store: CareStore
    private lateinit var original: CareState
    private lateinit var medicine: Medicine

    @Before
    fun seed() = runBlocking {
        store = CareStore.get(compose.activity)
        original = store.load()
        check(original.attachments().isEmpty()) { "Run these UI tests on an installation without personal attachments." }
        val now = LocalDateTime.now()
        medicine = Medicine(name = "交互测试药", unit = "片",
            plan = Plan(dose = BigDecimal.ONE, times = listOf(now.toLocalTime().withSecond(0).withNano(0)), start = now.toLocalDate()))
        store.update { CareState(medicines = listOf(medicine), remindersEnabled = false)
            .countStock(medicine.id, BigDecimal.TEN, now) }
        compose.waitUntil(20_000) {
            compose.onAllNodesWithTag("page-TODAY").fetchSemanticsNodes().isNotEmpty() &&
                compose.onAllNodesWithText(medicine.name, substring = true).fetchSemanticsNodes().isNotEmpty()
        }
    }

    @After
    fun restore() = runBlocking {
        if (::original.isInitialized) store.update { original }
        Unit
    }

    @Test
    fun tabsAndRecordButtonsOpenTheExpectedScreens() {
        tab("RECORD")
        compose.onNodeWithText("补记服药").assertDoesNotExist()
        compose.onNodeWithText("药品库存").assertDoesNotExist()
        addPlan(EventKind.VISIT, "测试复诊计划")
        addPlan(EventKind.PICKUP, "测试配药计划")

        tap("记就诊", scroll = true)
        visible("新增就诊")
        tap("保存")
        visible("请填写医院及有效的就诊日期。")
        compose.onAllNodes(hasSetTextAction())[1].performTextInput("测试诊所")
        tap("保存")
        waitFor("就诊详情")
        visible("测试诊所")
        tap("关闭")

        tap("记配药", scroll = true)
        visible("登记配药入库")
        tap("确认入库")
        visible("请填写配药地点及有效的日期。")
        tap("取消")

        tap("记不舒服", scroll = true)
        dialogTitle("记不舒服")
        tap("保存")
        visible("请写下感受，或添加照片、录音。")
        tap("取消")

        tab("LOG")
        tap("病情")
        compose.onNodeWithText("病情").assertIsSelected()
        visible("暂无记录")
        tap("全部")
        compose.onNodeWithText("全部").assertIsSelected()
        compose.onNodeWithText("测试诊所").performScrollTo().assertIsDisplayed()
        tab("SETTINGS")
        tap("管理员入口")
        compose.onAllNodesWithText("管理员口令", substring = true).onFirst().assertExists()
        tap("取消")
        tab("TODAY")
        tap("查看药品")
        tap(medicine.name)
        visible("当前库存")
        compose.onNodeWithText("补记服药").assertDoesNotExist()
        tap("库存流水")
        compose.onNodeWithText("库存流水").assertIsSelected()
        tap("关闭")
        compose.waitUntil(15_000) {
            compose.onAllNodesWithText("已添加", substring = true).fetchSemanticsNodes().isEmpty()
        }
        compose.onAllNodesWithText("查看安排").onFirst().performScrollTo().performTouchInput { click() }
        compose.onNode(hasText("测试复诊计划") and hasAnyAncestor(isDialog())).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("取消此安排").assertDoesNotExist()
        compose.onNodeWithText("保存").assertDoesNotExist()
    }

    @Test
    fun confirmingDoseAndPickupUpdatesInventoryAndHistory() {
        compose.onAllNodes(hasText("已服用") and hasClickAction()).onFirst().performTouchInput { click() }
        visible("确认服药")
        tap("1/2", scroll = true)
        tap("保存")
        compose.waitUntil(15_000) {
            store.state.value?.medicine(medicine.id)?.stock?.compareTo(BigDecimal("9.5")) == 0
        }
        tab("LOG")
        tap("服药")
        visible("已服用 · 1/2 片")
        tap("查看详情")
        visible("当前库存")
        tap("关闭")

        tab("RECORD")
        tap("记配药")
        compose.onAllNodes(hasSetTextAction())[1].performTextInput("测试药房")
        compose.onAllNodes(hasSetTextAction())[2].performScrollTo().performTextInput("0")
        compose.onNode(hasText(medicine.name) and hasClickAction() and hasAnyAncestor(isDialog()))
            .performScrollTo().performClick().assertIsSelected()
        compose.onAllNodes(hasSetTextAction() and hasAnyAncestor(isDialog()))[3]
            .performScrollTo().performTextInput("2")
        tap("确认入库")
        visible("配药间隔请填写大于零的整数天数，或留空。")
        compose.onAllNodes(hasSetTextAction())[2].performScrollTo().performTextReplacement("30")
        tap("确认入库")
        compose.waitUntil(15_000) {
            store.state.value?.medicine(medicine.id)?.stock?.compareTo(BigDecimal("11.5")) == 0
        }
        waitFor("配药详情")
        visible("测试药房")
        visible("配药间隔 · 30 天")
        assertEquals(1, store.state.value?.pickups?.size)
        tap("关闭")
        tab("INVENTORY")
        compose.onNodeWithText("11.5 片").performScrollTo().assertIsDisplayed()
        val today = LocalDate.now()
        val next = today.plusDays(30)
        val nextLabel = if (next.year == today.year) next.format(dateLabel) else "${next.year}年${next.format(dateLabel)}"
        compose.onNodeWithText("上次配药 ${today.format(dateLabel)}").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("下次可配药 $nextLabel").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("警告 · 配药日前可能缺药").performScrollTo().assertIsDisplayed()
    }

    private fun addPlan(kind: EventKind, title: String) {
        val label = "添加${kind.label}计划"
        tap(label)
        dialogTitle(label)
        compose.onAllNodes(hasSetTextAction())[0].performTextInput(title)
        tap("保存")
        compose.waitUntil(15_000) {
            store.state.value?.events?.any { it.kind == kind && it.title == title } == true &&
                compose.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty()
        }
    }

    private fun tab(id: String) {
        compose.onNodeWithTag("tab-$id").performTouchInput { click() }
        compose.onNodeWithTag("page-$id").assertIsDisplayed()
    }

    private fun tap(label: String, scroll: Boolean = false) {
        val button = compose.onNode(hasText(label) and hasClickAction())
        if (scroll) button.performScrollTo()
        button.performTouchInput { click() }
    }

    private fun visible(label: String) = compose.onNodeWithText(label).assertIsDisplayed()

    private fun waitFor(label: String) {
        compose.waitUntil(15_000) {
            compose.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty()
        }
        visible(label)
    }

    private fun dialogTitle(label: String) =
        compose.onNode(hasText(label) and hasAnyAncestor(isDialog())).assertIsDisplayed()
}
