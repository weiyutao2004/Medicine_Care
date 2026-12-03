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
private fun DoseField(label: String, value: String, change: (String) -> Unit) {
    Field(label, value, change, number = true)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        val current = parseQuantity(value)
        listOf("1/4", "1/2", "3/4", "1").forEach { fraction ->
            FilterChip(
                selected = current?.compareTo(parseQuantity(fraction)) == 0,
                onClick = { change(fraction) },
                label = { Text(fraction) },
            )
        }
    }
}

private data class StockInput(
    val boxes: String = "",
    val blisters: String = "",
    val loose: String = "",
) : java.io.Serializable {
    val blank: Boolean get() = boxes.isBlank() && blisters.isBlank() && loose.isBlank()

    fun count(packaging: Packaging): StockCount? {
        val boxCount = if (packaging.blistersPerBox == null) 0 else wholeCount(boxes) ?: return null
        val blisterCount = if (packaging.unitsPerBlister == null) 0 else wholeCount(blisters) ?: return null
        val looseCount = if (loose.isBlank()) BigDecimal.ZERO else parseQuantity(loose) ?: return null
        if (looseCount.signum() < 0) return null
        return StockCount(SealedStock(boxCount, blisterCount), looseCount)
    }

    private fun wholeCount(value: String): Long? =
        if (value.isBlank()) 0 else value.trim().toLongOrNull()?.takeIf { it in 0..1_000_000 }

    companion object {
        fun from(medicine: Medicine) = StockInput(
            medicine.sealed.boxes.toString(), medicine.sealed.blisters.toString(), medicine.loose?.doseLabel().orEmpty(),
        )
    }
}

@Composable
private fun StockFields(packaging: Packaging, unit: String, input: StockInput, change: (StockInput) -> Unit) {
    if (packaging.blistersPerBox != null) {
        Field("整盒数量", input.boxes, { change(input.copy(boxes = it)) }, number = true)
    }
    if (packaging.unitsPerBlister != null) {
        Field("散出的整板数量", input.blisters, { change(input.copy(blisters = it)) }, number = true)
    }
    Field(if (packaging.unitsPerBlister == null) "数量（$unit）" else "散装数量（$unit）",
        input.loose, { change(input.copy(loose = it)) }, number = true)
    if (packaging.unitsPerBlister != null && !input.blank) {
        input.count(packaging)?.let { Body("合计 ${it.total(packaging).label()} $unit") }
    }
}

private fun packagingInput(units: String, boards: String): Packaging? {
    val unitsPerBlister = units.trim().toIntOrNull()
    val blistersPerBox = boards.trim().toIntOrNull()
    if (units.isNotBlank() && unitsPerBlister !in 1..10_000) return null
    if (boards.isNotBlank() && (unitsPerBlister == null || blistersPerBox !in 1..10_000)) return null
    return Packaging(unitsPerBlister, blistersPerBox)
}

