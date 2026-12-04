@file:UseContextualSerialization(BigDecimal::class)

package com.medicinecare.app

import kotlinx.serialization.Serializable
import kotlinx.serialization.UseContextualSerialization
import java.math.BigDecimal
import java.math.RoundingMode

internal const val PACKAGING_CHANGE_REQUIRES_COUNT = "请先盘点，把现有整包装换算到散装数量，再修改包装规格。"

@Serializable
internal data class Packaging(
    val unitsPerBlister: Int? = null,
    val blistersPerBox: Int? = null,
    val unitsPerBottle: Int? = null,
    val unitsPerBox: Int? = null,
) {
    init {
        require(unitsPerBlister == null || unitsPerBlister in 1..10_000)
        require(blistersPerBox == null || (unitsPerBlister != null && blistersPerBox in 1..10_000))
        require(unitsPerBottle == null || (unitsPerBottle in 1..10_000 && unitsPerBlister == null && blistersPerBox == null))
        require(unitsPerBox == null || (unitsPerBox in 1..10_000 && unitsPerBottle == null &&
            unitsPerBlister == null && blistersPerBox == null))
    }

    val isBottle: Boolean get() = unitsPerBottle != null
    val hasBoxes: Boolean get() = blistersPerBox != null || unitsPerBox != null
    val hasPackages: Boolean get() = unitsPerBlister != null || isBottle || hasBoxes

    fun total(sealed: SealedStock): BigDecimal {
        require(hasBoxes || sealed.boxes == 0L)
        require(unitsPerBlister != null || sealed.blisters == 0L)
        require(isBottle || sealed.bottles == 0L)
        if (unitsPerBottle != null) return BigDecimal.valueOf(sealed.bottles) * BigDecimal(unitsPerBottle)
        if (unitsPerBox != null) return BigDecimal.valueOf(sealed.boxes) * BigDecimal(unitsPerBox)
        return BigDecimal.valueOf(sealed.boxes) * BigDecimal(blistersPerBox ?: 0) *
            BigDecimal(unitsPerBlister ?: 0) + BigDecimal.valueOf(sealed.blisters) * BigDecimal(unitsPerBlister ?: 0)
    }

    // Keep unopened packages until loose stock no longer covers the deduction.
    fun keepSealed(previous: SealedStock, remaining: BigDecimal): SealedStock {
        if (remaining >= total(previous)) return previous
        if (unitsPerBottle != null) {
            val bottles = remaining.divideToIntegralValue(BigDecimal(unitsPerBottle)).longValueExact()
            return SealedStock(bottles = bottles)
        }
        if (unitsPerBox != null) {
            val boxes = remaining.divideToIntegralValue(BigDecimal(unitsPerBox)).longValueExact()
            return SealedStock(boxes = boxes)
        }
        val blisterSize = unitsPerBlister ?: return SealedStock()
        val wholeBlisters = remaining.divideToIntegralValue(BigDecimal(blisterSize)).longValueExact()
        val perBox = blistersPerBox ?: 1
        val boxes = minOf(previous.boxes, wholeBlisters / perBox)
        return SealedStock(boxes, wholeBlisters - boxes * perBox)
    }
}

@Serializable
internal data class SealedStock(val boxes: Long = 0, val blisters: Long = 0, val bottles: Long = 0) {
    init { require(boxes >= 0 && blisters >= 0 && bottles >= 0) }

    operator fun plus(other: SealedStock) = SealedStock(
        Math.addExact(boxes, other.boxes), Math.addExact(blisters, other.blisters), Math.addExact(bottles, other.bottles),
    )
}

@Serializable
internal data class StockCount(
    val sealed: SealedStock = SealedStock(),
    val loose: BigDecimal = BigDecimal.ZERO,
    val bottled: Boolean = false,
    val directBox: Boolean = false,
    val looseEstimated: Boolean = false,
) {
    init { require(loose.signum() >= 0) }
    fun total(packaging: Packaging): BigDecimal = packaging.total(sealed) + loose
    fun label(unit: String): String {
        val packages = when {
            bottled || sealed.bottles > 0 -> "${sealed.bottles} 瓶"
            directBox -> "${sealed.boxes} 盒"
            else -> "${sealed.boxes} 盒 · ${sealed.blisters} 板"
        }
        val estimate = if (looseEstimated) "约" else ""
        return "$packages · 散装$estimate ${loose.doseLabel()} $unit"
    }
}

internal fun parseQuantity(text: String): BigDecimal? {
    val input = text.trim().replace('／', '/').replace('，', '.').replace(',', '.')
    if (input.length > 20) return null
    if ('/' !in input) return input.toBigDecimalOrNull()?.takeIf { it.scale() in -8..8 && it.abs() <= BigDecimal("100000000") }
    val parts = input.split('/')
    if (parts.size != 2) return null
    val numerator = parts[0].trim().toLongOrNull() ?: return null
    val denominator = parts[1].trim().toLongOrNull() ?: return null
    if (denominator <= 0 || numerator !in -100_000_000L..100_000_000L) return null
    return runCatching {
        BigDecimal.valueOf(numerator).divide(BigDecimal.valueOf(denominator), 8, RoundingMode.UNNECESSARY).stripTrailingZeros()
    }.getOrNull()
}

internal fun BigDecimal.doseLabel(): String = when (label()) {
    "0.25" -> "1/4"
    "0.5" -> "1/2"
    "0.75" -> "3/4"
    else -> label()
}
