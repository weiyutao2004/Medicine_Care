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
import androidx.compose.runtime.saveable.listSaver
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
    confirmEnabled: Boolean = true,
    error: String? = null,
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
                    Failure(error)
                    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        TextButton(onClick = close) { Text(if (confirm == null) "关闭" else "取消") }
                        if (confirm != null) Button(onClick = confirm, enabled = confirmEnabled) { Text(confirmLabel) }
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
internal fun DateField(label: String, value: String, change: (String) -> Unit) {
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
internal fun Failure(message: String?) {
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
    val bottles: String = "",
    val looseEstimated: Boolean = false,
) : java.io.Serializable {
    fun isBlank(packaging: Packaging): Boolean = loose.isBlank() && !looseEstimated &&
        (!packaging.hasBoxes || boxes.isBlank()) &&
        (packaging.unitsPerBlister == null || blisters.isBlank()) &&
        (!packaging.isBottle || bottles.isBlank())

    fun count(packaging: Packaging): StockCount? {
        val boxCount = if (!packaging.hasBoxes) 0 else wholeCount(boxes) ?: return null
        val blisterCount = if (packaging.unitsPerBlister == null) 0 else wholeCount(blisters) ?: return null
        val bottleCount = if (!packaging.isBottle) 0 else wholeCount(bottles) ?: return null
        val looseCount = if (loose.isBlank()) BigDecimal.ZERO else parseQuantity(loose) ?: return null
        if (looseCount.signum() < 0 || (looseEstimated && loose.isBlank())) return null
        return StockCount(
            SealedStock(boxCount, blisterCount, bottleCount), looseCount,
            bottled = packaging.isBottle, directBox = packaging.unitsPerBox != null, looseEstimated = looseEstimated,
        )
    }

    private fun wholeCount(value: String): Long? =
        if (value.isBlank()) 0 else value.trim().toLongOrNull()?.takeIf { it in 0..1_000_000 }

    companion object {
        fun from(medicine: Medicine) = StockInput(
            medicine.sealed.boxes.toString(), medicine.sealed.blisters.toString(), medicine.loose?.doseLabel().orEmpty(),
            bottles = medicine.sealed.bottles.toString(),
            looseEstimated = medicine.looseEstimated,
        )
    }
}

@Composable
private fun StockFields(
    packaging: Packaging?,
    unit: String,
    input: StockInput,
    bottleMode: Boolean = packaging?.isBottle == true,
    allowEstimate: Boolean = false,
    change: (StockInput) -> Unit,
) {
    if (bottleMode) {
        Field("整瓶数量", input.bottles, { change(input.copy(bottles = it)) }, number = true)
    }
    if (packaging?.hasBoxes == true) {
        Field("整盒数量", input.boxes, { change(input.copy(boxes = it)) }, number = true)
    }
    if (packaging?.unitsPerBlister != null) {
        Field("散出的整板数量", input.blisters, { change(input.copy(blisters = it)) }, number = true)
    }
    val packaged = bottleMode || packaging?.hasPackages == true
    Field(if (packaged || allowEstimate) "散装数量（$unit）" else "数量（$unit）",
        input.loose, { change(input.copy(loose = it)) }, number = true)
    if (allowEstimate) {
        FilterChip(selected = input.looseEstimated, onClick = { change(input.copy(looseEstimated = !input.looseEstimated)) },
            label = { Text("模糊统计") })
        if (input.looseEstimated) Body("请填写大致的散装数量。预计用完日期会标注为估计值。")
    }
    if (packaging != null && packaging.hasPackages && !input.isBlank(packaging)) {
        input.count(packaging)?.let { Body("合计 ${if (it.looseEstimated) "约 " else ""}${it.total(packaging).label()} $unit") }
    }
}

private fun packagingInput(units: String, boards: String): Packaging? {
    val unitsPerBlister = units.trim().toIntOrNull()
    val blistersPerBox = boards.trim().toIntOrNull()
    if (units.isNotBlank() && unitsPerBlister !in 1..10_000) return null
    if (boards.isNotBlank() && (unitsPerBlister == null || blistersPerBox !in 1..10_000)) return null
    return Packaging(unitsPerBlister, blistersPerBox)
}

private data class ScheduleInput(
    val key: String = id(),
    val time: String = "",
    val amount: String = "1",
) : java.io.Serializable

private val scheduleSaver = listSaver<List<ScheduleInput>, ScheduleInput>(
    save = { it },
    restore = { it },
)

@Composable
internal fun MedicineEditor(
    previous: Medicine?,
    close: () -> Unit,
    save: (Medicine, StockCount?) -> Unit,
) {
    val medicineId = rememberSaveable { previous?.id ?: id() }
    val media = rememberMediaDraft(previous?.attachments.orEmpty())
    var name by rememberSaveable { mutableStateOf(previous?.name.orEmpty()) }
    var unit by rememberSaveable { mutableStateOf(previous?.unit ?: "片") }
    var stock by rememberSaveable { mutableStateOf(StockInput()) }
    var bottleMode by rememberSaveable { mutableStateOf(previous?.packaging?.isBottle == true) }
    var trackBlisters by rememberSaveable { mutableStateOf(previous?.packaging?.unitsPerBox == null) }
    var units by rememberSaveable { mutableStateOf(previous?.packaging?.unitsPerBlister?.toString().orEmpty()) }
    var boards by rememberSaveable { mutableStateOf(previous?.packaging?.blistersPerBox?.toString().orEmpty()) }
    var unitsPerBottle by rememberSaveable { mutableStateOf(previous?.packaging?.unitsPerBottle?.toString().orEmpty()) }
    var unitsPerBox by rememberSaveable { mutableStateOf(previous?.packaging?.unitsPerBox?.toString().orEmpty()) }
    val packaging = when {
        bottleMode -> unitsPerBottle.trim().toIntOrNull()?.takeIf { it in 1..10_000 }?.let { Packaging(unitsPerBottle = it) }
        trackBlisters -> packagingInput(units, boards)
        else -> unitsPerBox.trim().toIntOrNull()?.takeIf { it in 1..10_000 }?.let { Packaging(unitsPerBox = it) }
    }
    var threshold by rememberSaveable { mutableStateOf(previous?.threshold?.label().orEmpty()) }
    var planned by rememberSaveable { mutableStateOf(previous == null || previous.plan != null) }
    val original = previous?.plan
    var schedule by rememberSaveable(stateSaver = scheduleSaver) {
        mutableStateOf(original?.times?.sorted()?.map {
            ScheduleInput(time = it.format(hourMinute), amount = original.amountAt(it).doseLabel())
        } ?: listOf(ScheduleInput(time = "08:00")))
    }
    var days by rememberSaveable { mutableIntStateOf(original?.days?.sumOf { 1 shl (it.value - 1) } ?: 127) }
    var start by rememberSaveable { mutableStateOf(original?.start?.toString() ?: LocalDate.now().toString()) }
    var end by rememberSaveable { mutableStateOf(original?.end?.toString().orEmpty()) }
    var error by rememberSaveable { mutableStateOf<String?>(null) }
    CareDialog(if (previous == null) "添加药品" else "编辑药品", close, confirm = {
        val opening = packaging?.let { stock.count(it) }
        val limit = parseQuantity(threshold)
        val slots = schedule.map { parseTime(it.time) to parseQuantity(it.amount) }
        val validTimes = slots.mapNotNull { it.first }
        val amounts = slots.mapNotNull { (time, dose) -> if (time != null && dose != null) time to dose else null }.toMap()
        val begins = parseDate(start)
        val ends = parseDate(end)
        error = when {
            name.isBlank() || unit.isBlank() -> "请填写药名和库存单位。"
            packaging == null -> when {
                bottleMode -> "每瓶数量请填写 1–10000 的整数。"
                trackBlisters -> "请填写有效的每板数量和每盒板数。"
                else -> "每盒数量请填写 1–10000 的整数。"
            }
            previous != null && !previous.canUsePackaging(packaging) -> PACKAGING_CHANGE_REQUIRES_COUNT
            stock.looseEstimated && stock.loose.isBlank() -> "请填写大致的散装数量。"
            !stock.isBlank(packaging) && opening == null -> "请输入有效的初始库存。"
            threshold.isNotBlank() && (limit == null || limit.signum() < 0) -> "请输入有效的库存阈值。"
            planned && (schedule.isEmpty() || validTimes.size != schedule.size) -> "请为每个时段填写有效的时间。"
            planned && validTimes.distinct().size != validTimes.size -> "每个服药时间只能设置一次。"
            planned && (amounts.size != schedule.size || amounts.values.any { it.signum() <= 0 }) ->
                "请为每个时段填写大于零的用量。"
            planned && days == 0 -> "请至少选择一个服药日。"
            planned && (begins == null || (end.isNotBlank() && (ends == null || ends < begins))) -> "请检查疗程起止日期。"
            else -> null
        }
        if (error == null) {
            val plan = if (planned) Plan(
                version = original?.version ?: id(),
                dose = amounts.getValue(validTimes.min()),
                times = validTimes.sorted(),
                days = DayOfWeek.entries.filter { days and (1 shl (it.value - 1)) != 0 }.toSet(),
                start = requireNotNull(begins),
                end = ends,
                paused = original?.paused ?: false,
                dosesByTime = amounts,
            ) else null
            val validPackaging = requireNotNull(packaging)
            save(Medicine(medicineId, name.trim(), unit.trim(), previous?.stock, limit, plan,
                validPackaging, previous?.sealed ?: SealedStock(), media.items, previous?.archived ?: false),
                opening?.takeUnless { stock.isBlank(validPackaging) })
        }
    }, confirmEnabled = !media.busy, error = error) {
        Field("药名", name, { name = it })
        if (previous == null) Field("单位", unit, { unit = it }, supporting = "例如片、粒、袋或毫升")
        else Body("库存单位 · $unit")
        MediaFields(media)
        Title("药品包装")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected = !bottleMode, onClick = { bottleMode = false }, label = { Text("盒／板装") })
            FilterChip(selected = bottleMode, onClick = { bottleMode = true }, label = { Text("瓶装") })
        }
        if (bottleMode) {
            Field("每瓶有几$unit", unitsPerBottle, { unitsPerBottle = it }, number = true)
        } else {
            FilterChip(selected = trackBlisters, onClick = { trackBlisters = !trackBlisters },
                label = { Text("按板统计") })
            if (trackBlisters) {
                Field("每板有几$unit（选填）", units, { units = it }, number = true)
                Field("每盒有几板（选填）", boards, { boards = it }, number = true,
                    supporting = "填写包装规格后，可按整盒、散出的整板和散装数量盘点")
            } else {
                Field("每盒有几$unit", unitsPerBox, { unitsPerBox = it }, number = true)
            }
        }
        if (previous == null) {
            Title("初始库存（选填）")
            StockFields(packaging, unit, stock, bottleMode, allowEstimate = true) { stock = it }
        }
        Field("低库存阈值（选填）", threshold, { threshold = it }, number = true, supporting = "剩余数量等于或低于阈值时提示")
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text("设置定时服药计划")
            Switch(checked = planned, onCheckedChange = { planned = it })
        }
        if (planned) {
            Title("每个时段的用量")
            schedule.forEachIndexed { index, entry ->
                key(entry.key) {
                    Panel {
                        TimeField("服药时间", entry.time) { value ->
                            schedule = schedule.toMutableList().apply { set(index, entry.copy(time = value)) }
                        }
                        DoseField("本次用量（$unit）", entry.amount) { value ->
                            schedule = schedule.toMutableList().apply { set(index, entry.copy(amount = value)) }
                        }
                        if (schedule.size > 1) TextButton(onClick = {
                            schedule = schedule.filterNot { it.key == entry.key }
                        }) { Text("移除此时段") }
                    }
                }
            }
            OutlinedButton(onClick = { schedule = schedule + ScheduleInput() }) { Text("添加服药时段") }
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
    }
}

