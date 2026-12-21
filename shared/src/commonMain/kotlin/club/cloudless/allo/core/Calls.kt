package club.cloudless.allo.core

/**
 * What the phone knows that a web page cannot: who just rang.
 *
 * This is the whole of the thinking, with none of the Android in it. The
 * platform hands over a call as four facts - a number, a direction, how long
 * it lasted and when - and gets back the only two answers that matter: whose
 * card this is, and whether anything happened that is worth offering to write
 * down. Everything that could be wrong about those answers can be tested on a
 * desktop, which is where it is tested.
 *
 * Two rules are deliberate and are the reason this is not a call log:
 *
 * - **Nothing is stored without being confirmed.** The app offers; a person
 *   taps. An app that silently filed every call would be a worse call log than
 *   the one already on the phone, and would quietly build a record of every
 *   taxi firm and cold caller in somebody's address book.
 * - **Nothing is offered for a number that is not already somebody's.** A
 *   stranger's number is not a relationship, and being asked to file one is
 *   noise, which is how notifications get switched off for good.
 */
object Calls {
    /** From the phone's point of view: who placed it, and whether it connected. */
    enum class Direction { INCOMING, OUTGOING, MISSED }

    /** A finished call, as the phone describes it. */
    data class Call(
        val number: String,
        val direction: Direction,
        /** How long it was connected. Zero for a call nobody picked up. */
        val seconds: Long,
        /** When it started, in epoch seconds. */
        val at: Long,
    )

    /** A card, reduced to the only part of it a phone number can be matched against. */
    data class Card(val uid: String, val numbers: List<String>)

    /**
     * Whose card this number is, when that question has one answer.
     *
     * Several cards sharing a number is a real thing - a couple with a
     * landline, a family on one mobile - and in that case the app says nothing
     * rather than filing the call under whichever name sorted first. Guessing
     * silently is worse than not offering: a wrong interaction has to be
     * noticed before it can be deleted, and it is about somebody's family.
     */
    fun match(number: String, cards: List<Card>): String? {
        if (number.isBlank()) return null
        val hits = cards.filter { card -> card.numbers.any { Import.sameNumber(number, it) } }
        return hits.singleOrNull()?.uid
    }

    /**
     * Whether a call is worth offering to record.
     *
     * A missed call is not an interaction - nothing was said - and neither is
     * one that never connected. They are still worth knowing about, which is
     * what the briefing is for; they are just not something to write down as
     * having happened.
     */
    fun worthRecording(call: Call): Boolean =
        call.direction != Direction.MISSED && call.seconds > 0 && call.number.isNotBlank()

    /**
     * The row that would be written. The words come from outside, already in
     * the right language: this file knows how long a call was, not how to say
     * it.
     */
    fun record(call: Call, summary: String, description: String = ""): JsonValue.Obj = jsonObj(
        "kind" to "call",
        "summary" to summary,
        "description" to description,
        // When it happened, not when it was filed. Somebody who taps the
        // notification the next morning should not get tomorrow's date.
        "happened_at" to call.at,
    )

    /**
     * What is worth knowing in the seconds before answering, as facts rather
     * than sentences.
     *
     * @param items everything already held about this one person.
     */
    data class Brief(
        /** Days since the last recorded interaction, or null if there is none. */
        val daysSinceLast: Long?,
        /** What that last interaction was, in the person's own words. */
        val lastSummary: String?,
        /** Reminders, tasks and dates due today or overdue - including, which
         *  is the point of using the same rule as the notification, a birthday. */
        val due: Int,
    ) {
        /** Whether there is anything to say at all. */
        val empty: Boolean get() = daysSinceLast == null && due == 0
    }

    /** [person] is whose card this is, so that a birthday written on the card
     *  and never copied into a row still counts as something due today. Null
     *  when the caller has the rows but not the card. */
    fun brief(items: List<Item>, person: Feed.Person?, today: CivilDate): Brief {
        val last = items
            .filter { it.kind == Kind.ACTIVITY }
            .mapNotNull { i -> i.data.long("happened_at")?.let { it to i } }
            .maxByOrNull { it.first }
        return Brief(
            daysSinceLast = last?.let { today.toEpochDay() - CivilDate.ofEpochSecond(it.first).toEpochDay() },
            lastSummary = last?.second?.data?.string("summary")?.ifBlank { null },
            // The same rule the daily notification uses, so the two cannot
            // disagree about whether something is due.
            due = Notify.due(items, listOfNotNull(person), today).size,
        )
    }
}
