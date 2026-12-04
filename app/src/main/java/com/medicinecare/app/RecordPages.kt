@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.medicinecare.app

import android.app.Activity
import android.app.KeyguardManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.ViewConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import java.time.LocalDate
import java.time.LocalDateTime

@Composable
internal fun RecordPage(isAdmin: Boolean, show: (Sheet) -> Unit) {
    PageHeader("记一笔")
    val actions = listOf(
        "添加复诊计划" to Sheet.EventForm(EventKind.VISIT),
        "添加配药计划" to Sheet.EventForm(EventKind.PICKUP),
        "记就诊" to Sheet.VisitForm(),
        "记配药" to Sheet.PickupForm(),
        "记不舒服" to Sheet.SymptomForm(),
    )
    actions.forEach { (label, destination) ->
        Button(onClick = { show(destination) }, Modifier.fillMaxWidth().heightIn(min = 60.dp)) {
            Text(label, style = MaterialTheme.typography.titleLarge)
        }
    }
    if (isAdmin) {
        OutlinedButton(onClick = { show(Sheet.ChooseMedicine) }, Modifier.fillMaxWidth().heightIn(min = 54.dp)) {
            Text("补记服药")
        }
    }
}

@Composable
internal fun InventoryPage(state: CareState, today: LocalDate, isAdmin: Boolean, show: (Sheet) -> Unit) {
    val medicines = state.medicines.filterNot { it.archived }
    val latestPickups = remember(state.pickups) { state.pickups.latestByMedicine() }
    val forecasts = remember(medicines, state.doses, today) {
        val records = state.doses.values.groupBy { it.task.medicineId }
        medicines.associate { it.id to it.forecastStock(today, records[it.id].orEmpty()) }
    }
    PageHeader("药品库存")
    if (isAdmin && state.medicines.count { !it.deleted } > 1) {
        OutlinedButton(onClick = { show(Sheet.SortMedicines) }) { Text("排序") }
    }
    Panel {
        if (medicines.isEmpty()) {
            Body("暂无药品库存")
        } else {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("药品", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                Text("当前库存", Modifier.weight(1.15f), style = MaterialTheme.typography.titleSmall)
                Text("预计用完", Modifier.weight(1.15f), style = MaterialTheme.typography.titleSmall)
            }
            val lowStockIds = state.lowStock.map { it.id }.toSet()
            medicines.forEach { medicine ->
                val forecast = forecasts.getValue(medicine.id)
                HorizontalDivider()
                Row(
                    Modifier.fillMaxWidth().padding(vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Column(Modifier.weight(1f)) {
                        Title(medicine.name)
                        if (medicine.id in lowStockIds) Body("库存偏低", amber)
                    }
                    Column(Modifier.weight(1.15f)) {
                        val amount = medicine.stock
                        if (amount == null) Body("库存待登记")
                        else {
                            val estimate = if (medicine.looseEstimated) "约 " else ""
                            Title("$estimate${amount.doseLabel()} ${medicine.unit}")
                            if (medicine.packaging.hasPackages) {
                                Body(medicine.countedStock().label(medicine.unit))
                            }
                        }
                    }
                    Column(Modifier.weight(1.15f)) {
                        StockForecastCell(forecast, today)
                    }
                }
                if (medicine.looseEstimated) Body("散装数量为估算，预计用完时间是估计值", amber)
                latestPickups[medicine.id]?.let { pickup ->
                    val next = pickup.nextEligibleDate
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Body("上次配药 ${pickup.date.stockDate(today)}")
                        if (next != null) Body("下次可配药 ${next.stockDate(today)}")
                    }
                    if (next != null && forecast.runsOutBefore(next, today)) {
                        Status("警告 · 配药日前可能缺药", cream, amber)
                    }
                }
                TextButton(
                    onClick = { show(Sheet.MedicineDetail(medicine.id, readOnly = !isAdmin)) },
                    modifier = Modifier.testTag("stock-detail-${medicine.id}"),
                ) { Text("详情") }
            }
        }
    }
}

@Composable
private fun StockForecastCell(forecast: StockForecast, today: LocalDate) {
    when (forecast) {
        StockForecast.UnknownStock -> Body("待登记库存")
        StockForecast.Empty -> Title("已用完")
        StockForecast.NoSchedule -> Body("无待服计划")
        StockForecast.EnoughForPlan -> Body("疗程内够用")
        StockForecast.BeyondCalendar -> Body("预计长期够用")
        is StockForecast.Ends -> {
            val days = forecast.date.toEpochDay() - today.toEpochDay() + if (forecast.insufficient) 0 else 1
            val date = forecast.date.stockDate(today)
            Title(if (days == 0L) "不足 1 天" else "约 $days 天")
            Body(if (forecast.insufficient) "${date}起不足一剂" else "${date}用完")
        }
    }
}