@Composable
internal fun InventoryEditor(medicine: Medicine, close: () -> Unit, save: (StockCount) -> Unit) {
    var input by rememberSaveable { mutableStateOf(StockInput.from(medicine)) }
    var error by rememberSaveable { mutableStateOf<String?>(null) }
    CareDialog("盘点 · ${medicine.name}", close, confirm = {
        val count = input.count(medicine.packaging)
        if (count == null) {
            error = when {
                input.looseEstimated && input.loose.isBlank() -> "请填写大致的散装数量。"
                medicine.packaging.isBottle -> "整瓶请填非负整数，散装数量可以填小数。"
                medicine.packaging.unitsPerBox != null -> "整盒请填非负整数，散装数量可以填小数。"
                medicine.packaging.unitsPerBlister != null -> "整盒和整板请填非负整数，散装数量可以填小数。"
                else -> "散装数量请填写非负数。"
            }
        } else save(count)
    }, error = error) {
        if (medicine.packaging.isBottle) Body("已开瓶的药请计入散装数量。")
        else if (medicine.packaging.unitsPerBlister != null) Body("整盒内的药板无需在整板一栏重复计数。")
        StockFields(medicine.packaging, medicine.unit, input, allowEstimate = true) { input = it }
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
    val editing = existing?.status in setOf(DoseStatus.TAKEN, DoseStatus.SKIPPED)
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
    }, error = error) {
        Title(medicine.name)
        if (form.task != null && existing?.manual != true) Body("计划时间 · ${form.task.scheduled.readable()}")
        Body("当前库存 · ${medicine.stockLabel()}")
        DoseField("实际用量（${medicine.unit}）", amount) { amount = it }
        DateField("实际日期", date) { date = it }
        TimeField("实际时间", time) { time = it }
    }
}

