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
     * landline, a family on one mobile - and in that case nothing is filed,
     * rather than filed under whichever name sorted first. Guessing silently
     * is worse than not offering: a wrong interaction has to be noticed before
     * it can be deleted, and it is about somebody's family.
     *
     * That is a rule about writing, and for a while it was also the only
     * answer the briefing could get, so a shared landline rang with nothing on
     * the screen but the number - the one case where the number is no use.
     * Telling somebody who is ringing is not a guess and files nothing, so it
     * asks [candidates] instead (#240).
     */
    fun match(number: String, cards: List<Card>): String? = candidates(number, cards).singleOrNull()

    /**
     * Every card this number is on (#240).
     *
     * The same question [match] asks, before it is narrowed to one answer, and
     * it is defined here so the two cannot drift: the briefing and the offer
     * to record must be told the same thing about who is ringing and then
     * differ on what to do about it.
     *
     * The difference is what each of them does with several names. Filing
     * needs one person, so it stops. Saying who is ringing does not: two names
     * on a ringing phone is the answer, and the number on its own - which is
     * all a dialer can show for a shared landline - is not.
     */
    fun candidates(number: String, cards: List<Card>): List<String> {
        if (number.isBlank()) return emptyList()
        return cards.filter { card -> card.numbers.any { Import.sameNumber(number, it) } }.map { it.uid }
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
        /**
         * The most recent thing written down about them, which is what this
         * app is for and was looked at by nobody while the phone rang (#206).
         *
         * Lent him the drill; owes me for June; do not mention the dog. Found
         * later in the app is found after the call, which is the moment
         * somebody stops bothering.
         */
        val note: String?,
        /**
         * Tasks that are open and not due yet, soonest first.
         *
         * Separate from [due] because they are not late and must not be
         * counted as if they were, and bounded because a task six months out
         * is noise on a ringing phone.
         */
        val coming: List<Coming>,
        /**
         * What is owed and not settled yet, at most one each way (#208).
         *
         * Of everything held about somebody this is the one with money in it,
         * and it is also the one that must not be said carelessly: a settled
         * debt announced on a lock screen is the app saying something that
         * stopped being true.
         */
        val debts: List<Debt>,
    ) {
        /** Whether there is anything to say at all. */
        val empty: Boolean get() =
            daysSinceLast == null && due == 0 && note == null && coming.isEmpty() && debts.isEmpty()
    }

    /**
     * Whether a briefing is worth putting on the screen (#242).
     *
     * Not a question about this app alone, which is why it is a question and
     * not a property of [Brief]. When there is something to say - a note, a
     * debt, something due - it is worth saying, always: that is what the
     * feature is.
     *
     * When the name is all there is, it depends on whether the phone is
     * already showing it. These people are only in the phone's address book
     * when the mirror has written them there, and it is off until it is asked
     * for; without it the dialer has the number and nothing else. Measured
     * before this: a card with a number and no rows rang with no notification
     * at all, under a setting called "Tell me who is ringing".
     *
     * Repeating a name the dialer is already showing is noise, and noise is
     * how a notification gets switched off for good - the same reason nothing
     * is offered for a stranger's number.
     */
    fun worthBriefing(brief: Brief, dialerShowsName: Boolean): Boolean =
        !brief.empty || !dialerShowsName

    /** An open task and how far off it is; `days` is null when it has no date. */
    data class Coming(val label: String, val days: Long?)

    /**
     * An unsettled debt: how much, in what, and which way it goes.
     *
     * [minor] is minor units as everywhere else, so the words and the grouping
     * are decided where the language is known. Null when somebody recorded
     * that a debt exists without saying how much, which the form allows.
     */
    data class Debt(val minor: Long?, val currency: String?, val theyOwe: Boolean)

    /** How many of those fit on one line of a notification somebody glances at. */
    const val COMING = 2

    /**
     * How much of a note fits there as well. Long enough for a sentence
     * somebody wrote in a hurry, short enough not to push the rest off.
     */
    const val NOTE_CHARS = 60

    /**
     * A note in one line: its title, or its first line when somebody wrote the
     * title into the body instead, cut to [NOTE_CHARS] on a word where it can
     * be. The same reading `Titles` does, without reaching for a translation -
     * nothing here needs one.
     */
    private fun noteOf(i: Item): String? {
        val raw = i.data.string("title")?.ifBlank { null }
            ?: i.data.string("body").orEmpty().lineSequence().firstOrNull { it.isNotBlank() }
        val text = raw?.trim().orEmpty()
        if (text.isEmpty()) return null
        if (text.length <= NOTE_CHARS) return text
        val cut = text.take(NOTE_CHARS)
        // On the last space rather than mid-word, unless the cut leaves almost
        // nothing - one very long word is better shown broken than hidden.
        val space = cut.lastIndexOf(' ')
        return (if (space > NOTE_CHARS / 2) cut.take(space) else cut).trimEnd() + "…"
    }

    /** [person] is whose card this is, so that a birthday written on the card
     *  and never copied into a row still counts as something due today. Null
     *  when the caller has the rows but not the card. */
    fun brief(items: List<Item>, person: Feed.Person?, today: CivilDate, zone: Zone = Zone.UTC): Brief {
        val last = items
            .filter { it.kind == Kind.ACTIVITY }
            .mapNotNull { i -> i.data.long("happened_at")?.let { it to i } }
            .maxByOrNull { it.first }
        // The same rule the daily notification uses, so the two cannot
        // disagree about whether something is due.
        val dueNow = Notify.due(items, listOfNotNull(person), today)
        val late = dueNow.map { it.localId }.toSet()
        return Brief(
            daysSinceLast = last?.let { today.toEpochDay() - CivilDate.ofEpochSecond(it.first, zone.offsetSeconds(it.first)).toEpochDay() },
            lastSummary = last?.second?.data?.string("summary")?.ifBlank { null },
            due = dueNow.size,
            note = items
                .filter { it.kind == Kind.NOTE }
                .maxByOrNull { it.data.long("created_at") ?: 0L }
                ?.let { noteOf(it) },
            // Minus whatever is already late, which is counted above: a task
            // due this morning would otherwise be announced twice, once as a
            // number and once by name.
            coming = Feed.openTasks(items)
                .filter { it.localId !in late }
                .take(COMING)
                .map { t ->
                    Coming(
                        label = t.data.string("title").orEmpty().trim(),
                        days = t.data.long("due_at")?.let { CivilDate.ofEpochSecond(it).toEpochDay() - today.toEpochDay() },
                    )
                }
                .filter { it.label.isNotBlank() },
            // The largest unsettled one each way, and no more than that: a
            // line somebody glances at cannot hold a ledger.
            //
            // Not a sum, on purpose. Two debts in two currencies cannot be
            // added up without inventing a rate, and adding across directions
            // would turn "they owe me fifty, I owe them two hundred" into one
            // number that is true of neither. One each way says both.
            debts = items
                .filter { it.kind == Kind.DEBT && it.data.string("status") != "settled" }
                .groupBy { it.data.string("direction") == "i_owe" }
                .values
                .mapNotNull { sameWay ->
                    sameWay.maxByOrNull { it.data.long("amount") ?: 0L }?.let { d ->
                        Debt(
                            minor = d.data.long("amount"),
                            currency = d.data.string("currency"),
                            theyOwe = d.data.string("direction") != "i_owe",
                        )
                    }
                }
                // Owed to you first: it is the one that needs saying before
                // the call rather than after it.
                .sortedByDescending { it.theyOwe },
        )
    }
}
