package com.lunaplayer.app.data

/** Deliberately limited to the Latin A–Z rail. Other writing systems retain their metadata
 * unchanged and share *, while digits and punctuation share #. No locale-dependent expansion
 * (for example ß → SS) silently changes which category a title belongs to. */
internal fun alphabetBucket(value: String): Char {
    val trimmed = value.trimStart()
    if (trimmed.isEmpty()) return '*'
    val first = trimmed.codePointAt(0)
    if (first in 'A'.code..'Z'.code) return first.toChar()
    if (first in 'a'.code..'z'.code) return (first - 32).toChar()
    if (Character.isDigit(first) || Character.getType(first) in punctuationTypes) return '#'
    return '*'
}

private val punctuationTypes = setOf(
    Character.CONNECTOR_PUNCTUATION.toInt(), Character.DASH_PUNCTUATION.toInt(),
    Character.START_PUNCTUATION.toInt(), Character.END_PUNCTUATION.toInt(),
    Character.INITIAL_QUOTE_PUNCTUATION.toInt(), Character.FINAL_QUOTE_PUNCTUATION.toInt(),
    Character.OTHER_PUNCTUATION.toInt(),
)

/** Alphabetical views use the same bucket order as their rail. Punctuation that sorts after Z
 * by Unicode code point still belongs with numbers in #, and all other scripts stay in *. */
internal val alphabeticTextComparator: Comparator<String> = Comparator { left, right ->
    fun rank(value: String): Int = when (val bucket = alphabetBucket(value)) {
        '#' -> 0
        '*' -> 27
        else -> bucket - 'A' + 1
    }
    val category = rank(left).compareTo(rank(right))
    if (category != 0) category else String.CASE_INSENSITIVE_ORDER.compare(left, right)
}

/** Compact immutable navigation index. Build on a worker, then every drag-frame lookup is O(1).
 * First occurrences preserve the actual sort and never rearrange an album or playback queue. */
class AlphabetIndex private constructor(
    private val buckets: ByteArray,
    private val firstPositions: IntArray,
    val descending: Boolean,
) {
    val symbols: List<Char> = if (descending) SYMBOLS.reversed() else SYMBOLS
    val itemCount: Int get() = buckets.size

    fun labelAt(item: Int): String = if (buckets.isEmpty()) "" else
        SYMBOLS[buckets[item.coerceIn(0, buckets.lastIndex)].toInt()].toString()

    fun target(symbol: Char): Int? = SYMBOLS.indexOf(symbol).takeIf { it >= 0 }
        ?.let { firstPositions[it].takeIf { position -> position >= 0 } }

    /** Missing letters resolve to the nearest populated letter without inventing an item. */
    fun nearestSymbol(fraction: Float): Char? {
        if (buckets.isEmpty()) return null
        val slot = (fraction.coerceIn(0f, 1f) * symbols.size).toInt().coerceAtMost(symbols.lastIndex)
        for (distance in symbols.indices) {
            val after = slot + distance
            if (after < symbols.size && target(symbols[after]) != null) return symbols[after]
            val before = slot - distance
            if (before >= 0 && target(symbols[before]) != null) return symbols[before]
        }
        return null
    }

    companion object {
        val SYMBOLS: List<Char> = listOf('#') + ('A'..'Z') + '*'

        fun <T> build(items: List<T>, descending: Boolean = false, label: (T) -> String): AlphabetIndex {
            val first = IntArray(SYMBOLS.size) { -1 }
            val buckets = ByteArray(items.size)
            items.forEachIndexed { position, item ->
                val symbol = alphabetBucket(label(item))
                val bucket = when (symbol) { '#' -> 0; '*' -> 27; else -> symbol - 'A' + 1 }
                buckets[position] = bucket.toByte()
                if (first[bucket] < 0) first[bucket] = position
            }
            return AlphabetIndex(buckets, first, descending)
        }
    }
}

internal fun fastScrollTarget(fraction: Float, itemCount: Int): Int =
    if (itemCount < 2) 0 else (fraction.coerceIn(0f, 1f) * (itemCount - 1)).toInt()
