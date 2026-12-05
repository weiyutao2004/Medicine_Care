@file:UseContextualSerialization(BigDecimal::class, LocalDate::class, LocalDateTime::class, LocalTime::class, DayOfWeek::class)

package com.medicinecare.app

import kotlinx.serialization.Serializable
import kotlinx.serialization.UseContextualSerialization
import java.math.BigDecimal
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.UUID

internal val hourMinute: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")
internal val dateLabel: DateTimeFormatter = DateTimeFormatter.ofPattern("M月d日")
internal fun LocalDateTime.readable(): String =
    "${toLocalDate().format(dateLabel)} ${toLocalTime().format(hourMinute)}"

internal fun id(): String = UUID.randomUUID().toString()
internal fun BigDecimal.label(): String = stripTrailingZeros().toPlainString()

@Serializable
internal data class Plan(
    val version: String = id(),
    val dose: BigDecimal,
    val times: List<LocalTime>,
    val days: Set<DayOfWeek> = DayOfWeek.entries.toSet(),
    val start: LocalDate,
    val end: LocalDate? = null,
    val paused: Boolean = false,
    val dosesByTime: Map<LocalTime, BigDecimal> = emptyMap(),
) {
    fun amountAt(time: LocalTime): BigDecimal = dosesByTime[time] ?: dose

    fun occursOn(date: LocalDate): Boolean =
        !paused && date >= start && (end == null || date <= end) && date.dayOfWeek in days
}

@Serializable
internal data class Medicine(
    val id: String = id(),
    val name: String,
    val unit: String,
    val stock: BigDecimal? = null,
    val threshold: BigDecimal? = null,
    val plan: Plan? = null,
    val packaging: Packaging = Packaging(),
    val sealed: SealedStock = SealedStock(),
    val attachments: List<Attachment> = emptyList(),
    val archived: Boolean = false,
    val deleted: Boolean = false,
    val looseEstimated: Boolean = false,
) {
    init { require(!deleted || archived) }

    val loose: BigDecimal? get() = stock?.minus(packaging.total(sealed))
    fun stockLabel(): String = stock?.let {
        val estimate = if (looseEstimated) "约 " else ""
        if (!packaging.hasPackages) "$estimate${it.label()} $unit"
        else "${countedStock().label(unit)}（合计 $estimate${it.label()} $unit）"
    } ?: "库存待登记"

    fun countedStock() = StockCount(sealed, loose ?: BigDecimal.ZERO, bottled = packaging.isBottle,
        directBox = packaging.unitsPerBox != null, looseEstimated = looseEstimated)

    fun canUsePackaging(replacement: Packaging): Boolean = replacement == packaging || sealed == SealedStock()
}

@Serializable
internal data class DoseTask(
    val id: String,
    val medicineId: String,
    val scheduled: LocalDateTime,
    val amount: BigDecimal,
)

@Serializable
internal enum class DoseStatus(val label: String) {
    TAKEN("已服用"), SKIPPED("已跳过"), SNOOZED("已延后")
}

@Serializable
internal data class DoseRecord(
    val task: DoseTask,
    val status: DoseStatus,
    val amount: BigDecimal? = null,
    val actual: LocalDateTime? = null,
    val snoozedUntil: LocalDateTime? = null,
    val stockApplied: BigDecimal = BigDecimal.ZERO,
    val manual: Boolean = false,
    val autoSnoozes: Int = 0,
)

@Serializable
internal data class StockChange(
    val medicineId: String,
    val delta: BigDecimal,
    val reason: String,
    val time: LocalDateTime,
    val balance: BigDecimal,
    val packages: StockCount? = null,
    val id: String = id(),
)

@Serializable
internal enum class AttachmentKind(val label: String) { PHOTO("图片"), AUDIO("录音") }

@Serializable
internal data class Attachment(
    val id: String = id(),
    val name: String,
    val kind: AttachmentKind,
    val path: String? = null,
)

@Serializable
internal data class Visit(
    val id: String = id(),
    val date: LocalDate,
    val hospital: String,
    val department: String,
    val notes: String,
    val advice: String,
    val attachments: List<Attachment> = emptyList(),
)

@Serializable
internal data class PickupLine(val medicineId: String, val amount: BigDecimal, val packages: StockCount? = null)

