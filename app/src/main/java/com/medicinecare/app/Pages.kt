@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.medicinecare.app

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import java.time.LocalDateTime

@Composable
internal fun MedicinesPage(state: CareState, show: (Sheet) -> Unit) {
    PageHeader("药品", "服药计划、库存和盘点")
    Button(onClick = { show(Sheet.MedicineForm()) }) { Text("添加药品") }
    if (state.medicines.isEmpty()) Panel { Body("添加第一种药品，即可设置用药计划。") }
    state.medicines.forEach { medicine ->
        Panel {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Title(medicine.name)
                when {
                    medicine in state.lowStock -> Status("低库存", cream, amber)
                    medicine.plan?.paused == true -> Status("计划已暂停")
                    medicine.plan == null -> Status("按需记录")
                    else -> Status("定时服药")
                }
            }
            Text(
                medicine.stock?.let { "${it.label()} ${medicine.unit}" } ?: "库存待登记",
                style = MaterialTheme.typography.headlineSmall,
            )
            medicine.plan?.let { plan ->
                Body("${plan.times.joinToString(" / ") { it.format(hourMinute) }} · 每次 ${plan.dose.label()} ${medicine.unit}")
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                TextButton(onClick = { show(Sheet.MedicineDetail(medicine.id)) }) { Text("查看详情") }
                TextButton(onClick = { show(Sheet.Inventory(medicine.id)) }) { Text("盘点") }
            }
        }
    }
}

@Composable
internal fun MedicineDetail(
    state: CareState,
    medicineId: String,
    close: () -> Unit,
    show: (Sheet) -> Unit,
    update: ((CareState) -> CareState) -> Unit,
    notify: (String) -> Unit,
) {
    val medicine = state.medicine(medicineId)
    val plan = medicine.plan
    val records = state.doses.values.filter { it.task.medicineId == medicineId }
        .sortedByDescending { it.actual ?: it.task.scheduled }
    val changes = state.stockChanges.filter { it.medicineId == medicineId }.asReversed()
    var tab by rememberSaveable { mutableStateOf("计划与库存") }
    CareDialog(medicine.name, close) {
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            val sections = listOf("计划与库存", "服药记录", "库存流水")
            sections.forEachIndexed { index, label ->
                SegmentedButton(
                    selected = tab == label,
                    onClick = { tab = label },
                    shape = SegmentedButtonDefaults.itemShape(index, sections.size),
                    icon = {},
                ) { Text(label) }
            }
        }
        when (tab) {
            "计划与库存" -> {
                Panel {
                    Title("当前库存")
                    Body(medicine.stock?.let { "${it.label()} ${medicine.unit}" } ?: "尚未登记")
                    medicine.threshold?.let { Body("低库存阈值 · ${it.label()} ${medicine.unit}") }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        TextButton(onClick = { show(Sheet.Inventory(medicineId)) }) { Text("盘点") }
                        TextButton(onClick = { show(Sheet.PickupForm(medicineId = medicineId)) }) { Text("配药入库") }
                    }
                }
                Panel {
                    Title("服药计划")
                    if (plan == null) Body("按需记录")
                    else {
                        Body("${plan.times.joinToString(" / ") { it.format(hourMinute) }} · 每次 ${plan.dose.label()} ${medicine.unit}")
                        val weekdays = listOf("一", "二", "三", "四", "五", "六", "日")
                        Body(plan.days.sorted().joinToString("、") { "周" + weekdays[it.value - 1] })
                        Body("${plan.start} 至 ${plan.end ?: "长期"}")
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        TextButton(onClick = { show(Sheet.MedicineForm(medicine)) }) { Text("编辑药品") }
                        if (plan != null) {
                            TextButton(onClick = {
                                update { it.saveMedicine(medicine.copy(plan = plan.copy(paused = !plan.paused))) }
                                notify(if (plan.paused) "已恢复计划" else "已暂停计划")
                            }) { Text(if (plan.paused) "恢复计划" else "暂停计划") }
                        }
                        TextButton(onClick = { show(Sheet.DoseForm(medicineId)) }) { Text("补记服药") }
                    }
                }
            }
            "服药记录" -> {
                Button(onClick = { show(Sheet.DoseForm(medicineId)) }) { Text("补记服药") }
                if (records.isEmpty()) Body("暂无服药记录")
                records.forEach { record ->
                    Panel {
                        Title(record.status.label)
                        if (!record.manual) Body("计划 · ${record.task.scheduled.readable()}")
                        record.actual?.let { Body("实际 · ${it.readable()} · ${record.amount?.label()} ${medicine.unit}") }
                        record.snoozedUntil?.let { Body("延后至 ${it.readable()}") }
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            TextButton(onClick = { show(Sheet.DoseForm(medicineId, record.task)) }) {
                                Text(if (record.status == DoseStatus.TAKEN) "修改记录" else "补记服药")
                            }
                            TextButton(onClick = { update { it.undo(record.task.id, LocalDateTime.now()) } }) { Text("撤销") }
                        }
                    }
                }
            }
            else -> {
                if (changes.isEmpty()) Body("暂无库存流水")
                changes.forEach { change ->
                    Panel {
                        Title(change.reason)
                        val signed = if (change.delta.signum() > 0) "+${change.delta.label()}" else change.delta.label()
                        Body("$signed ${medicine.unit} · 结余 ${change.balance.label()} ${medicine.unit}")
                        Body(change.time.readable())
                    }
                }
            }
        }
    }
}

