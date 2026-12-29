package com.sonneto.naitoolandroid

import java.text.NumberFormat
import java.util.Locale

fun Number?.pretty() = this?.let { NumberFormat.getIntegerInstance(Locale.US).format(it) } ?: "—"

data class Protection(val enabled: Boolean = false, val dimensions: Boolean = true,
                      val steps: Boolean = true, val references: Boolean = true, val paidUpscale: Boolean = true,
                      val vibe: Boolean = true) {
    fun constrain(previous: Options, next: Options): Options {
        if (!enabled) return next
        val o = if (steps && next.steps > 28) next.copy(steps = 28) else next
        if (!dimensions || o.width.toLong() * o.height <= 1_048_576) return o
        fun paired(pixel: Int) = (1_048_576 / pixel / 64 * 64).coerceIn(64, 2048)
        return when {
            o.height == previous.height -> o.copy(height = paired(o.width))
            o.width == previous.width -> o.copy(width = paired(o.height))
            else -> {
                val w = snap(kotlin.math.sqrt(1_048_576.0 * o.width / o.height).toInt())
                o.copy(width = w, height = paired(w))
            }
        }
    }

    fun check(o: Options) {
        if (!enabled) return
        require(!dimensions || o.width * o.height <= 1048576) { "额度保护已开启，请将总像素降至 1,048,576 以内" }
        require(!steps || o.steps <= 28) { "额度保护已开启，请将步数降至 28 以内" }
        require(!references || o.activeRefs.isEmpty()) { "额度保护已开启，请停用付费参考图" }
    }
}

enum class Routing(val title: String) {
    SMART("优先低消耗"), ROTATE("轮询"), MOST("剩余额度最多"), LEAST("剩余额度最少"), RANDOM("随机")
}

internal fun selectAccount(accounts: List<Balance?>, mode: Routing, after: Int, v5: Boolean,
                           advance: Boolean = false, cost: (Balance) -> Int): Int? {
    val eligible = accounts.indices.map { (it + after + 1) % accounts.size }.filter { i ->
        val b = accounts[i] ?: return@filter false
        (!v5 || !b.overdrawn && b.percent != 0) && (b.points == null || cost(b) == 0 || b.points >= cost(b))
    }
    val free = eligible.filter { cost(accounts[it]!!) == 0 }
    val candidates = free.ifEmpty { eligible }
    if (candidates.isEmpty()) return null
    if (!v5 && free.isNotEmpty()) return candidates.first()
    fun amount(i: Int): Long? = accounts[i]!!.let { if (cost(it) > 0) it.points else it.percent?.toLong() }
    return when (mode) {
        Routing.SMART -> candidates.minWithOrNull(compareBy<Int> { cost(accounts[it]!!) }.thenByDescending(::amount))
        Routing.ROTATE -> candidates.first()
        Routing.RANDOM -> if (advance) candidates.random() else candidates.first()
        Routing.MOST -> candidates.maxByOrNull { amount(it) ?: Long.MIN_VALUE }
        Routing.LEAST -> candidates.minByOrNull { amount(it) ?: Long.MAX_VALUE }
    }
}

class Quota(val accounts: List<Balance?>, val options: Options, mode: Routing = Routing.SMART, after: Int = -1,
            advance: Boolean = false, strength: Double = 1.0, extra: Int = 0) {
    private val known = accounts.filterNotNull()
    val knownCount = known.size
    val points = known.mapNotNull { it.points }.takeIf { it.isNotEmpty() }?.sum()
    val percent = known.mapNotNull { it.percent }.takeIf { it.isNotEmpty() }?.sum()
    val v5Pictures = percent?.let { 1730L * it / 100 }
    val selected = selectAccount(accounts, mode, after, options.v5, advance) { it.cost(options, strength, extra) }
    val cost = selected?.let { accounts[it]!!.cost(options, strength, extra) }
        ?: if (known.isEmpty()) null else options.baseCostAt(strength) + options.activeRefs.size * 5 + extra
    val anlasPictures = when (cost) {
        0 -> "∞"
        null -> "—"
        else -> points?.div(cost)?.coerceAtLeast(0).pretty()
    }
}