@Serializable
internal data class Pickup(
    val id: String = id(),
    val date: LocalDate,
    val location: String,
    val lines: List<PickupLine>,
    val attachments: List<Attachment> = emptyList(),
    val createdAt: LocalDateTime? = null,
    val intervalDays: Int? = null,
) {
    init { require(intervalDays == null || intervalDays > 0) }

    val nextEligibleDate: LocalDate? get() = intervalDays?.let { date.plusDays(it.toLong()) }
}

internal fun List<Pickup>.latestByMedicine(): Map<String, Pickup> = buildMap {
    val order = compareBy<Pickup> { it.date }.thenBy { it.createdAt }
    for (pickup in this@latestByMedicine) {
        for (line in pickup.lines) {
            val previous = get(line.medicineId)
            if (previous == null || order.compare(pickup, previous) >= 0) put(line.medicineId, pickup)
        }
    }
}

@Serializable
internal data class Symptom(
    val id: String = id(),
    val at: LocalDateTime,
    val notes: String,
    val attachments: List<Attachment> = emptyList(),
)

@Serializable
internal data class ManagementChange(
    val id: String = id(),
    val at: LocalDateTime,
    val action: String,
    val detail: String,
)

@Serializable
internal enum class TextSize(val title: String, val scale: Float) {
    STANDARD("标准", 1f), LARGE("大号", 1.18f), EXTRA_LARGE("特大号", 1.42f)
}

@Serializable
internal enum class EventKind(val label: String) { VISIT("复诊"), PICKUP("配药") }
@Serializable
internal enum class EventStatus(val label: String) { PLANNED("待办理"), COMPLETED("已登记"), CANCELLED("已取消") }

@Serializable
internal data class CareEvent(
    val id: String = id(),
    val kind: EventKind,
    val title: String,
    val at: LocalDateTime,
    val leadDays: Int = 0,
    val status: EventStatus = EventStatus.PLANNED,
    val resultId: String? = null,
) {
    val reminderAt: LocalDateTime get() = at.minusDays(leadDays.toLong())
    val finished: Boolean get() = status != EventStatus.PLANNED
}

