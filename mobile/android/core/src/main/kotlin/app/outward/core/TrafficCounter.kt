package app.outward.core

/** Native cumulative counters -> deltas, never counted twice after a repeated sample. */
class TrafficCounter(initial: Map<String, Long> = emptyMap()) {
    private val months = initial.toMutableMap()
    private var lastUp = 0L
    private var lastDown = 0L
    fun sample(month: String, up: Long, down: Long): Long {
        require(Regex("[0-9]{4}-[0-9]{2}").matches(month) && up >= 0 && down >= 0)
        val delta = (up - lastUp).coerceAtLeast(0) + (down - lastDown).coerceAtLeast(0)
        months[month] = Math.addExact(months[month] ?: 0L, delta)
        lastUp = up; lastDown = down
        return months.getValue(month)
    }
    fun totals(): Map<String, Long> = months.toSortedMap().entries.toList().takeLast(24).associate { it.toPair() }
}