@Composable
internal fun EventCard(event: CareEvent, show: (Sheet) -> Unit) {
    Panel {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Title(event.title)
                Body(event.at.readable())
            }
            Status(if (event.finished) event.status.label else event.kind.label)
        }
        if (!event.finished) Body("演示提醒 · ${event.reminderAt.readable()}")
        TextButton(onClick = { show(Sheet.EventForm(event.kind, event)) }) { Text("查看安排") }
    }
}

@Composable
internal fun CarePage(state: CareState, show: (Sheet) -> Unit) {
    var tab by rememberSaveable { mutableStateOf("安排") }
    PageHeader("就医", "复诊、取药和就诊档案")
    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
        val sections = listOf("安排", "就诊记录", "配药记录")
        sections.forEachIndexed { index, label ->
            SegmentedButton(
                selected = tab == label, onClick = { tab = label },
                shape = SegmentedButtonDefaults.itemShape(index, sections.size), icon = {},
            ) { Text(label) }
        }
    }
    when (tab) {
        "安排" -> {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { show(Sheet.EventForm(EventKind.VISIT)) }) { Text("添加复诊") }
                OutlinedButton(onClick = { show(Sheet.EventForm(EventKind.PICKUP)) }) { Text("添加取药") }
            }
            if (state.events.isEmpty()) Panel { Body("暂无复诊或取药安排") }
            state.events.sortedWith(compareBy<CareEvent> { it.finished }.thenBy { it.at }).forEach { EventCard(it, show) }
        }
        "就诊记录" -> {
            Button(onClick = { show(Sheet.VisitForm()) }) { Text("新增就诊") }
            if (state.visits.isEmpty()) Panel { Body("暂无就诊记录") }
            state.visits.sortedByDescending { it.date }.forEach { visit ->
                Panel {
                    Title(visit.hospital)
                    Body(listOf(visit.date.toString(), visit.department).filter { it.isNotBlank() }.joinToString(" · "))
                    if (visit.notes.isNotBlank()) Body(visit.notes)
                    if (visit.attachments.isNotEmpty()) Body("${visit.attachments.size} 项附件")
                    TextButton(onClick = { show(Sheet.VisitDetail(visit.id)) }) { Text("查看就诊") }
                }
            }
        }
        else -> {
            Button(onClick = { show(Sheet.PickupForm()) }) { Text("登记配药入库") }
            if (state.pickups.isEmpty()) Panel { Body("暂无已入库的配药记录") }
            state.pickups.sortedByDescending { it.date }.forEach { pickup ->
                Panel {
                    Title(pickup.location)
                    Body(pickup.date.toString())
                    pickup.lines.forEach { line ->
                        val medicine = state.medicine(line.medicineId)
                        Body("${medicine.name} · 入库 ${line.amount.label()} ${medicine.unit}")
                    }
                }
            }
        }
    }
}

@Composable
internal fun SettingsPage(
    state: CareState,
    update: ((CareState) -> CareState) -> Unit,
    notify: (String) -> Unit,
) {
    var resetToDemo by rememberSaveable { mutableStateOf<Boolean?>(null) }
    PageHeader("设置")
    Panel {
        Title("提醒")
        Body("当前版本在应用内演示提醒。")
        TextButton(onClick = { notify("测试提醒 · 这是一条应用内演示消息") }) { Text("发送测试提醒") }
        HorizontalDivider()
        Title("默认延后时长")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(5, 10, 15, 30).forEach { value ->
                FilterChip(selected = state.snoozeMinutes == value,
                    onClick = { update { it.copy(snoozeMinutes = value) } }, label = { Text("$value 分钟") })
            }
        }
    }
    Panel {
        Title("原型数据")
        Body("用药、库存和就医记录随本次应用进程保留，应用重新启动后恢复示例数据。请使用示例资料试用。")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            TextButton(onClick = { resetToDemo = false }) { Text("使用空白数据") }
            TextButton(onClick = { resetToDemo = true }) { Text("恢复示例数据") }
        }
    }
    resetToDemo?.let { demo ->
        AlertDialog(
            onDismissRequest = { resetToDemo = null },
            title = { Text(if (demo) "恢复示例数据？" else "使用空白数据？") },
            text = { Text("本次试用中录入的记录将被清除。") },
            confirmButton = {
                TextButton(onClick = {
                    update { if (demo) exampleState(LocalDateTime.now()) else CareState() }
                    resetToDemo = null
                }) { Text("确认") }
            },
            dismissButton = { TextButton(onClick = { resetToDemo = null }) { Text("取消") } },
        )
    }
}