private fun LocalDate.stockDate(today: LocalDate): String =
    if (year == today.year) format(dateLabel) else "${year}年${format(dateLabel)}"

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
        close = { if (!model.authenticating) close() },
        confirm = {
            model.enterAdmin(secret, repeat.takeIf { setup }, verified)
            secret = ""
            repeat = ""
        },
        confirmLabel = if (setup) "设置并进入" else "进入管理",
        confirmEnabled = !model.authenticating && secret.isNotBlank() && (!setup || verified),
        error = model.authError,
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
        if (!setup) TextButton(onClick = model::beginAdminRecovery, enabled = !model.authenticating) {
            Text("忘记口令")
        }
        if (model.authenticating) LinearProgressIndicator(Modifier.fillMaxWidth())
    }
}

@Composable
internal fun AdminRecoveryDialog(model: CareViewModel, close: () -> Unit, completed: () -> Unit) {
    val context = LocalContext.current
    val deviceSecure = context.getSystemService(KeyguardManager::class.java).isDeviceSecure
    var deviceVerified by remember { mutableStateOf(false) }
    var held by remember { mutableStateOf(false) }
    var confirmed by remember { mutableStateOf(false) }
    var hint by remember { mutableStateOf<String?>(null) }
    var secret by remember { mutableStateOf("") }
    var repeat by remember { mutableStateOf("") }
    val owner = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        deviceVerified = it.resultCode == Activity.RESULT_OK
    }
    val verified = if (deviceSecure) deviceVerified else confirmed
    CareDialog(
        title = "重设管理员口令",
        close = { if (!model.authenticating) close() },
        confirm = if (verified) ({ model.resetAdmin(secret, repeat, deviceVerified, confirmed, completed) }) else null,
        confirmLabel = "保存新口令",
        confirmEnabled = !model.authenticating && secret.isNotBlank() && repeat.isNotBlank(),
        error = model.authError ?: hint,
    ) {
        Body("重设后可以继续使用原来的用药、就诊和库存记录。")
        when {
            verified -> {
                Body("新口令至少 6 位。保存后可用新口令进入管理。")
                PasswordInput("新管理员口令", secret) { secret = it }
                PasswordInput("再次输入新口令", repeat) { repeat = it }
            }
            deviceSecure -> {
                Body("使用当前手机的锁屏 PIN、密码或图案验证。")
                OutlinedButton(onClick = {
                    val intent = lockIntent(context, "重设管理员口令")
                    if (intent != null) owner.launch(intent)
                    else hint = "暂时无法打开手机锁屏验证，请重新打开恢复页面。"
                }) { Text("验证手机锁屏凭据") }
            }
            held -> {
                Body("确认后可以设置新管理员口令，原口令将失效。")
                Button(onClick = { confirmed = true }) { Text("确认重设") }
            }
            else -> {
                Body("这台手机未设置锁屏。请按住下方按钮 3 秒，再确认重设。")
                val configuration = LocalViewConfiguration.current
                val holdConfiguration = remember(configuration) {
                    object : ViewConfiguration by configuration {
                        override val longPressTimeoutMillis = 3_000L
                    }
                }
                CompositionLocalProvider(LocalViewConfiguration provides holdConfiguration) {
                    OutlinedCard(Modifier.fillMaxWidth().combinedClickable(
                        role = Role.Button,
                        onClick = { hint = "请按住按钮 3 秒。" },
                        onLongClick = { held = true; hint = null },
                        onLongClickLabel = "开始重设口令",
                    )) {
                        Text("按住 3 秒开始重设", Modifier.padding(14.dp))
                    }
                }
            }
        }
        if (model.authenticating) LinearProgressIndicator(Modifier.fillMaxWidth())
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
        pickup.intervalDays?.let { Body("配药间隔 · $it 天") }
        pickup.nextEligibleDate?.let { Body("下次可配药 $it") }
        pickup.lines.forEach { line ->
            val medicine = state.medicine(line.medicineId)
            Body("${medicine.name} · ${line.amount.label()} ${medicine.unit}")
            line.packages?.takeIf { it.bottled || it.directBox || it.sealed != SealedStock() }?.let { Body(it.label(medicine.unit)) }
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
