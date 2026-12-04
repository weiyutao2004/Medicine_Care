package com.medicinecare.app

import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import kotlin.math.abs

@Composable
internal fun MedicineOrderDialog(
    medicines: List<Medicine>,
    close: () -> Unit,
    save: (List<String>) -> Unit,
) {
    var order by rememberSaveable { mutableStateOf(ArrayList(medicines.map { it.id })) }
    val byId = medicines.associateBy { it.id }
    val rowBounds = remember { mutableStateMapOf<String, Rect>() }
    var dropTarget by remember { mutableStateOf<String?>(null) }

    fun move(from: Int, to: Int) {
        if (from in order.indices && to in order.indices && from != to) {
            order = ArrayList(order).apply { add(to, removeAt(from)) }
        }
    }

    CareDialog("药品排序", close, confirm = { save(order) }, confirmLabel = "保存排序") {
        Body("长按药名旁的图标拖动，也可以点上移或下移。")
        order.forEachIndexed { index, id ->
            val medicine = byId[id] ?: return@forEachIndexed
            key(id) {
                Panel(
                    Modifier.testTag("sort-medicine-$id").onGloballyPositioned { rowBounds[id] = it.boundsInWindow() },
                    color = if (dropTarget == id) MaterialTheme.colorScheme.primaryContainer else Color.White,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            Icons.Default.Menu, contentDescription = "拖动${medicine.name}",
                            modifier = Modifier.size(48.dp).pointerInput(id) {
                                var dragY = 0f
                                detectDragGesturesAfterLongPress(
                                    onDragStart = {
                                        dragY = rowBounds[id]?.center?.y ?: 0f
                                        dropTarget = id
                                    },
                                    onDragEnd = {
                                        dropTarget?.let { move(order.indexOf(id), order.indexOf(it)) }
                                        dropTarget = null
                                    },
                                    onDragCancel = { dropTarget = null },
                                    onDrag = { change, delta ->
                                        change.consume()
                                        dragY += delta.y
                                        dropTarget = order.asSequence().mapNotNull { candidate ->
                                            val bounds = rowBounds[candidate]?.takeUnless { it.isEmpty }
                                            bounds?.let { candidate to abs(dragY - it.center.y) }
                                        }.minByOrNull { it.second }?.first
                                    },
                                )
                            }.padding(10.dp),
                        )
                        Column(Modifier.weight(1f)) {
                            Title(medicine.name)
                            if (medicine.archived) Body("已归档")
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        TextButton(onClick = { move(index, index - 1) }, enabled = index > 0) { Text("上移") }
                        TextButton(onClick = { move(index, index + 1) }, enabled = index < order.lastIndex) { Text("下移") }
                    }
                }
            }
        }
    }
}
