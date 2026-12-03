@file:UseContextualSerialization(BigDecimal::class)

package com.medicinecare.app

import kotlinx.serialization.Serializable
import kotlinx.serialization.UseContextualSerialization
import java.math.BigDecimal
import java.math.RoundingMode

@Serializable
internal data class Packaging(val unitsPerBlister: Int? = null, val blistersPerBox: Int? = null) {
    init {
        require(unitsPerBlister == null || unitsPerBlister in 1..10_000)
        require(blistersPerBox == null || (unitsPerBlister != null && blistersPerBox in 1..10_000))
    }

    fun total(sealed: SealedStock): BigDecimal {
        require(blistersPerBox != null || sealed.boxes == 0L)
        require(unitsPerBlister != null || sealed.blisters == 0L)
        return BigDecimal.valueOf(sealed.boxes) * BigDecimal(blistersPerBox ?: 0) *
            BigDecimal(unitsPerBlister ?: 0) + BigDecimal.valueOf(sealed.blisters) * BigDecimal(unitsPerBlister ?: 0)
    }

    // Use loose stock first, then open blisters and finally boxes as needed.
    fun keepSealed(previous: SealedStock, remaining: BigDecimal): SealedStock {
        val blisterSize = unitsPerBlister ?: return SealedStock()
        if (remaining >= total(previous)) return previous
        val wholeBlisters = remaining.divideToIntegralValue(BigDecimal(blisterSize)).longValueExact()
        val perBox = blistersPerBox ?: 1
        val boxes = minOf(previous.boxes, wholeBlisters / perBox)
        return SealedStock(boxes, wholeBlisters - boxes * perBox)
    }
}

@Serializable
internal data class SealedStock(val boxes: Long = 0, val blisters: Long = 0) {
    init { require(boxes >= 0 && blisters >= 0) }

    operator fun plus(other: SealedStock) =
        SealedStock(Math.addExact(boxes, other.boxes), Math.addExact(blisters, other.blisters))
}

@Serializable
internal data class StockCount(
    val sealed: SealedStock = SealedStock(),
    val loose: BigDecimal = BigDecimal.ZERO,
) {
    init { require(loose.signum() >= 0) }
    fun total(packaging: Packaging): BigDecimal = packaging.total(sealed) + loose
    fun label(unit: String): String =
        "${sealed.boxes} 盒 · ${sealed.blisters} 板 · 散装 ${loose.doseLabel()} $unit"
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
