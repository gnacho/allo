package club.cloudless.allo.core

/**
 * Where somebody stands against the rhythm they were given, and what of it
 * there is to draw.
 *
 * Here rather than in the composables because it is a claim about somebody:
 * the ring round an avatar says "you are late" on every list in the app, and
 * it has to say it on the same day the home screen lists them. A test holds
 * the two together.
 */
object Rhythm {
    sealed interface State {
        /** No rhythm, which is the default: nothing is drawn, nobody is chased. */
        data object None : State

        /** A rhythm and nothing logged. Not zero days and not a long silence:
         *  the app does not know, and draws that it does not know. */
        data object Unknown : State

        /** Inside it. [left] is how much of the rhythm remains, 0 to 1. */
        data class Within(val days: Long, val left: Float) : State

        /** Past it. */
        data class Past(val days: Long) : State
    }

    /** [last] is the latest interaction, in unix seconds, as [Feed.lastActivity] has it. */
    fun of(cadence: Cadence?, last: Long?, nowSeconds: Long): State {
        if (cadence == null) return State.None
        if (last == null) return State.Unknown
        val days = (nowSeconds - last).floorDiv(DAY)
        if (days > cadence.days) return State.Past(days)
        // An interaction dated later today than now is still today.
        val spent = days.coerceAtLeast(0)
        return State.Within(spent, 1f - spent.toFloat() / cadence.days)
    }

    /** How far back the strip on a sheet goes. A rolling year and not the
     *  calendar one, which would be an empty strip every January. */
    const val SPAN_DAYS = 365

    /**
     * Where each interaction with [uid] falls on that strip, 0 the oldest edge
     * and 1 today, oldest first. Two on one day are one mark.
     */
    fun marks(items: List<Item>, uid: String, nowSeconds: Long): List<Float> = items.asSequence()
        .filter { it.kind == Kind.ACTIVITY && Participants.involves(it.data, it.contact, uid) }
        .mapNotNull { it.data.long("happened_at") }
        .map { (nowSeconds - it).floorDiv(DAY) }
        .filter { it in 0..SPAN_DAYS }
        .distinct()
        .sortedDescending()
        .map { 1f - it.toFloat() / SPAN_DAYS }
        .toList()

    /**
     * The moment to write down for an interaction that happened on [day].
     *
     * Whole days before [nowSeconds] rather than noon or midnight of that day:
     * everything that reads `happened_at` counts in steps of 86,400 from now,
     * and at ten in the morning yesterday's noon is "today" to all of them.
     */
    fun happenedOn(day: CivilDate, today: CivilDate, nowSeconds: Long): Long =
        nowSeconds - (today.toEpochDay() - day.toEpochDay()) * DAY

    /** The day an interaction reads as, the inverse of [happenedOn]. */
    fun dayOf(happenedAt: Long, today: CivilDate, nowSeconds: Long): CivilDate =
        today.plusDays(-(nowSeconds - happenedAt).floorDiv(DAY))

    private const val DAY = 86_400L
}