@Composable
internal fun VisitEditor(previous: Visit?, event: CareEvent?, close: () -> Unit, save: (Visit) -> Unit) {
    val visitId = rememberSaveable { previous?.id ?: id() }
    val media = rememberMediaDraft(previous?.attachments.orEmpty())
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
                media.items))
        }
    }, confirmEnabled = !media.busy, error = error) {
        DateField("就诊日期", date) { date = it }
        Field("医院或诊所", hospital, { hospital = it })
        Field("科室（选填）", department, { department = it })
        Field("就诊要点（选填）", notes, { notes = it }, multiline = true)
        Field("医嘱（选填）", advice, { advice = it }, multiline = true)
        MediaFields(media, audioAllowed = true)
    }
}

private val pickupAmountsSaver = mapSaver<Map<String, StockInput>>(
    save = { it },
    restore = { values -> values.mapValues { it.value as StockInput } },
)

@Composable
internal fun PickupEditor(medicines: List<Medicine>, form: Sheet.PickupForm, close: () -> Unit, save: (Pickup) -> Unit) {
    val previous = form.item
    val media = rememberMediaDraft(previous?.attachments.orEmpty())
    val available = medicines.filter { !it.archived || previous?.lines?.any { line -> line.medicineId == it.id } == true }
    var date by rememberSaveable { mutableStateOf(previous?.date?.toString() ?: LocalDate.now().toString()) }
    var location by rememberSaveable { mutableStateOf(previous?.location ?: form.event?.title.orEmpty()) }
    var interval by rememberSaveable { mutableStateOf(previous?.intervalDays?.toString().orEmpty()) }
    val initial = remember(previous) {
        previous?.lines?.associate { line ->
            val medicine = medicines.first { it.id == line.medicineId }
            val count = line.packages?.takeIf {
                runCatching { it.total(medicine.packaging).compareTo(line.amount) == 0 }.getOrDefault(false)
            }
            line.medicineId to StockInput(
                boxes = count?.sealed?.boxes?.toString().orEmpty(),
                blisters = count?.sealed?.blisters?.toString().orEmpty(),
                loose = (count?.loose ?: line.amount).doseLabel(),
                bottles = count?.sealed?.bottles?.toString().orEmpty(),
            )
        } ?: form.medicineId?.let { mapOf(it to StockInput()) }.orEmpty()
    }
    var amounts by rememberSaveable(stateSaver = pickupAmountsSaver) { mutableStateOf(initial) }
    val pickupId = rememberSaveable { previous?.id ?: id() }
    var error by rememberSaveable { mutableStateOf<String?>(null) }
    CareDialog(if (previous == null) "登记配药入库" else "更正配药记录", close, confirm = {
        val day = parseDate(date)
        val intervalDays = interval.trim().toIntOrNull()
        val chosen = available.filter { amounts.containsKey(it.id) }
        val entered = chosen.mapNotNull { medicine ->
            val input = amounts[medicine.id] ?: return@mapNotNull null
            val originalLine = previous?.lines?.firstOrNull { it.medicineId == medicine.id }
            if (originalLine != null && input == initial[medicine.id]) return@mapNotNull originalLine
            val count = input.count(medicine.packaging) ?: return@mapNotNull null
            val quantity = count.total(medicine.packaging)
            if (quantity.signum() <= 0) null else PickupLine(medicine.id, quantity, count)
        }
        error = when {
            day == null || day > LocalDate.now() || location.isBlank() -> "请填写配药地点及有效的日期。"
            interval.isNotBlank() && (intervalDays == null || intervalDays <= 0) -> "配药间隔请填写大于零的整数天数，或留空。"
            entered.isEmpty() || entered.size != chosen.size -> "请至少填写一种药品的实际入库数量。"
            else -> null
        }
        if (error == null && day != null) {
            save(Pickup(pickupId, day, location.trim(), entered, media.items,
                previous?.createdAt ?: LocalDateTime.now(), intervalDays = intervalDays))
        }
    }, confirmLabel = if (previous == null) "确认入库" else "保存更正", confirmEnabled = !media.busy, error = error) {
        DateField("实际配药日期", date) { date = it }
        Field("配药地点", location, { location = it })
        Field("配药间隔（天，选填）", interval, { interval = it }, number = true,
            supporting = "从实际配药日期起算，适用于本次登记的药品。")
        if (available.isEmpty()) Body("管理员添加药品后，就可以登记配药。")
        else Body(if (previous == null) "只填写实际拿到的药品数量。" else "修改数量后按差额调整库存，可在药品详情复核包装。")
        available.forEach { medicine ->
            val input = amounts[medicine.id]
            FilterChip(selected = input != null,
                onClick = { amounts = if (input == null) amounts + (medicine.id to StockInput()) else amounts - medicine.id },
                label = { Text(medicine.name) })
            if (input != null) StockFields(medicine.packaging, medicine.unit, input) {
                amounts = amounts + (medicine.id to it)
            }
        }
        MediaFields(media)
    }
}

