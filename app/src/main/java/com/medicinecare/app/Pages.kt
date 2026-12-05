@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.medicinecare.app

import android.Manifest
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.platform.LocalContext
import androidx.core.net.toUri
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import java.time.LocalDateTime

@Composable
internal fun MedicinesPage(state: CareState, show: (Sheet) -> Unit) {
    PageHeader("药品", "服药计划、库存和盘点")
    Button(onClick = { show(Sheet.MedicineForm()) }) { Text("添加药品") }
    val managed = state.medicines.filterNot { it.deleted }
    if (managed.isEmpty()) Panel { Body("添加药品即可设置用药计划。") }
    managed.forEach { medicine ->
        Panel {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                    MedicineThumbnail(medicine, Modifier.padding(end = 8.dp))
                    Title(medicine.name)
                }
                when {
                    medicine.archived -> Status("已归档")
                    medicine in state.lowStock -> Status("低库存", cream, amber)
                    medicine.plan?.paused == true -> Status("计划已暂停")
                    medicine.plan == null -> Status("按需记录")
                    else -> Status("定时服药")
                }
            }
            Text(
                medicine.stockLabel(),
                style = MaterialTheme.typography.headlineSmall,
            )
            medicine.plan?.let { plan ->
                plan.times.sorted().forEach { time ->
                    Body("${time.format(hourMinute)} · ${plan.amountAt(time).doseLabel()} ${medicine.unit}")
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                TextButton(onClick = { show(Sheet.MedicineDetail(medicine.id)) }) { Text("查看详情") }
                TextButton(onClick = { show(Sheet.Inventory(medicine.id)) }) { Text("盘点") }
                TextButton(
                    onClick = { show(Sheet.DeleteMedicine(medicine.id)) },
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                ) { Text("删除药品") }
            }
        }
    }
    val deletions = state.medicines.filter { it.deleted }
    if (deletions.isNotEmpty()) {
        var expanded by rememberSaveable { mutableStateOf(false) }
        OutlinedButton(onClick = { expanded = !expanded }) { Text(if (expanded) "收起已删除资料" else "已删除的药品资料") }
        if (expanded) {
            deletions.forEach { medicine ->
                Panel {
                    Title(medicine.name)
                    if (state.hasMedicineHistory(medicine.id)) Body("仍有关联日志，清理相应记录后可移除资料。")
                    else TextButton(onClick = { show(Sheet.PurgeMedicine(medicine.id)) }) { Text("永久清理资料") }
                }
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
    model: CareViewModel? = null,
    notify: (String) -> Unit = {},
    readOnly: Boolean,
) {
    val medicine = state.medicine(medicineId)
    val plan = medicine.plan
    val canManageHistory = model?.isAdmin == true && !readOnly
    val canManageMedicine = canManageHistory && !medicine.deleted
    val records = state.doses.values.filter { it.task.medicineId == medicineId }
        .sortedByDescending { it.actual ?: it.task.scheduled }
    val changes = state.stockChanges.filter { it.medicineId == medicineId }.asReversed()
    var tab by rememberSaveable { mutableStateOf("计划与库存") }
    CareDialog(medicine.name, close) {
        AttachmentGallery(medicine.attachments)
        if (medicine.deleted) Body("药品已删除")
        else if (medicine.archived) Body("药品已归档")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("计划与库存", "服药记录", "库存流水").forEach { label ->
                FilterChip(selected = tab == label, onClick = { tab = label }, label = { Text(label) })
            }
        }
        when (tab) {
            "计划与库存" -> {
                Panel {
                    Title("当前库存")
                    Body(medicine.stockLabel())
                    medicine.threshold?.let { Body("低库存阈值 · ${it.label()} ${medicine.unit}") }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        if (canManageMedicine) TextButton(onClick = { show(Sheet.Inventory(medicineId)) }) { Text("盘点") }
                        if (!readOnly && !medicine.archived) {
                            TextButton(onClick = { show(Sheet.PickupForm(medicineId = medicineId)) }) { Text("配药入库") }
                        }
                    }
                }
                Panel {
                    Title("服药计划")
                    if (plan == null) Body("按需记录")
                    else {
                        plan.times.sorted().forEach { time ->
                            Body("${time.format(hourMinute)} · ${plan.amountAt(time).doseLabel()} ${medicine.unit}")
                        }
                        val weekdays = listOf("一", "二", "三", "四", "五", "六", "日")
                        Body(plan.days.sorted().joinToString("、") { "周" + weekdays[it.value - 1] })
                        Body("${plan.start} 至 ${plan.end ?: "长期"}")
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        if (canManageMedicine) {
                            TextButton(onClick = { show(Sheet.MedicineForm(medicine)) }) { Text("编辑药品") }
                            TextButton(onClick = {
                                val archive = !medicine.archived
                                model?.saveAdmin(if (archive) "归档药品" else "恢复药品", {
                                    it.saveMedicine(it.medicine(medicineId).copy(archived = archive))
                                }) { notify(if (archive) "已归档药品" else "已恢复药品") }
                            }) { Text(if (medicine.archived) "恢复药品" else "归档药品") }
                        }
                        if (canManageMedicine && plan != null && !medicine.archived) {
                            TextButton(onClick = {
                                model?.saveAdmin(if (plan.paused) "恢复用药计划" else "暂停用药计划", {
                                    it.saveMedicine(it.medicine(medicineId).copy(plan = plan.copy(paused = !plan.paused)))
                                }) { notify(if (plan.paused) "已恢复计划" else "已暂停计划") }
                            }) { Text(if (plan.paused) "恢复计划" else "暂停计划") }
                        }
                        if (canManageMedicine && !medicine.archived) {
                            TextButton(onClick = { show(Sheet.DoseForm(medicineId)) }) { Text("补记服药") }
                        }
                    }
                }
            }
            "服药记录" -> {
                if (canManageMedicine && !medicine.archived) {
                    Button(onClick = { show(Sheet.DoseForm(medicineId)) }) { Text("补记服药") }
                }
                if (records.isEmpty()) Body("暂无服药记录")
                records.forEach { record ->
                    Panel {
                        Title(record.status.label)
                        if (!record.manual) Body("计划 · ${record.task.scheduled.readable()}")
                        record.actual?.let { Body("实际 · ${it.readable()} · ${record.amount?.doseLabel()} ${medicine.unit}") }
                        record.snoozedUntil?.let { Body("延后至 ${it.readable()}") }
                        if (canManageHistory) FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            TextButton(onClick = { show(Sheet.DoseForm(medicineId, record.task)) }) {
                                Text(if (record.status == DoseStatus.TAKEN) "修改记录" else "补记服药")
                            }
                            if (model != null) {
                                PermanentRecordButton(model, LogTarget(LogKind.DOSES, record.task.id), "撤销", "撤销服药记录")
                            }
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
                        change.packages?.let { Body(it.label(medicine.unit)) }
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
        if (!event.finished) Body("提醒 · ${event.reminderAt.readable()}")
        TextButton(onClick = { show(Sheet.EventForm(event.kind, event)) }) { Text("查看安排") }
    }
}

@Composable
internal fun CarePage(state: CareState, show: (Sheet) -> Unit) {
    var tab by rememberSaveable { mutableStateOf("安排") }
    PageHeader("就医", "复诊、配药和就诊档案")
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
                OutlinedButton(onClick = { show(Sheet.EventForm(EventKind.PICKUP)) }) { Text("添加配药") }
            }
            if (state.events.isEmpty()) Panel { Body("暂无复诊或配药安排") }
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
                        line.packages?.takeIf { it.bottled || it.directBox || it.sealed != SealedStock() }?.let { Body(it.label(medicine.unit)) }
                    }
                    TextButton(onClick = { show(Sheet.PickupDetail(pickup.id)) }) { Text("查看配药") }
                }
            }
        }
    }
}

