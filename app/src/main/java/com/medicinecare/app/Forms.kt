@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.medicinecare.app

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.mapSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import java.math.BigDecimal
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle

private val timeInput = DateTimeFormatter.ofPattern("HH:mm").withResolverStyle(ResolverStyle.STRICT)
private fun parseTime(text: String): LocalTime? = runCatching { LocalTime.parse(text.trim(), timeInput) }.getOrNull()
private fun parseDate(text: String): LocalDate? = runCatching { LocalDate.parse(text.trim()) }.getOrNull()

@Composable
internal fun CareDialog(
    title: String,
    close: () -> Unit,
    confirm: (() -> Unit)? = null,
    confirmLabel: String = "保存",
    content: @Composable ColumnScope.() -> Unit,
) {
    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 24.dp)) {
            Surface(
                shape = MaterialTheme.shapes.extraLarge,
                color = paper,
                modifier = Modifier.widthIn(max = 540.dp).fillMaxWidth().heightIn(max = maxHeight),
            ) {
                Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(title, style = MaterialTheme.typography.headlineSmall)
                    Column(
                        Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        content = content,
                    )
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        TextButton(onClick = close) { Text(if (confirm == null) "关闭" else "取消") }
                        if (confirm != null) Button(onClick = confirm) { Text(confirmLabel) }
                    }
                }
            }
        }
    }
}