@Composable
internal fun SymptomEditor(previous: Symptom?, close: () -> Unit, save: (Symptom) -> Unit) {
    val symptomId = rememberSaveable { previous?.id ?: id() }
    val initial = remember { previous?.at ?: LocalDateTime.now() }
    var date by rememberSaveable { mutableStateOf(initial.toLocalDate().toString()) }
    var time by rememberSaveable { mutableStateOf(initial.toLocalTime().format(hourMinute)) }
    var notes by rememberSaveable { mutableStateOf(previous?.notes.orEmpty()) }
    var error by rememberSaveable { mutableStateOf<String?>(null) }
    val media = rememberMediaDraft(previous?.attachments.orEmpty())
    CareDialog(if (previous == null) "记不舒服" else "更正病情记录", close, confirm = {
        val day = parseDate(date)
        val clock = parseTime(time)
        val at = if (day != null && clock != null) day.atTime(clock) else null
        error = when {
            at == null || at > LocalDateTime.now() -> "请选择已经发生的时间。"
            notes.isBlank() && media.items.isEmpty() -> "请写下感受，或添加照片、录音。"
            else -> null
        }
        if (error == null && at != null) save(Symptom(symptomId, at, notes.trim(), media.items))
    }, confirmEnabled = !media.busy, error = error) {
        DateField("开始不舒服的日期", date) { date = it }
        TimeField("开始时间", time) { time = it }
        Field("哪里不舒服（选填）", notes, { notes = it }, multiline = true)
        MediaFields(media, audioAllowed = true)
    }
}