@Serializable
internal data class CareState(
    val medicines: List<Medicine> = emptyList(),
    val doses: Map<String, DoseRecord> = emptyMap(),
    val stockChanges: List<StockChange> = emptyList(),
    val visits: List<Visit> = emptyList(),
    val pickups: List<Pickup> = emptyList(),
    val events: List<CareEvent> = emptyList(),
    val snoozeMinutes: Int = 10,
    val remindersEnabled: Boolean = true,
    val deviceLockEnabled: Boolean = false,
    val symptoms: List<Symptom> = emptyList(),
    val managementChanges: List<ManagementChange> = emptyList(),
    val textSize: TextSize = TextSize.LARGE,
    val homePhotoTouchLocked: Boolean = false,
    val pillBoxes: List<PillBox> = emptyList(),
    val preparationPhotos: List<PreparationPhoto> = emptyList(),
    val preparations: List<PreparationRecord> = emptyList(),
) {
    val lowStock: List<Medicine> get() = medicines.filter {
        !it.archived && it.stock != null && it.threshold != null && it.stock <= it.threshold
    }

    fun medicine(medicineId: String): Medicine = medicines.first { it.id == medicineId }

    fun doseTask(taskId: String): DoseTask? {
        doses[taskId]?.let { return it.task }
        val date = taskId.split('/').getOrNull(2)?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
        return date?.let { tasksOn(it).firstOrNull { task -> task.id == taskId } }
    }

    fun tasksOn(date: LocalDate): List<DoseTask> {
        val scheduled = medicines.flatMap { medicine ->
            val plan = medicine.plan
            if (medicine.archived || plan == null || !plan.occursOn(date)) return@flatMap emptyList()
            plan.times.map { time -> scheduledTask(medicine, plan, date, time) }
        }
        val records = doses.values.filter { it.task.scheduled.toLocalDate() == date }
        val recordedSlots = records.filterNot { it.manual }.map { it.task.slot }.toSet()
        return (records.map { it.task } + scheduled.filterNot { it.slot in recordedSlots }).sortedBy { it.scheduled }
    }

    fun nextTask(now: LocalDateTime): Pair<DoseTask, LocalDateTime>? {
        val recordedSlots = doses.values.filterNot { it.manual }.map { it.task.slot }.toSet()
        val active = medicines.filter { !it.archived && it.plan?.paused == false }
        val activeIds = active.map { it.id }.toSet()
        val snoozed = doses.values.mapNotNull { record ->
            record.snoozedUntil
                ?.takeIf { it >= now && record.task.medicineId in activeIds }
                ?.let { record.task to it }
        }
        val upcoming = active.mapNotNull { medicine ->
            val plan = requireNotNull(medicine.plan)
            if (plan.days.isEmpty() || plan.times.isEmpty()) return@mapNotNull null
            val start = maxOf(now.toLocalDate(), plan.start)
            generateSequence(start) { it.plusDays(1) }
                .takeWhile { plan.end == null || it <= plan.end }
                .filter { plan.occursOn(it) }
                .flatMap { date -> plan.times.asSequence().sorted().map { scheduledTask(medicine, plan, date, it) } }
                .firstOrNull { it.scheduled >= now && it.slot !in recordedSlots }
                ?.let { it to it.scheduled }
        }
        return (snoozed + upcoming).minByOrNull { it.second }
    }

    private fun scheduledTask(medicine: Medicine, plan: Plan, date: LocalDate, time: LocalTime): DoseTask =
        DoseTask("${medicine.id}/${plan.version}/$date/$time", medicine.id, date.atTime(time), plan.amountAt(time))

    private val DoseTask.slot: Pair<String, LocalDateTime> get() = medicineId to scheduled

    fun saveMedicine(medicine: Medicine): CareState {
        require(medicines.none { it.id == medicine.id && it.deleted }) { "此药品已删除。" }
        return copy(medicines = medicines.replaceOrAppend(medicine) { it.id })
    }

    fun reorderMedicines(order: List<String>): CareState {
        val byId = medicines.filterNot(Medicine::deleted).associateBy(Medicine::id)
        val sorted = (order + byId.keys).distinct().mapNotNull(byId::get).iterator()
        return copy(medicines = medicines.map { if (it.deleted) it else sorted.next() })
    }

    fun deleteMedicine(medicineId: String): CareState {
        val medicine = medicines.firstOrNull { it.id == medicineId && !it.deleted } ?: return this
        return if (hasMedicineHistory(medicineId)) saveMedicine(medicine.copy(archived = true, deleted = true))
        else copy(medicines = medicines.filterNot { it.id == medicineId })
    }

    fun hasMedicineHistory(medicineId: String): Boolean =
        doses.values.any { it.task.medicineId == medicineId } ||
            stockChanges.any { it.medicineId == medicineId } ||
            pickups.any { pickup -> pickup.lines.any { it.medicineId == medicineId } }

    fun purgeDeletedMedicine(medicineId: String): CareState {
        require(medicines.any { it.id == medicineId && it.deleted } && !hasMedicineHistory(medicineId)) {
            "仍有记录关联这项药品资料，请先清理相关记录。"
        }
        return copy(medicines = medicines.filterNot { it.id == medicineId })
    }

    fun take(
        task: DoseTask,
        amount: BigDecimal,
        actual: LocalDateTime,
        now: LocalDateTime,
        edit: Boolean = false,
        manual: Boolean = false,
    ): CareState {
        require(amount > BigDecimal.ZERO && actual <= now)
        val previous = doses[task.id]
        if (previous?.status == DoseStatus.TAKEN && !edit) return this
        val stock = medicine(task.medicineId).stock
        val previouslyDeducted = previous?.stockApplied ?: BigDecimal.ZERO
        val tracked = stock != null && (previous?.status != DoseStatus.TAKEN || previouslyDeducted.signum() > 0)
        val applied = if (tracked) amount else BigDecimal.ZERO
        val delta = previouslyDeducted - applied
        val state = if (delta.signum() == 0) this else
            changeStock(task.medicineId, delta, if (previouslyDeducted.signum() == 0) "服药扣减" else "修改服药用量", now)

        return state.copy(doses = state.doses + (task.id to DoseRecord(
            task = if (previous?.manual == true || manual) task.copy(scheduled = actual) else task,
            status = DoseStatus.TAKEN,
            amount = amount,
            actual = actual,
            stockApplied = applied,
            manual = previous?.manual ?: manual,
            autoSnoozes = previous?.autoSnoozes ?: 0,
        )))
    }

    fun snooze(
        task: DoseTask,
        now: LocalDateTime,
        until: LocalDateTime = now.plusMinutes(snoozeMinutes.toLong()),
        automatic: Boolean = false,
    ): CareState {
        val previous = doses[task.id]
        if (previous?.status in setOf(DoseStatus.TAKEN, DoseStatus.SKIPPED) ||
            now < (previous?.snoozedUntil ?: task.scheduled)) return this
        val record = DoseRecord(task, DoseStatus.SNOOZED, snoozedUntil = until,
            autoSnoozes = (previous?.autoSnoozes ?: 0) + if (automatic) 1 else 0)
        return copy(doses = doses + (task.id to record))
    }

    fun discardEarlySnoozes(): CareState {
        val valid = doses.filterValues {
            it.status != DoseStatus.SNOOZED || it.snoozedUntil?.let { due -> due > it.task.scheduled } != false
        }
        return if (valid.size == doses.size) this else copy(doses = valid)
    }

    fun skip(task: DoseTask): CareState {
        if (doses[task.id]?.status == DoseStatus.TAKEN) return this
        return copy(doses = doses + (task.id to DoseRecord(task, DoseStatus.SKIPPED,
            autoSnoozes = doses[task.id]?.autoSnoozes ?: 0)))
    }

    fun undo(taskId: String, now: LocalDateTime): CareState {
        val record = doses[taskId] ?: return this
        val state = if (record.stockApplied.signum() == 0) this else
            changeStock(record.task.medicineId, record.stockApplied, "撤销服药", now)
        return state.copy(doses = state.doses - taskId)
    }

    fun countStock(medicineId: String, amount: BigDecimal, now: LocalDateTime): CareState =
        countStock(medicineId, StockCount(loose = amount), now)

    fun countStock(medicineId: String, count: StockCount, now: LocalDateTime): CareState {
        val medicine = medicine(medicineId)
        val balance = count.total(medicine.packaging)
        return changeStock(medicineId, balance - (medicine.stock ?: BigDecimal.ZERO), "盘点", now,
            count.sealed, count.looseEstimated)
    }

    fun receive(pickup: Pickup, now: LocalDateTime): CareState {
        if (pickups.any { it.id == pickup.id }) return this
        require(pickup.lines.isNotEmpty() && pickup.lines.all { it.amount > BigDecimal.ZERO })
        val state = pickup.lines.fold(this) { state, line ->
            val medicine = state.medicine(line.medicineId)
            val received = line.packages ?: StockCount(loose = line.amount)
            require(received.total(medicine.packaging).compareTo(line.amount) == 0)
            state.changeStock(line.medicineId, line.amount, "配药入库", now, medicine.sealed + received.sealed)
        }
        return state.copy(pickups = state.pickups + pickup)
    }

    fun correctPickup(pickup: Pickup, now: LocalDateTime): CareState =
        adjustPickup(pickup.id, pickup, now)

    fun deletePickup(pickupId: String, now: LocalDateTime): CareState =
        adjustPickup(pickupId, null, now)

    private fun adjustPickup(pickupId: String, replacement: Pickup?, now: LocalDateTime): CareState {
        val previous = pickups.firstOrNull { it.id == pickupId } ?: return this
        fun totals(lines: List<PickupLine>) = lines.groupBy { it.medicineId }.mapValues { (_, entries) ->
            entries.fold(BigDecimal.ZERO) { total, line -> total + line.amount }
        }
        val before = totals(previous.lines)
        val after = totals(replacement?.lines.orEmpty())
        val reason = if (replacement == null) "撤销配药入库" else "更正配药数量"
        val updated = (before.keys + after.keys).fold(this) { state, medicineId ->
            val delta = after.getOrDefault(medicineId, BigDecimal.ZERO) - before.getOrDefault(medicineId, BigDecimal.ZERO)
            if (delta.signum() == 0) state else state.changeStock(medicineId, delta, reason, now)
        }
        return updated.copy(pickups = if (replacement == null) pickups.filterNot { it.id == pickupId }
            else pickups.replaceOrAppend(replacement) { it.id })
    }

    fun saveSymptom(symptom: Symptom): CareState = copy(symptoms = symptoms.replaceOrAppend(symptom) { it.id })

    fun savePreparation(record: PreparationRecord): CareState =
        copy(preparations = preparations.replaceOrAppend(record) { it.id })

    fun savePillBox(box: PillBox): CareState = copy(pillBoxes = pillBoxes.replaceOrAppend(box) { it.id })

    fun removePillBox(boxId: String): CareState = copy(
        pillBoxes = pillBoxes.filterNot { it.id == boxId },
        preparationPhotos = preparationPhotos.map { if (it.boxId == boxId) it.copy(boxId = null) else it },
    )

    fun audited(action: String, detail: String = "", now: LocalDateTime = LocalDateTime.now()): CareState =
        copy(managementChanges = managementChanges + ManagementChange(at = now, action = action, detail = detail))

    fun attachments(): List<Attachment> = medicines.flatMap { it.attachments } + visits.flatMap { it.attachments } +
        pickups.flatMap { it.attachments } + symptoms.flatMap { it.attachments } +
        preparations.flatMap { it.attachments } + preparationPhotos.map { it.attachment }

    fun mapAttachments(transform: (Attachment) -> Attachment): CareState = copy(
        medicines = medicines.map { it.copy(attachments = it.attachments.map(transform)) },
        visits = visits.map { it.copy(attachments = it.attachments.map(transform)) },
        pickups = pickups.map { it.copy(attachments = it.attachments.map(transform)) },
        symptoms = symptoms.map { it.copy(attachments = it.attachments.map(transform)) },
        preparations = preparations.map { it.copy(attachments = it.attachments.map(transform)) },
        preparationPhotos = preparationPhotos.map { it.copy(attachment = transform(it.attachment)) },
    )

    fun saveEvent(event: CareEvent): CareState = copy(events = events.replaceOrAppend(event) { it.id })
    fun saveVisit(visit: Visit): CareState = copy(visits = visits.replaceOrAppend(visit) { it.id })

    private fun changeStock(
        medicineId: String,
        delta: BigDecimal,
        reason: String,
        time: LocalDateTime,
        sealedStock: SealedStock? = null,
        looseEstimated: Boolean? = null,
    ): CareState {
        val medicine = medicine(medicineId)
        val balance = (medicine.stock ?: BigDecimal.ZERO) + delta
        require(balance.signum() >= 0) { "库存不足，请先盘点或登记入库。" }
        val sealed = sealedStock ?: medicine.packaging.keepSealed(medicine.sealed, balance)
        val updated = medicine.copy(stock = balance, sealed = sealed, looseEstimated = looseEstimated ?: medicine.looseEstimated)
        return copy(
            medicines = medicines.replaceOrAppend(updated) { it.id },
            stockChanges = stockChanges + StockChange(medicineId, delta, reason, time, balance,
                updated.countedStock().takeIf { medicine.packaging.hasPackages }),
        )
    }
}