@Composable
internal fun SettingsPage(
    state: CareState,
    resumeCount: Int,
    model: CareViewModel,
    notify: (String) -> Unit,
) {
    val context = LocalContext.current
    var permissionChanges by remember { mutableIntStateOf(0) }
    val hasPermission = remember(resumeCount, permissionChanges) { ReminderScheduler.canNotify(context) }
    val exact = remember(resumeCount) { ReminderScheduler.canScheduleExact(context) }
    val requestNotification = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        permissionChanges += 1
        model.refreshReminders()
    }
    var restoreUri by rememberSaveable { mutableStateOf<String?>(null) }
    var loadSample by rememberSaveable { mutableStateOf(false) }
    val exporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) {
        if (it != null) model.exportBackup(it) { notify("备份已导出") }
    }
    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) {
        if (it != null) restoreUri = it.toString()
    }

    Panel {
        Title("界面字号")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextSize.entries.forEach { size ->
                FilterChip(selected = state.textSize == size, onClick = {
                    model.saveAdmin("调整界面字号", { it.copy(textSize = size) })
                }, label = { Text(size.title) })
            }
        }
        Body("界面也会跟随手机的字体放大设置。")
    }
    Panel {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(
                value = state.homePhotoTouchLocked,
                role = Role.Switch,
                onValueChange = { locked ->
                    model.saveAdmin(if (locked) "开启防误触模式" else "关闭防误触模式", {
                        it.copy(homePhotoTouchLocked = locked)
                    })
                },
            ),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.weight(1f)) { Title("防误触模式") }
            Switch(checked = state.homePhotoTouchLocked, onCheckedChange = null)
        }
        Body("开启后，今天页的药品图片只展示。药品详情中仍可全屏查看照片。")
    }
    Panel {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically) {
            Title("系统提醒")
            Switch(
                checked = state.remindersEnabled,
                onCheckedChange = { enabled -> model.update { it.copy(remindersEnabled = enabled) } },
            )
        }
        Body(if (hasPermission) "通知权限已开启" else "通知权限未开启")
        if (!hasPermission) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (Build.VERSION.SDK_INT >= 33) {
                    TextButton(onClick = { requestNotification.launch(Manifest.permission.POST_NOTIFICATIONS) }) {
                        Text("请求通知权限")
                    }
                }
                TextButton(onClick = {
                    context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                        .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName))
                }) { Text("打开通知设置") }
            }
        }
        Body(if (exact) "精确提醒可用" else "当前使用近似提醒，系统可能延迟通知")
        if (!exact && Build.VERSION.SDK_INT >= 31) {
            TextButton(onClick = {
                context.startActivity(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
                    "package:${context.packageName}".toUri()))
            }) { Text("开启精确提醒") }
        }
        TextButton(onClick = {
            val test = Reminder("test", ReminderKind.TEST, LocalDateTime.now(), "用药管家 · 测试提醒", "系统通知已成功送达。")
            if (!ReminderScheduler.show(context, test)) notify("请在系统中开启用药与就医提醒的通知权限。")
        }) { Text("发送测试提醒") }
        HorizontalDivider()
        Title("默认延后时长")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(5, 10, 15, 30).forEach { value ->
                FilterChip(selected = state.snoozeMinutes == value,
                    onClick = { model.update { it.copy(snoozeMinutes = value) } }, label = { Text("$value 分钟") })
            }
        }
    }
    MedicationAlarmSettings(state, resumeCount, hasPermission, model, notify)
    Panel {
        Title("本机数据")
        Body("用药、库存、就医记录和附件保存在手机上。导出的备份 ZIP 包含记录和附件，请妥善保管。")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            TextButton(onClick = { exporter.launch("MedicineCare-${java.time.LocalDate.now()}.zip") }) { Text("导出备份") }
            TextButton(onClick = { importer.launch(arrayOf("application/zip", "application/octet-stream")) }) {
                Text("从备份恢复")
            }
            if (state.medicines.isEmpty() && state.visits.isEmpty() && state.events.isEmpty()) {
                TextButton(onClick = { loadSample = true }) { Text("载入示例数据") }
            }
        }
    }
    AutomaticBackupSettings(model, notify) { restoreUri = it.toString() }
    restoreUri?.let { source ->
        PermanentChangeDialog(model, "恢复备份", "恢复会用备份中的记录和附件替换本机数据。",
            close = { restoreUri = null }, confirmLabel = "确认恢复", completed = {
                restoreUri = null
                notify("备份已恢复")
            }) { authorize -> model.restoreBackup(source.toUri(), authorize) }
    }
    if (loadSample) {
        AlertDialog(
            onDismissRequest = { loadSample = false },
            title = { Text("载入示例数据？") },
            text = { Text("示例药品和就诊记录会保存到本机，示例数据不会触发系统提醒。") },
            confirmButton = {
                TextButton(onClick = {
                    model.update { current ->
                        if (current.medicines.isEmpty() && current.visits.isEmpty() && current.events.isEmpty()) {
                            exampleState(LocalDateTime.now()).copy(
                                remindersEnabled = false,
                                deviceLockEnabled = current.deviceLockEnabled,
                                textSize = current.textSize,
                                homePhotoTouchLocked = current.homePhotoTouchLocked,
                                snoozeMinutes = current.snoozeMinutes,
                            )
                        } else current
                    }
                    loadSample = false
                }) { Text("载入") }
            },
            dismissButton = { TextButton(onClick = { loadSample = false }) { Text("取消") } },
        )
    }
}