@Composable
internal fun MedicineEditor(
    previous: Medicine?,
    close: () -> Unit,
    save: (Medicine, StockCount?) -> Unit,
) {
    val medicineId = rememberSaveable { previous?.id ?: id() }
    var name by rememberSaveable { mutableStateOf(previous?.name.orEmpty()) }
    var unit by rememberSaveable { mutableStateOf(previous?.unit ?: "片") }
    var stock by rememberSaveable { mutableStateOf(StockInput()) }
    var units by rememberSaveable { mutableStateOf(previous?.packaging?.unitsPerBlister?.toString().orEmpty()) }
    var boards by rememberSaveable { mutableStateOf(previous?.packaging?.blistersPerBox?.toString().orEmpty()) }
    val packaging = packagingInput(units, boards)
    val hasSealedStock = previous != null && previous.sealed != SealedStock()
    var threshold by rememberSaveable { mutableStateOf(previous?.threshold?.label().orEmpty()) }
    var planned by rememberSaveable { mutableStateOf(previous == null || previous.plan != null) }
    val original = previous?.plan
    var amount by rememberSaveable { mutableStateOf(original?.dose?.doseLabel() ?: "1") }
    var times by rememberSaveable { mutableStateOf(original?.times?.joinToString("，") { it.format(hourMinute) } ?: "08:00") }
    var days by rememberSaveable { mutableIntStateOf(original?.days?.sumOf { 1 shl (it.value - 1) } ?: 127) }
    var start by rememberSaveable { mutableStateOf(original?.start?.toString() ?: LocalDate.now().toString()) }
    var end by rememberSaveable { mutableStateOf(original?.end?.toString().orEmpty()) }
    var error by rememberSaveable { mutableStateOf<String?>(null) }
    CareDialog(if (previous == null) "添加药品" else "编辑药品", close, confirm = {
        val opening = packaging?.let { stock.count(it) }
        val limit = parseQuantity(threshold)
        val dose = parseQuantity(amount)
        val enteredTimes = times.split('，', ',', '、').map(::parseTime)
        val begins = parseDate(start)
        val ends = parseDate(end)
        error = when {
            name.isBlank() || unit.isBlank() -> "请填写药名和库存单位。"
            packaging == null -> "请填写有效的每板数量和每盒板数。"
            hasSealedStock && packaging != previous?.packaging -> "库存中仍有整盒或整板。请先盘点为实际包装状态，再修改规格。"
            !stock.blank && opening == null -> "请输入有效的初始库存。"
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
            save(Medicine(medicineId, name.trim(), unit.trim(), previous?.stock, limit, plan,
                requireNotNull(packaging), previous?.sealed ?: SealedStock()), opening?.takeUnless { stock.blank })
        }
    }) {
        Field("药名", name, { name = it })
        if (previous == null) Field("单位", unit, { unit = it }, supporting = "例如片、粒、袋或毫升")
        else Body("库存单位 · $unit")
        Title("药品包装")
        Field("每板有几$unit（选填）", units, { units = it }, number = true)
        Field("每盒有几板（选填）", boards, { boards = it }, number = true,
            supporting = "填写包装规格后，可按整盒、散出的整板和散装数量盘点")
        if (previous == null) {
            Title("初始库存（选填）")
            StockFields(packaging ?: Packaging(), unit, stock) { stock = it }
        }
        Field("低库存阈值（选填）", threshold, { threshold = it }, number = true, supporting = "剩余数量等于或低于阈值时提示")
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text("设置定时服药计划")
            Switch(checked = planned, onCheckedChange = { planned = it })
        }
        if (planned) {
            DoseField("每次用量（$unit）", amount) { amount = it }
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
internal fun InventoryEditor(medicine: Medicine, close: () -> Unit, save: (StockCount) -> Unit) {
    var input by rememberSaveable { mutableStateOf(StockInput.from(medicine)) }
    var error by rememberSaveable { mutableStateOf<String?>(null) }
    CareDialog("盘点 · ${medicine.name}", close, confirm = {
        val count = input.count(medicine.packaging)
        if (count == null) error = "整盒和整板请填非负整数，散装数量可以填小数。" else save(count)
    }) {
        if (medicine.packaging.unitsPerBlister != null) Body("整盒内的药板无需在整板一栏重复计数。")
        StockFields(medicine.packaging, medicine.unit, input) { input = it }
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
    var amount by rememberSaveable { mutableStateOf(defaultAmount.doseLabel()) }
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
        val taken = parseQuantity(amount)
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
        Body("当前库存 · ${medicine.stockLabel()}")
        DoseField("实际用量（${medicine.unit}）", amount) { amount = it }
        DateField("实际日期", date) { date = it }
        TimeField("实际时间", time) { time = it }
        Failure(error)
    }
}

@Composable
internal fun VisitEditor(previous: Visit?, event: CareEvent?, close: () -> Unit, save: (Visit) -> Unit) {
    val visitId = rememberSaveable { previous?.id ?: id() }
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
            save(Visit(visitId, day, hospital.trim(), department.trim(), notes.trim(), advice.trim(),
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

private val pickupAmountsSaver = mapSaver<Map<String, StockInput>>(
    save = { it },
    restore = { values -> values.mapValues { it.value as StockInput } },
)

@Composable
internal fun PickupEditor(medicines: List<Medicine>, form: Sheet.PickupForm, close: () -> Unit, save: (Pickup) -> Unit) {
    var date by rememberSaveable { mutableStateOf(LocalDate.now().toString()) }
    var location by rememberSaveable { mutableStateOf(form.event?.title.orEmpty()) }
    var amounts by rememberSaveable(stateSaver = pickupAmountsSaver) {
        mutableStateOf(form.medicineId?.let { mapOf(it to StockInput()) } ?: emptyMap())
    }
    val pickupId = rememberSaveable { id() }
    var error by rememberSaveable { mutableStateOf<String?>(null) }
    CareDialog("登记配药入库", close, confirm = {
        val day = parseDate(date)
        val chosen = medicines.filter { amounts.containsKey(it.id) }
        val entered = chosen.mapNotNull { medicine ->
            val count = amounts[medicine.id]?.count(medicine.packaging) ?: return@mapNotNull null
            val quantity = count.total(medicine.packaging)
            if (quantity.signum() <= 0) null else PickupLine(medicine.id, quantity, count)
        }
        error = when {
            day == null || day > LocalDate.now() || location.isBlank() -> "请填写取药地点及有效的日期。"
            entered.isEmpty() || entered.size != chosen.size -> "请至少填写一种药品的实际入库数量。"
            else -> null
        }
        if (error == null && day != null) {
            save(Pickup(pickupId, day, location.trim(), entered))
        }
    }, confirmLabel = "确认入库") {
        DateField("实际取药日期", date) { date = it }
        Field("取药地点", location, { location = it })
        if (medicines.isEmpty()) Body("请先在药品页添加需要入库的药品。")
        else Body("只填写实际拿到的药品数量。")
        medicines.forEach { medicine ->
            val input = amounts[medicine.id]
            FilterChip(selected = input != null,
                onClick = { amounts = if (input == null) amounts + (medicine.id to StockInput()) else amounts - medicine.id },
                label = { Text(medicine.name) })
            if (input != null) StockFields(medicine.packaging, medicine.unit, input) {
                amounts = amounts + (medicine.id to it)
            }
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
    val eventId = rememberSaveable { previous?.id ?: id() }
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
            update { it.saveEvent(CareEvent(eventId, kind, title.trim(), day.atTime(clock), leadDays)) }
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
                Body("提醒 · ${day.atTime(clock).minusDays(leadDays.toLong()).readable()}")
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