@Composable
internal fun EventEditor(
    kind: EventKind,
    previous: CareEvent?,
    suggestedTitle: String,
    close: () -> Unit,
    show: (Sheet) -> Unit,
    model: CareViewModel,
    save: (CareEvent) -> Unit,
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
            save(CareEvent(eventId, kind, title.trim(), day.atTime(clock), leadDays))
        }
    })
    CareDialog(if (previous == null) "添加${kind.label}计划" else "${kind.label}安排", close, confirm, error = error) {
        if (previous?.finished == true) {
            Title(previous.title)
            Body("${previous.at.readable()} · ${previous.status.label}")
            PermanentChangeButton(model, "删除此安排", "删除就医安排",
                "将永久删除「${previous.title}」的安排。已登记的就诊或配药记录仍可查看。",
                completed = close) { state ->
                require(state.events.any { it.id == previous.id && it.finished }) { "此安排已变动，请重新打开后操作。" }
                state.copy(events = state.events.filterNot { it.id == previous.id })
            }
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
                    }) { Text(if (kind == EventKind.VISIT) "登记就诊" else "登记配药入库") }
                    TextButton(onClick = {
                        save(previous.copy(status = EventStatus.CANCELLED))
                    }) { Text("取消此安排") }
                }
            }
        }
    }
}