@Composable
internal fun Field(
    label: String,
    value: String,
    change: (String) -> Unit,
    number: Boolean = false,
    multiline: Boolean = false,
    supporting: String? = null,
) {
    OutlinedTextField(
        value = value,
        onValueChange = change,
        label = { Text(label) },
        singleLine = !multiline,
        minLines = if (multiline) 2 else 1,
        keyboardOptions = KeyboardOptions(keyboardType = if (number) KeyboardType.Decimal else KeyboardType.Text),
        supportingText = supporting?.let { text -> { Text(text) } },
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun DateField(label: String, value: String, change: (String) -> Unit) {
    val context = LocalContext.current
    OutlinedTextField(
        value = value,
        onValueChange = change,
        label = { Text(label) },
        singleLine = true,
        placeholder = { Text("YYYY-MM-DD") },
        trailingIcon = {
            IconButton(onClick = {
                val date = parseDate(value) ?: LocalDate.now()
                DatePickerDialog(context, { _, y, m, d -> change(LocalDate.of(y, m + 1, d).toString()) },
                    date.year, date.monthValue - 1, date.dayOfMonth).show()
            }) { Icon(Icons.Default.DateRange, contentDescription = "选择$label") }
        },
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun TimeField(label: String, value: String, change: (String) -> Unit) {
    val context = LocalContext.current
    OutlinedTextField(
        value = value,
        onValueChange = change,
        label = { Text(label) },
        singleLine = true,
        placeholder = { Text("HH:mm") },
        trailingIcon = {
            TextButton(onClick = {
                val time = parseTime(value) ?: LocalTime.of(8, 0)
                TimePickerDialog(context, { _, h, m -> change(LocalTime.of(h, m).format(hourMinute)) },
                    time.hour, time.minute, true).show()
            }) { Text("选择") }
        },
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun Failure(message: String?) {
    if (message != null) Text(message, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
}

@Composable
internal fun MedicineEditor(
    previous: Medicine?,
    close: () -> Unit,
    save: (Medicine, BigDecimal?) -> Unit,
) {
    var name by rememberSaveable { mutableStateOf(previous?.name.orEmpty()) }
    var unit by rememberSaveable { mutableStateOf(previous?.unit ?: "片") }
    var stock by rememberSaveable { mutableStateOf("") }
    var threshold by rememberSaveable { mutableStateOf(previous?.threshold?.label().orEmpty()) }
    var planned by rememberSaveable { mutableStateOf(previous == null || previous.plan != null) }
    val original = previous?.plan
    var amount by rememberSaveable { mutableStateOf(original?.dose?.label() ?: "1") }
    var times by rememberSaveable { mutableStateOf(original?.times?.joinToString("，") { it.format(hourMinute) } ?: "08:00") }
    var days by rememberSaveable { mutableIntStateOf(original?.days?.sumOf { 1 shl (it.value - 1) } ?: 127) }
    var start by rememberSaveable { mutableStateOf(original?.start?.toString() ?: LocalDate.now().toString()) }
    var end by rememberSaveable { mutableStateOf(original?.end?.toString().orEmpty()) }
    var error by rememberSaveable { mutableStateOf<String?>(null) }
    CareDialog(if (previous == null) "添加药品" else "编辑药品", close, confirm = {
        val opening = stock.trim().toBigDecimalOrNull()
        val limit = threshold.trim().toBigDecimalOrNull()
        val dose = amount.trim().toBigDecimalOrNull()
        val enteredTimes = times.split('，', ',', '、').map(::parseTime)
        val begins = parseDate(start)
        val ends = parseDate(end)
        error = when {
            name.isBlank() || unit.isBlank() -> "请填写药名和库存单位。"
            stock.isNotBlank() && (opening == null || opening.signum() < 0) -> "请输入有效的初始库存。"
            threshold.isNotBlank() && (limit == null || limit.signum() < 0) -> "请输入有效的库存阈值。"
            planned && (dose == null || dose.signum() <= 0) -> "每次用量必须大于零。"
            planned && enteredTimes.any { it == null } -> "请按 08:00，20:00 的格式填写服药时间。"
            planned && days == 0 -> "请至少选择一个服药日。"
            planned && (begins == null || (end.isNotBlank() && (ends == null || ends < begins))) -> "请检查疗程起止日期。"
            else -> null
        }
        if (error == null) {
            val plan = if (planned) Plan(
                version = original?.version ?: id(),
                dose = requireNotNull(dose),
                times = enteredTimes.filterNotNull().distinct().sorted(),
                days = DayOfWeek.entries.filter { days and (1 shl (it.value - 1)) != 0 }.toSet(),
                start = requireNotNull(begins),
                end = ends,
                paused = original?.paused ?: false,
            ) else null
            save(Medicine(previous?.id ?: id(), name.trim(), unit.trim(), previous?.stock, limit, plan), opening)
        }
    }) {
        Field("药名", name, { name = it })
        if (previous == null) Field("单位", unit, { unit = it }, supporting = "例如片、粒、袋或毫升")
        else Body("库存单位 · $unit")
        if (previous == null) Field("初始库存（选填）", stock, { stock = it }, number = true)
        Field("低库存阈值（选填）", threshold, { threshold = it }, number = true, supporting = "剩余数量等于或低于阈值时提示")
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text("设置定时服药计划")
            Switch(checked = planned, onCheckedChange = { planned = it })
        }
        if (planned) {
            Field("每次用量（$unit）", amount, { amount = it }, number = true)
            Field("服药时间", times, { times = it }, supporting = "24 小时制，多个时间用逗号分开")
            Title("重复日期")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                listOf("一", "二", "三", "四", "五", "六", "日").forEachIndexed { index, label ->
                    val bit = 1 shl index
                    FilterChip(selected = days and bit != 0, onClick = { days = days xor bit }, label = { Text("周$label") })
                }
            }
            DateField("开始日期", start) { start = it }
            DateField("结束日期（选填）", end) { end = it }
        }
        Failure(error)
    }
}

@Composable
internal fun InventoryEditor(medicine: Medicine, close: () -> Unit, save: (BigDecimal) -> Unit) {
    var value by rememberSaveable { mutableStateOf(medicine.stock?.label().orEmpty()) }
    var error by rememberSaveable { mutableStateOf<String?>(null) }
    CareDialog("盘点 · ${medicine.name}", close, confirm = {
        val amount = value.trim().toBigDecimalOrNull()
        if (amount == null || amount.signum() < 0) error = "请输入零或更多的实际数量。" else save(amount)
    }) {
        Field("实际库存（${medicine.unit}）", value, { value = it }, number = true)
        Failure(error)
    }
}

@Composable
internal fun DoseEditor(
    state: CareState,
    form: Sheet.DoseForm,
    close: () -> Unit,
    save: (DoseTask, BigDecimal, LocalDateTime, Boolean) -> Unit,
) {
    val medicine = state.medicine(form.medicineId)
    val existing = form.task?.let { state.doses[it.id] }
    val defaultTime = remember { LocalDateTime.now() }
    val defaultActual = existing?.actual ?: defaultTime
    val defaultAmount = existing?.amount ?: form.task?.amount ?: medicine.plan?.dose ?: BigDecimal.ONE
    var amount by rememberSaveable { mutableStateOf(defaultAmount.label()) }
    var date by rememberSaveable { mutableStateOf(defaultActual.toLocalDate().toString()) }
    var time by rememberSaveable { mutableStateOf(defaultActual.toLocalTime().format(hourMinute)) }
    val manualId = rememberSaveable { id() }
    var error by rememberSaveable { mutableStateOf<String?>(null) }
    val editing = existing?.status == DoseStatus.TAKEN
    val title = when {
        editing -> "修改服药记录"
        form.task == null -> "补记服药"
        else -> "确认服药"
    }
    CareDialog(title, close, confirm = {
        val taken = amount.trim().toBigDecimalOrNull()
        val day = parseDate(date)
        val clock = parseTime(time)
        val actual = if (day != null && clock != null) day.atTime(clock) else null
        error = when {
            taken == null || taken.signum() <= 0 -> "请输入大于零的实际用量。"
            actual == null || actual > LocalDateTime.now() -> "请输入有效且未超过当前时间的服药时间。"
            else -> null
        }
        if (error == null && actual != null && taken != null) {
            val task = form.task ?: DoseTask(manualId, medicine.id, actual, taken)
            try {
                save(task, taken, actual, editing)
            } catch (failure: IllegalArgumentException) {
                error = failure.message
            }
        }
    }) {
        Title(medicine.name)
        if (form.task != null && existing?.manual != true) Body("计划时间 · ${form.task.scheduled.readable()}")
        Body(medicine.stock?.let { "当前库存 · ${it.label()} ${medicine.unit}" } ?: "尚未登记库存")
        Field("实际用量（${medicine.unit}）", amount, { amount = it }, number = true)
        DateField("实际日期", date) { date = it }
        TimeField("实际时间", time) { time = it }
        Failure(error)
    }
}

@Composable
internal fun VisitEditor(previous: Visit?, event: CareEvent?, close: () -> Unit, save: (Visit) -> Unit) {
    var date by rememberSaveable { mutableStateOf(previous?.date?.toString() ?: LocalDate.now().toString()) }
    var hospital by rememberSaveable { mutableStateOf(previous?.hospital.orEmpty()) }
    var department by rememberSaveable { mutableStateOf(previous?.department.orEmpty()) }
    var notes by rememberSaveable { mutableStateOf(previous?.notes ?: event?.title.orEmpty()) }
    var advice by rememberSaveable { mutableStateOf(previous?.advice.orEmpty()) }
    var error by rememberSaveable { mutableStateOf<String?>(null) }
    CareDialog(if (previous == null) "新增就诊" else "编辑就诊", close, confirm = {
        val day = parseDate(date)
        if (day == null || day > LocalDate.now() || hospital.isBlank()) {
            error = "请填写医院及有效的就诊日期。"
        } else {
            save(Visit(previous?.id ?: id(), day, hospital.trim(), department.trim(), notes.trim(), advice.trim(),
                previous?.attachments.orEmpty()))
        }
    }) {
        DateField("就诊日期", date) { date = it }
        Field("医院或诊所", hospital, { hospital = it })
        Field("科室（选填）", department, { department = it })
        Field("就诊要点（选填）", notes, { notes = it }, multiline = true)
        Field("医嘱（选填）", advice, { advice = it }, multiline = true)
        if (previous == null) Body("保存后可在详情页添加图片和录音。")
        Failure(error)
    }
}

private val pickupAmountsSaver = mapSaver<Map<String, String>>(
    save = { it },
    restore = { values -> values.mapValues { it.value as String } },
)

@Composable
internal fun PickupEditor(medicines: List<Medicine>, form: Sheet.PickupForm, close: () -> Unit, save: (Pickup) -> Unit) {
    var date by rememberSaveable { mutableStateOf(LocalDate.now().toString()) }
    var location by rememberSaveable { mutableStateOf(form.event?.title.orEmpty()) }
    var amounts by rememberSaveable(stateSaver = pickupAmountsSaver) {
        mutableStateOf(form.medicineId?.let { mapOf(it to "1") } ?: emptyMap())
    }
    val pickupId = rememberSaveable { id() }
    var error by rememberSaveable { mutableStateOf<String?>(null) }
    CareDialog("登记配药入库", close, confirm = {
        val day = parseDate(date)
        val entered = amounts.filterValues { it.isNotBlank() }.mapValues { it.value.trim().toBigDecimalOrNull() }
        error = when {
            day == null || day > LocalDate.now() || location.isBlank() -> "请填写取药地点及有效的日期。"
            entered.isEmpty() || entered.values.any { it == null || it.signum() <= 0 } -> "请至少填写一种药品的实际入库数量。"
            else -> null
        }
        if (error == null && day != null) {
            save(Pickup(pickupId, day, location.trim(), entered.map { PickupLine(it.key, requireNotNull(it.value)) }))
        }
    }, confirmLabel = "确认入库") {
        DateField("实际取药日期", date) { date = it }
        Field("取药地点", location, { location = it })
        if (medicines.isEmpty()) Body("请先在药品页添加需要入库的药品。")
        else Body("只填写实际拿到的药品数量。")
        medicines.forEach { medicine ->
            Field("${medicine.name}（${medicine.unit}）", amounts[medicine.id].orEmpty(), { value -> amounts = amounts + (medicine.id to value) }, number = true)
        }
        Failure(error)
    }
}

@Composable
internal fun EventEditor(
    kind: EventKind,
    previous: CareEvent?,
    suggestedTitle: String,
    close: () -> Unit,
    show: (Sheet) -> Unit,
    update: ((CareState) -> CareState) -> Unit,
) {
    var title by rememberSaveable { mutableStateOf(previous?.title ?: suggestedTitle) }
    var date by rememberSaveable { mutableStateOf(previous?.at?.toLocalDate()?.toString() ?: LocalDate.now().plusDays(1).toString()) }
    var time by rememberSaveable { mutableStateOf(previous?.at?.toLocalTime()?.format(hourMinute) ?: "09:00") }
    var lead by rememberSaveable { mutableStateOf(previous?.leadDays?.toString() ?: "0") }
    var error by rememberSaveable { mutableStateOf<String?>(null) }
    val confirm: (() -> Unit)? = if (previous?.finished == true) null else ({
        val day = parseDate(date)
        val clock = parseTime(time)
        val leadDays = lead.trim().toIntOrNull()
        if (title.isBlank() || day == null || clock == null || leadDays == null || leadDays !in 0..365) {
            error = "请检查名称、日期、时间及提前天数（0–365）。"
        } else {
            update { it.saveEvent(CareEvent(previous?.id ?: id(), kind, title.trim(), day.atTime(clock), leadDays)) }
            close()
        }
    })
    CareDialog(if (previous == null) "添加${kind.label}提醒" else "${kind.label}安排", close, confirm) {
        if (previous?.finished == true) {
            Title(previous.title)
            Body("${previous.at.readable()} · ${previous.status.label}")
        } else {
            Field("事项名称", title, { title = it })
            DateField("安排日期", date) { date = it }
            TimeField("安排时间", time) { time = it }
            Field("提前天数", lead, { lead = it }, number = true)
            val day = parseDate(date)
            val clock = parseTime(time)
            val leadDays = lead.trim().toIntOrNull()
            if (day != null && clock != null && leadDays != null && leadDays in 0..365) {
                Body("演示提醒 · ${day.atTime(clock).minusDays(leadDays.toLong()).readable()}")
            }
            if (previous != null) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    TextButton(onClick = {
                        show(if (kind == EventKind.VISIT) Sheet.VisitForm(event = previous) else Sheet.PickupForm(event = previous))
                    }) { Text(if (kind == EventKind.VISIT) "登记就诊" else "登记取药入库") }
                    TextButton(onClick = {
                        update { it.saveEvent(previous.copy(status = EventStatus.CANCELLED)) }
                        close()
                    }) { Text("取消此安排") }
                }
            }
            Failure(error)
        }
    }
}
