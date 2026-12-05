package com.medicinecare.app

import java.time.LocalDateTime

internal data class LogTarget(val kind: LogKind, val id: String)

internal fun CareState.removeLogRecords(targets: Set<LogTarget>, at: LocalDateTime): CareState {
    require(targets.isNotEmpty())
    val known = logItems().mapNotNullTo(hashSetOf(), LogItem::target)
    require(known.containsAll(targets)) { "有记录已变动，请刷新列表后重新选择。" }
    val selected = targets.groupBy({ it.kind }, { it.id }).mapValues { (_, ids) -> ids.toSet() }
    val doseIds = selected[LogKind.DOSES].orEmpty()
    val pickupIds = selected[LogKind.PICKUPS].orEmpty()
    val visitIds = selected[LogKind.VISITS].orEmpty()
    val stockIds = selected[LogKind.STOCK].orEmpty()
    val symptomIds = selected[LogKind.SYMPTOMS].orEmpty()
    val adminIds = selected[LogKind.ADMIN].orEmpty()

    // Reversals build a candidate state. Any failure leaves the stored state untouched.
    val withoutDoses = doseIds.fold(this) { state, id -> state.undo(id, at) }
    val withoutPickups = pickupIds.fold(withoutDoses) { state, id -> state.deletePickup(id, at) }
    return withoutPickups.copy(
        visits = withoutPickups.visits.filterNot { it.id in visitIds },
        symptoms = withoutPickups.symptoms.filterNot { it.id in symptomIds },
        preparations = withoutPickups.preparations.filterNot { it.id in selected[LogKind.PREPARATION].orEmpty() },
        stockChanges = withoutPickups.stockChanges.filterNot { it.id in stockIds },
        managementChanges = withoutPickups.managementChanges.filterNot { it.id in adminIds },
        events = withoutPickups.events.map { event ->
            val deleted = if (event.kind == EventKind.VISIT) visitIds else pickupIds
            if (event.status == EventStatus.COMPLETED && event.resultId in deleted) {
                event.copy(status = EventStatus.PLANNED, resultId = null)
            } else event
        },
    )
}

internal fun logRemovalSummary(targets: Set<LogTarget>): String = buildList {
    val byKind = targets.groupingBy(LogTarget::kind).eachCount()
    val counts = LogKind.entries.mapNotNull { kind -> byKind[kind]?.let { "${kind.title} $it 条" } }
    add("将删除 ${targets.size} 条记录（${counts.joinToString("、")}）。")
    if (LogKind.DOSES in byKind) add("撤销服药会回补相应药量，关联的服药时段可重新登记。")
    if (LogKind.PICKUPS in byKind) add("撤销配药会扣回入库量。库存不足时整批保留。")
    if (LogKind.VISITS in byKind || LogKind.PICKUPS in byKind) add("与被删记录关联的已登记安排会恢复为待办理。")
    if (LogKind.STOCK in byKind) add("清理库存流水只删除历史明细，现有库存以服药和配药撤销后的结余为准。")
}.joinToString("\n")
