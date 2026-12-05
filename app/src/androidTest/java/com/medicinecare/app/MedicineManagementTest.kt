package com.medicinecare.app

import android.app.KeyguardManager
import android.content.Context
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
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
    fun laterReminderRequiresTheCurrentDoseToHaveBeenDeliveredAndStopped() {
        val context = compose.activity
        val receipts = context.getSharedPreferences("dose-reminder-delivery", Context.MODE_PRIVATE)
        val store = CareStore.get(context)
        val original = runBlocking { store.load() }
        check(original.attachments().isEmpty()) { "Use a test installation without personal attachments." }
        val now = LocalDateTime.now().withSecond(0).withNano(0)
        val future = now.plusHours(4)
        val dueMedicine = Medicine(name = "已到点测试药", unit = "片", stock = BigDecimal.TEN,
            plan = Plan(dose = BigDecimal.ONE, times = listOf(now.toLocalTime()), start = now.toLocalDate()))
        val laterMedicine = Medicine(name = "未到点测试药", unit = "片", stock = BigDecimal.TEN,
            plan = Plan(dose = BigDecimal.ONE, times = listOf(future.toLocalTime()), start = future.toLocalDate()))
        val state = CareState(medicines = listOf(dueMedicine, laterMedicine), remindersEnabled = false)
        val due = state.tasksOn(now.toLocalDate()).single { it.medicineId == dueMedicine.id }
        val later = state.tasksOn(future.toLocalDate()).single { it.medicineId == laterMedicine.id }
        val dueReceipt = AlarmDose(due.id, due.scheduled, due.amount)
        val previousAlarm = MedicationAlarm.active.value
        val postpone = compose.onNodeWithText("稍后提醒")
        try {
            runBlocking { store.update { state } }
            compose.waitUntil(15_000) {
                compose.onAllNodesWithTag("dose-task-${due.id}").fetchSemanticsNodes().isNotEmpty()
            }
            postpone.assertDoesNotExist()
            MedicationAlarm.publish(AlarmSession("测试闹钟", privateDetails = false, test = false,
                doses = listOf(dueReceipt)))
            DoseReminderDelivery.record(context, listOf(dueReceipt, AlarmDose(later.id, later.scheduled, later.amount)))
            postpone.assertDoesNotExist()

            MedicationAlarm.publish(null)
            compose.waitUntil(15_000) { compose.onAllNodesWithText("稍后提醒").fetchSemanticsNodes().size == 1 }
            compose.onNode(hasText("稍后提醒") and hasAnyAncestor(hasTestTag("dose-task-${due.id}")))
                .performScrollTo().performClick()
            compose.waitUntil(15_000) { store.state.value?.doses?.get(due.id)?.status == DoseStatus.SNOOZED }
            assertEquals(setOf(due.id), store.state.value?.doses?.keys)
            assertEquals(state.medicines, store.state.value?.medicines)
            postpone.assertDoesNotExist()
        } finally {
            MedicationAlarm.publish(previousAlarm)
            receipts.edit().remove(due.id).remove(later.id).apply()
            runBlocking { store.update { original } }
        }
    }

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
            DoseReminderDelivery.record(context, seeded.tasksOn(now.toLocalDate()).map { AlarmDose(it.id, it.scheduled, it.amount) })
            compose.waitUntil(15_000) {
                compose.onAllNodesWithText("库存测试药 · 1 片").fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithText("跳过").assertDoesNotExist()
            compose.onNodeWithText("稍后提醒").performScrollTo().assertIsDisplayed()
            tab("INVENTORY")
            compose.onNodeWithText("18.5 片").performScrollTo().assertIsDisplayed()
            compose.onNodeWithText("1 盒 · 1 板 · 散装 1/2 片").performScrollTo().assertIsDisplayed()
            compose.onNodeWithText("删除药品").assertDoesNotExist()

            enterAdmin()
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
            submitPermanentPassword("135790")
            compose.waitUntil(10_000) { store.state.value?.medicine(medication.id)?.deleted == true }
            compose.onNodeWithText(medication.name).assertDoesNotExist()

            tab("INVENTORY")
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

    @Test
    fun bottleModeUsesWholeBottlesAndLooseUnitsForOpeningStockAndPickup() {
        val context = compose.activity
        assumeFalse(context.getSystemService(KeyguardManager::class.java).isDeviceSecure)
        assumeFalse(AdminAccess(context).configured)
        val prefs = context.getSharedPreferences("administrator", Context.MODE_PRIVATE)
        val store = CareStore.get(context)
        val original = runBlocking { store.load() }
        check(original.attachments().isEmpty()) { "Run this test on an installation without personal attachments." }
        try {
            runBlocking { store.update { CareState(remindersEnabled = false) } }
            compose.waitUntil(15_000) { compose.onAllNodesWithTag("page-TODAY").fetchSemanticsNodes().isNotEmpty() }
            enterAdmin()
            tap("添加药品")
            val inputs = compose.onAllNodes(hasSetTextAction())
            inputs[0].performTextInput("瓶装测试药")
            inputs[1].performTextReplacement("粒")
            compose.onNodeWithText("盒／板装").performScrollTo().assertIsSelected()
            tap("瓶装")
            compose.onNodeWithText("瓶装").assertIsSelected()
            compose.onNodeWithText("每盒有几板（选填）").assertDoesNotExist()
            inputs[2].performScrollTo().performTextInput("30")
            inputs[3].performScrollTo().performTextInput("2")
            inputs[4].performScrollTo().performTextInput("3")
            tap("保存", scroll = false)
            compose.waitUntil(15_000) { store.state.value?.medicines?.singleOrNull()?.stock?.label() == "63" }
            compose.waitUntil(15_000) {
                compose.onAllNodesWithText("当前库存").fetchSemanticsNodes().isNotEmpty()
            }
            tap("关闭", scroll = false)
            tab("INVENTORY")
            compose.onNodeWithText("2 瓶 · 散装 3 粒").performScrollTo().assertIsDisplayed()
            tab("RECORD")
            tap("记配药")
            inputs[1].performTextInput("测试药房")
            compose.onNode(hasText("瓶装测试药") and hasClickAction() and hasAnyAncestor(isDialog()))
                .performScrollTo().performTouchInput { click() }
            compose.onNodeWithText("整盒数量").assertDoesNotExist()
            compose.onNodeWithText("散出的整板数量").assertDoesNotExist()
            inputs[3].performScrollTo().performTextInput("1")
            inputs[4].performScrollTo().performTextInput("2")
            tap("确认入库", scroll = false)
            compose.waitUntil(15_000) { store.state.value?.medicines?.singleOrNull()?.stock?.label() == "95" }
            assertEquals(3L, store.state.value?.medicines?.singleOrNull()?.sealed?.bottles)
        } finally {
            runBlocking { store.update { original } }
            prefs.edit().clear().apply()
        }
    }

    @Test
    fun inventorySharesMedicineDetailsAndCanClearEstimatesAndReorder() {
        val context = compose.activity
        assumeFalse(context.getSystemService(KeyguardManager::class.java).isDeviceSecure)
        assumeFalse(AdminAccess(context).configured)
        val prefs = context.getSharedPreferences("administrator", Context.MODE_PRIVATE)
        val store = CareStore.get(context)
        val original = runBlocking { store.load() }
        check(original.attachments().isEmpty()) { "Run this test on an installation without personal attachments." }
        val first = Medicine(name = "散装测试药", unit = "粒", stock = BigDecimal.ONE)
        val warning = "散装数量为估算，预计用完时间是估计值"
        try {
            runBlocking { store.update { CareState(medicines = listOf(first), remindersEnabled = false) } }
            compose.waitUntil(15_000) { compose.onAllNodesWithTag("page-TODAY").fetchSemanticsNodes().isNotEmpty() }
            enterAdmin()
            tap("添加药品")
            val inputs = compose.onAllNodes(hasSetTextAction())
            tap("按板统计")
            compose.onNodeWithText("每盒有几板（选填）").assertDoesNotExist()
            inputs[0].performTextInput("无板盒装测试药")
            inputs[2].performScrollTo().performTextInput("20")
            inputs[3].performScrollTo().performTextInput("2")
            inputs[4].performScrollTo().performTextInput("3")
            tap("模糊统计")
            tap("保存", scroll = false)
            compose.waitUntil(15_000) { store.state.value?.medicines?.lastOrNull()?.looseEstimated == true }
            val boxed = store.state.value!!.medicines.last()
            assertEquals("43", boxed.stock?.label())
            compose.waitUntil(15_000) { compose.onAllNodesWithText("计划与库存").fetchSemanticsNodes().isNotEmpty() }
            tap("关闭", scroll = false)
            tap("退出管理")
            tab("INVENTORY")
            compose.onNodeWithText(warning).performScrollTo().assertIsDisplayed()
            compose.onNodeWithText("2 盒 · 散装约 3 片").performScrollTo().assertIsDisplayed()
            compose.onNodeWithText("排序").assertDoesNotExist()
            fun openDetails() {
                compose.onNodeWithTag("stock-detail-${boxed.id}").performScrollTo().performTouchInput { click() }
            }
            openDetails()
            compose.onNodeWithText("计划与库存").assertIsDisplayed()
            compose.onNodeWithText("配药入库").assertDoesNotExist()
            compose.onNodeWithText("编辑药品").assertDoesNotExist()
            compose.onNodeWithText("盘点").assertDoesNotExist()
            tap("服药记录")
            compose.onNodeWithText("暂无服药记录").assertIsDisplayed()
            tap("库存流水")
            compose.onNode(hasText("2 盒 · 散装约 3 片") and hasAnyAncestor(isDialog()))
                .performScrollTo().assertIsDisplayed()
            tap("关闭", scroll = false)

            tab("SETTINGS")
            tap("管理员入口")
            compose.onAllNodes(hasSetTextAction())[0].performTextInput("135790")
            tap("进入管理", scroll = false)
            compose.waitUntil(45_000) { compose.onAllNodesWithText("药品与计划").fetchSemanticsNodes().isNotEmpty() }
            tab("INVENTORY")
            openDetails()
            compose.onNodeWithText("编辑药品").performScrollTo().assertIsDisplayed()
            tap("盘点")
            compose.onNodeWithText("模糊统计").performScrollTo().assertIsSelected()
            tap("模糊统计")
            tap("保存", scroll = false)
            compose.waitUntil(15_000) { store.state.value?.medicine(boxed.id)?.looseEstimated == false }
            compose.waitUntil(15_000) { compose.onAllNodesWithText("计划与库存").fetchSemanticsNodes().isNotEmpty() }
            tap("关闭", scroll = false)
            compose.onNodeWithText(warning).assertDoesNotExist()
            tap("排序")
            compose.onNode(hasText("上移") and hasAnyAncestor(hasTestTag("sort-medicine-${boxed.id}")))
                .performScrollTo().performTouchInput { click() }
            tap("保存排序", scroll = false)
            compose.waitUntil(15_000) { store.state.value?.medicines?.firstOrNull()?.id == boxed.id }
            compose.waitUntil(15_000) { compose.onAllNodesWithText("药品排序").fetchSemanticsNodes().isEmpty() }
            val details = compose.onNodeWithTag("stock-detail-${boxed.id}").fetchSemanticsNode()
            val nextDetails = compose.onNodeWithTag("stock-detail-${first.id}").fetchSemanticsNode()
            assertEquals(true, details.positionInRoot.y < nextDetails.positionInRoot.y)

            tap("排序")
            val dragHandle = compose.onNodeWithContentDescription("拖动${boxed.name}").performScrollTo()
            val otherHandle = compose.onNodeWithContentDescription("拖动${first.name}")
            val dragDistance = otherHandle.fetchSemanticsNode().positionInRoot.y -
                dragHandle.fetchSemanticsNode().positionInRoot.y
            dragHandle.performTouchInput {
                val hold = viewConfiguration.longPressTimeoutMillis + 200L
                val movement = 240L
                swipe(curve = { time ->
                    val fraction = ((time - hold).toFloat() / movement).coerceIn(0f, 1f)
                    center + Offset(0f, dragDistance * fraction)
                }, durationMillis = hold + movement, keyTimes = listOf(hold))
            }
            tap("保存排序", scroll = false)
            compose.waitUntil(15_000) { store.state.value?.medicines?.firstOrNull()?.id == first.id }
        } finally {
            runBlocking { store.update { original } }
            prefs.edit().clear().apply()
        }
    }

    @Test
    fun logDeletionRequiresPasswordAgainForSingleAndBulkActions() {
        val context = compose.activity
        assumeFalse(context.getSystemService(KeyguardManager::class.java).isDeviceSecure)
        assumeFalse(AdminAccess(context).configured)
        val prefs = context.getSharedPreferences("administrator", Context.MODE_PRIVATE)
        val store = CareStore.get(context)
        val original = runBlocking { store.load() }
        check(original.attachments().isEmpty()) { "Run this test on an installation without personal attachments." }
        val now = LocalDateTime.now()
        val symptoms = listOf("第一条病情", "第二条病情", "第三条病情").map { Symptom(at = now, notes = it) }
        val visit = Visit(date = now.toLocalDate(), hospital = "测试门诊", department = "", notes = "", advice = "")
        try {
            runBlocking { store.update { CareState(symptoms = symptoms, visits = listOf(visit), remindersEnabled = false) } }
            compose.waitUntil(20_000) { compose.onAllNodesWithTag("page-TODAY").fetchSemanticsNodes().isNotEmpty() }
            enterAdmin()
            tap("日志与存储")
            compose.onNodeWithText("病情").performScrollTo().performClick()
            compose.onAllNodes(hasText("删除此条") and hasClickAction())[0].performScrollTo().performClick()
            submitPermanentPassword("246810")
            compose.waitUntil(30_000) {
                compose.onAllNodesWithText("管理员口令不正确。").fetchSemanticsNodes().isNotEmpty()
            }
            assertEquals(3, store.state.value!!.symptoms.size)
            submitPermanentPassword("135790")
            compose.waitUntil(30_000) {
                store.state.value?.symptoms?.size == 2 &&
                    compose.onAllNodesWithTag("permanent-action-password").fetchSemanticsNodes().isEmpty()
            }
            compose.onNodeWithText("批量选择").performScrollTo().performClick()
            compose.onNodeWithText("全选当前筛选").performScrollTo().performClick()
            compose.onNodeWithText("删除选中（2）").performScrollTo().performClick()
            submitPermanentPassword("135790")
            compose.waitUntil(30_000) { store.state.value?.symptoms?.isEmpty() == true }
            assertEquals(listOf(visit), store.state.value!!.visits)
        } finally {
            runBlocking { store.update { original } }
            prefs.edit().clear().apply()
        }
    }

    private fun submitPermanentPassword(password: String) {
        compose.onNodeWithTag("permanent-action-password").performScrollTo().performTextReplacement(password)
        compose.onNodeWithText("确认删除").performClick()
    }

    private fun enterAdmin() {
        tab("SETTINGS")
        tap("管理员入口")
        compose.onAllNodes(hasSetTextAction())[0].performTextInput("135790")
        compose.onAllNodes(hasSetTextAction())[1].performTextInput("135790")
        tap("设置并进入", scroll = false)
        compose.waitUntil(45_000) { compose.onAllNodesWithText("添加药品").fetchSemanticsNodes().isNotEmpty() }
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
