@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.medicinecare.app

import android.app.Activity
import android.app.KeyguardManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import java.time.LocalDateTime

@Composable
internal fun RecordPage(show: (Sheet) -> Unit) {
    PageHeader("记一笔")
    val actions = listOf(
        "补记服药" to Sheet.ChooseMedicine,
        "记就诊" to Sheet.VisitForm(),
        "记配药" to Sheet.PickupForm(),
        "记不舒服" to Sheet.SymptomForm(),
    )
    actions.forEach { (label, destination) ->
        Button(onClick = { show(destination) }, Modifier.fillMaxWidth().heightIn(min = 60.dp)) {
            Text(label, style = MaterialTheme.typography.titleLarge)
        }
    }
}

private enum class LogKind(val title: String) {
    DOSES("服药"), VISITS("就诊"), PICKUPS("配药"), SYMPTOMS("病情"), STOCK("库存"), ADMIN("管理")
}

private data class LogItem(
    val at: LocalDateTime,
    val kind: LogKind,
    val title: String,
    val detail: String,
    val destination: Sheet? = null,
    val dose: DoseRecord? = null,
)

@Composable
internal fun CareLogPage(state: CareState, model: CareViewModel, show: (Sheet) -> Unit) {
    var filter by rememberSaveable { mutableStateOf<LogKind?>(null) }
    var limit by rememberSaveable { mutableIntStateOf(30) }
    val items = remember(state) {
        buildList {
            state.doses.values.forEach { record ->
                val medicine = state.medicine(record.task.medicineId)
                val amount = record.amount?.let { " · ${it.doseLabel()} ${medicine.unit}" }.orEmpty()
                add(LogItem(record.actual ?: record.task.scheduled, LogKind.DOSES, medicine.name,
                    "${record.status.label}$amount", Sheet.MedicineDetail(medicine.id), record))
            }
            state.visits.forEach {
                add(LogItem(it.date.atStartOfDay(), LogKind.VISITS, it.hospital,
                    listOf(it.department, it.notes).filter(String::isNotBlank).joinToString(" · "), Sheet.VisitDetail(it.id)))
            }
            state.pickups.forEach {
                val time = it.createdAt?.takeIf { created -> created.toLocalDate() == it.date } ?: it.date.atStartOfDay()
                add(LogItem(time, LogKind.PICKUPS, it.location, "${it.lines.size} 种药品", Sheet.PickupDetail(it.id)))
            }
            state.symptoms.forEach {
                add(LogItem(it.at, LogKind.SYMPTOMS, "病情记录", it.notes.ifBlank { "${it.attachments.size} 个附件" },
                    Sheet.SymptomDetail(it.id)))
            }
            state.stockChanges.forEach {
                val medicine = state.medicine(it.medicineId)
                add(LogItem(it.time, LogKind.STOCK, "${medicine.name} · ${it.reason}",
                    "变动 ${it.delta.label()} ${medicine.unit} · 结余 ${it.balance.label()} ${medicine.unit}",
                    Sheet.MedicineDetail(medicine.id)))
            }
            state.managementChanges.forEach { add(LogItem(it.at, LogKind.ADMIN, it.action, it.detail)) }
        }.sortedByDescending { it.at }
    }
    PageHeader("日志")
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(selected = filter == null, onClick = { filter = null; limit = 30 }, label = { Text("全部") })
        LogKind.entries.forEach { kind ->
            FilterChip(selected = filter == kind, onClick = { filter = kind; limit = 30 }, label = { Text(kind.title) })
        }
    }
    val visible = items.filter { filter == null || it.kind == filter }
    if (visible.isEmpty()) Panel { Body("暂无记录") }
    visible.take(limit).forEach { item ->
        Panel {
            Body("${item.kind.title} · ${item.at.toLocalDate()}" +
                if (item.kind == LogKind.VISITS || item.kind == LogKind.PICKUPS) "" else " ${item.at.toLocalTime().format(hourMinute)}")
            Title(item.title)
            if (item.detail.isNotBlank()) Body(item.detail)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                item.destination?.let { TextButton(onClick = { show(it) }) { Text("查看详情") } }
                if (model.isAdmin && item.dose?.status == DoseStatus.TAKEN) {
                    TextButton(onClick = { show(Sheet.DoseForm(item.dose.task.medicineId, item.dose.task)) }) {
                        Text("更正服药")
                    }
                }
            }
        }
    }
    if (visible.size > limit) TextButton(onClick = { limit += 30 }) { Text("查看更多记录") }
}

@Composable
internal fun AccessPage(
    state: CareState, resumeCount: Int, model: CareViewModel, show: (Sheet) -> Unit, notify: (String) -> Unit,
) {
    if (!model.isAdmin) {
        PageHeader("设置")
        Panel {
            Title("当前字号 · ${state.textSize.title}")
            Body(if (state.remindersEnabled) "系统提醒已启用" else "系统提醒已关闭")
        }
        Button(onClick = { show(Sheet.AdminLogin) }, Modifier.fillMaxWidth().heightIn(min = 54.dp)) {
            Text("管理员入口")
        }
        return
    }
    var section by rememberSaveable { mutableStateOf("药品与计划") }
    PageHeader("管理看板")
    OutlinedButton(onClick = model::exitAdmin) { Text("退出管理") }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf("药品与计划", "就医安排", "应用设置").forEach { label ->
            FilterChip(selected = label == section, onClick = { section = label }, label = { Text(label) })
        }
    }
    when (section) {
        "药品与计划" -> MedicinesPage(state, show)
        "就医安排" -> CarePage(state, show)
        else -> SettingsPage(state, resumeCount, model, notify)
    }
}