private fun <T> List<T>.replaceOrAppend(item: T, key: (T) -> String): List<T> =
    if (none { key(it) == key(item) }) this + item else map { if (key(it) == key(item)) item else it }

internal fun exampleState(now: LocalDateTime): CareState {
    val day = now.toLocalDate()
    val daily = Medicine(
        name = "演示药品 A",
        unit = "片",
        threshold = BigDecimal("5"),
        packaging = Packaging(unitsPerBlister = 6, blistersPerBox = 2),
        plan = Plan(dose = BigDecimal.ONE, times = listOf(LocalTime.of(8, 0), LocalTime.of(20, 0)), start = day),
    )
    val occasional = Medicine(name = "演示药品 B", unit = "粒", threshold = BigDecimal("5"))
    val purpose = Visit(
        date = day.minusDays(5),
        hospital = "示例社区医院",
        department = "全科门诊",
        notes = "复查并更新下次就诊安排。",
        advice = "此处可保存医生给出的医嘱。",
        attachments = listOf(
            Attachment(name = "就诊示例图片", kind = AttachmentKind.PHOTO),
            Attachment(name = "示例录音", kind = AttachmentKind.AUDIO),
        ),
    )
    return CareState(
        medicines = listOf(daily, occasional),
        visits = listOf(purpose),
        events = listOf(
            CareEvent(kind = EventKind.PICKUP, title = "社区医院取药", at = day.plusDays(2).atTime(10, 0)),
            CareEvent(kind = EventKind.VISIT, title = "全科门诊复诊", at = day.plusDays(8).atTime(9, 0), leadDays = 1),
        ),
    ).countStock(daily.id, StockCount(SealedStock(1, 1), BigDecimal.ZERO), now)
        .countStock(occasional.id, BigDecimal("4"), now)
}