@Composable
internal fun AdminLoginDialog(model: CareViewModel, close: () -> Unit) {
    val setup = !model.adminConfigured
    val context = LocalContext.current
    val deviceSecure = context.getSystemService(KeyguardManager::class.java).isDeviceSecure
    var verified by remember { mutableStateOf(!deviceSecure) }
    val owner = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        verified = it.resultCode == Activity.RESULT_OK
    }
    var secret by remember { mutableStateOf("") }
    var repeat by remember { mutableStateOf("") }
    CareDialog(
        title = if (setup) "设置管理员口令" else "验证管理员口令",
        close = close,
        confirm = {
            model.enterAdmin(secret, repeat.takeIf { setup }, verified)
            secret = ""
            repeat = ""
        },
        confirmLabel = if (setup) "设置并进入" else "进入管理",
        confirmEnabled = !model.authenticating && secret.isNotBlank() && (!setup || verified),
    ) {
        if (setup && deviceSecure && !verified) {
            Body("首次设置时，先用手机锁屏凭据确认由设备持有人操作。")
            OutlinedButton(onClick = { lockIntent(context)?.let(owner::launch) }) { Text("验证手机锁屏凭据") }
        }
        if (!setup || verified) {
            if (setup) Body("口令至少 6 位，用于更改药品计划、历史记录和设置。")
            PasswordInput("管理员口令", secret) { secret = it }
            if (setup) PasswordInput("再次输入", repeat) { repeat = it }
        }
        if (model.authenticating) LinearProgressIndicator(Modifier.fillMaxWidth())
        model.authError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    }
}

@Composable
private fun PasswordInput(label: String, value: String, set: (String) -> Unit) {
    OutlinedTextField(
        value, { if (it.length <= 64) set(it) }, Modifier.fillMaxWidth(),
        label = { Text(label) }, singleLine = true, visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
    )
}

@Composable
internal fun VisitRecordDetail(visit: Visit, close: () -> Unit, show: (Sheet) -> Unit, model: CareViewModel) {
    CareDialog("就诊详情", close) {
        Title(visit.hospital)
        Body(listOf(visit.date.toString(), visit.department).filter(String::isNotBlank).joinToString(" · "))
        if (visit.notes.isNotBlank()) Panel { Title("就诊要点"); Body(visit.notes) }
        if (visit.advice.isNotBlank()) Panel { Title("医嘱"); Body(visit.advice) }
        AttachmentGallery(visit.attachments)
        if (model.isAdmin) {
            TextButton(onClick = { show(Sheet.VisitForm(visit)) }) { Text("更正就诊") }
            TextButton(onClick = { show(Sheet.EventForm(EventKind.VISIT, suggestedTitle = "${visit.hospital}复诊")) }) {
                Text("安排复诊")
            }
            DeleteRecordButton {
                model.saveAdmin("删除就诊记录", { it.copy(visits = it.visits.filterNot { item -> item.id == visit.id }) }, close)
            }
        }
    }
}

@Composable
internal fun PickupRecordDetail(pickup: Pickup, state: CareState, close: () -> Unit, show: (Sheet) -> Unit, model: CareViewModel) {
    CareDialog("配药详情", close) {
        Title(pickup.location)
        Body(pickup.date.toString())
        pickup.lines.forEach { line ->
            val medicine = state.medicine(line.medicineId)
            Body("${medicine.name} · ${line.amount.label()} ${medicine.unit}")
            line.packages?.takeIf { it.sealed != SealedStock() }?.let { Body(it.label(medicine.unit)) }
        }
        AttachmentGallery(pickup.attachments)
        if (model.isAdmin) {
            TextButton(onClick = { show(Sheet.PickupForm(item = pickup)) }) { Text("更正配药") }
            DeleteRecordButton("撤销配药并扣回本次入库数量？") {
                model.saveAdmin("撤销配药记录", { it.deletePickup(pickup.id, LocalDateTime.now()) }, close)
            }
        }
    }
}

@Composable
internal fun SymptomRecordDetail(symptom: Symptom, close: () -> Unit, show: (Sheet) -> Unit, model: CareViewModel) {
    CareDialog("病情详情", close) {
        Body("开始时间 · ${symptom.at.toLocalDate()} ${symptom.at.toLocalTime().format(hourMinute)}")
        if (symptom.notes.isNotBlank()) Body(symptom.notes)
        AttachmentGallery(symptom.attachments)
        if (model.isAdmin) {
            TextButton(onClick = { show(Sheet.SymptomForm(symptom)) }) { Text("更正记录") }
            DeleteRecordButton {
                model.saveAdmin("删除病情记录", { it.copy(symptoms = it.symptoms.filterNot { item -> item.id == symptom.id }) }, close)
            }
        }
    }
}

@Composable
internal fun EventRecordDetail(event: CareEvent, close: () -> Unit, show: (Sheet) -> Unit) {
    CareDialog(event.kind.label, close) {
        Title(event.title)
        Body("${event.at.readable()} · ${event.status.label}")
        if (!event.finished) Button(onClick = {
            show(if (event.kind == EventKind.VISIT) Sheet.VisitForm(event = event) else Sheet.PickupForm(event = event))
        }) { Text(if (event.kind == EventKind.VISIT) "记就诊" else "记配药") }
    }
}

@Composable
private fun DeleteRecordButton(prompt: String = "删除这条记录及其附件？", remove: () -> Unit) {
    var confirm by remember { mutableStateOf(false) }
    TextButton(onClick = { confirm = true }) { Text("删除记录") }
    if (confirm) {
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text(prompt) },
            confirmButton = { TextButton(onClick = { confirm = false; remove() }) { Text("确认删除") } },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text("取消") } },
        )
    }
}
