package io.github.artemiuss.notes.sync

import kotlin.random.Random

/**
 * A random run written down as data. Every step has its own seed and chooses what it acts on from the state it finds,
 * so any step can be removed and the others still make sense. That is what makes [shrink] possible.
 */
data class Scenario(val seed: Int, val setup: Setup, val steps: List<Step>)

data class Setup(val files: Int, val historyLimit: Int, val clockErrors: List<Long>)

sealed interface Step

/** Something a person does. [phone] is used only by the actions that happen on a phone. */
data class Act(val kind: Kind, val seed: Int, val phone: Int = 0, val stop: Stop? = null) : Step {
    override fun toString() = if (kind.onPhone) "$kind on phone${phone + 1}" else "$kind"
}

/** The app does its work on a phone, and things go wrong meanwhile. */
data class Run(val task: Task, val seed: Int, val phone: Int, val troubles: List<Trouble> = emptyList()) : Step

enum class Task { SYNC, CHANGE_FOLDER }

enum class Kind(val weight: Int, val onPhone: Boolean = false, val duringRun: Boolean = true) {
    CREATE(8, onPhone = true),
    EDIT(12, onPhone = true),
    OPEN_EDITOR(6, onPhone = true),
    TYPE_IN_EDITOR(10, onPhone = true),
    CLOSE_EDITOR(1, onPhone = true),
    RENAME(5, onPhone = true),
    DELETE(6, onPhone = true),
    RESTORE(4, onPhone = true),
    ANSWER_QUESTION(5, onPhone = true),
    MARK_SEEN(1, onPhone = true),
    CLEAN_UP(2, onPhone = true),
    RESTART_APP(1, onPhone = true, duringRun = false),

    WEB_CREATE(4),
    WEB_EDIT(10),
    WEB_RENAME(4),
    WEB_TRASH(5),
    WEB_TRASH_MANY(3),
    WEB_UNTRASH(4),
    WEB_MOVE_OUT(3),
    WEB_MOVE_BACK(3),
    WEB_DELETE_PERMANENTLY(2),
    WEB_TAKE_ACCESS(2),
    WEB_GIVE_ACCESS_BACK(3),
    WEB_ADD_OTHER_FILE(1),
    WEB_TRASH_FOLDER(1),
    WEB_UNTRASH_FOLDER(2),
    WEB_DELETE_FOLDER(1),

    /** The computer receives the current files, or only some of them. */
    COMPUTER_REFRESH(6),

    /** The computer saves over whatever is in Drive, starting from the text it received last. */
    COMPUTER_SAVE(10),

    /** The editor deletes the file and creates a new one, which gets a new ID. */
    COMPUTER_REPLACE(4),

    /** The same, but the deletion reaches Drive first and the new file only with the next step of this kind. */
    COMPUTER_REPLACE_SLOWLY(3),

    DRIVE_PURGES_HISTORY(1),
    DRIVE_BREAKS_HISTORY(1),
    TIME_PASSES(3),
}

/** A crash at a durable step of the phone. */
data class Stop(val step: Int, val before: Boolean)

/** The request number [number] of kind [op] in a run, or if [op] is null, the moment with this number. */
data class Moment(val op: Op?, val number: Int) {
    override fun toString() = "${op ?: "moment"} no. $number"
}

sealed interface Trouble

/** Someone acts exactly between two requests or transactions. */
data class Meanwhile(val at: Moment, val step: Step) : Trouble

/** If [lasting], all later requests fail as well. */
data class Failure(val at: Moment, val fault: Fault, val lasting: Boolean) : Trouble

data class Crashed(val stop: Stop) : Trouble

data class Cancelled(val afterChecks: Int) : Trouble

fun scenario(seed: Int): Scenario {
    val random = Random(seed)
    val setup = Setup(
        files = random.nextInt(11),
        historyLimit = listOf(2, 3, 10, 1000).random(random),
        clockErrors = List(2) { random.nextLong(-12 * HOUR, 12 * HOUR) },
    )
    val steps = List(random.nextInt(5, 60)) {
        when (random.nextInt(100)) {
            in 0..<30 -> listOf(randomRun(random))
            in 30..<45 -> attackedChange(random)
            else -> listOf(randomAct(random))
        }
    }
    return Scenario(seed, setup, steps.flatten())
}

/**
 * A change on a phone, and somebody else touches the same file at the worst moment while it is sent. Pure chance gets
 * there in one run out of 500, and this is the situation in which sync can destroy a text.
 */
private fun attackedChange(random: Random): List<Step> {
    val phone = random.nextInt(2)
    val change = listOf(Kind.EDIT, Kind.EDIT, Kind.EDIT, Kind.TYPE_IN_EDITOR, Kind.DELETE, Kind.RENAME).random(random)
    val write = when (change) {
        Kind.DELETE -> Op.TRASH
        Kind.RENAME -> Op.RENAME
        else -> Op.UPDATE
    }
    val troubles = buildList {
        val attack = listOf(
            Kind.WEB_EDIT, Kind.WEB_EDIT, Kind.COMPUTER_SAVE, Kind.COMPUTER_REPLACE, Kind.WEB_TRASH, Kind.WEB_RENAME,
            Kind.WEB_MOVE_OUT, Kind.WEB_DELETE_PERMANENTLY, Kind.EDIT, Kind.DELETE, Kind.RENAME,
        ).random(random)
        add(Meanwhile(Moment(write, 1), Act(attack, random.nextInt(), phone)))
        if (random.nextInt(3) == 0) add(Failure(Moment(write, 1), Fault.entries.random(random), lasting = random.nextBoolean()))
        if (random.nextInt(4) == 0) add(Crashed(randomStop(random, 6)))
        if (random.nextInt(4) == 0) {
            // After the write come the requests that look for what was overwritten.
            val next = listOf(Op.REVISIONS, Op.DOWNLOAD_REVISION, Op.GET).random(random)
            val kind = listOf(Kind.DRIVE_PURGES_HISTORY, Kind.DRIVE_BREAKS_HISTORY, Kind.WEB_EDIT, Kind.EDIT).random(random)
            add(Meanwhile(Moment(next, random.nextInt(1, 4)), Act(kind, random.nextInt(), phone)))
        }
    }
    return listOf(Act(change, random.nextInt(), phone), Run(Task.SYNC, random.nextInt(), phone, troubles))
}

private fun randomAct(random: Random, duringRun: Boolean = false, phone: Int = random.nextInt(2)): Act {
    val kinds = Kind.entries.filter { it.duringRun || !duringRun }
    var left = random.nextInt(kinds.sumOf { it.weight })
    val kind = kinds.first { left -= it.weight; left < 0 }
    val stop = if (kind.onPhone && !duringRun && random.nextInt(20) == 0) randomStop(random, 3) else null
    return Act(kind, random.nextInt(), phone, stop)
}

private fun randomRun(random: Random): Run {
    val phone = random.nextInt(2)
    val task = if (random.nextInt(12) == 0) Task.CHANGE_FOLDER else Task.SYNC
    val troubles = buildList {
        if (random.nextInt(100) < 50) {
            repeat(random.nextInt(1, 5)) { add(Meanwhile(randomMoment(random), randomMeanwhile(random, phone))) }
        }
        if (random.nextInt(100) < 25) {
            repeat(random.nextInt(1, 4)) {
                add(Failure(randomMoment(random), Fault.entries.random(random), lasting = random.nextInt(4) == 0))
            }
        }
        if (random.nextInt(100) < 20) add(Crashed(randomStop(random, listOf(4, 12, 40).random(random))))
        if (random.nextInt(100) < 5) add(Cancelled(random.nextInt(12)))
    }
    return Run(task, random.nextInt(), phone, troubles)
}

private fun randomMeanwhile(random: Random, phone: Int): Step =
    if (random.nextInt(8) == 0) Run(Task.SYNC, random.nextInt(), 1 - phone) else randomAct(random, duringRun = true)

private fun randomStop(random: Random, steps: Int) = Stop(random.nextInt(1, steps + 1), random.nextBoolean())

/** Half of the moments are chosen by the kind of request, because uploads are rare but the most dangerous. */
private fun randomMoment(random: Random): Moment =
    if (random.nextBoolean()) Moment(Op.entries.random(random), random.nextInt(1, 4))
    else Moment(null, random.nextInt(1, listOf(5, 15, 50).random(random)))

/**
 * Looks for a shorter scenario for which [stillFails] is true: removes steps, then the troubles inside runs. Stops after
 * [budget] attempts and returns the best so far.
 */
fun shrink(scenario: Scenario, budget: Int = 4000, stillFails: (Scenario) -> Boolean): Scenario {
    var best = scenario
    var left = budget
    fun attempt(candidate: Scenario): Boolean {
        if (candidate == best || left <= 0) return false
        left--
        return stillFails(candidate).also { if (it) best = candidate }
    }
    do {
        val before = best
        var size = (best.steps.size / 2).coerceAtLeast(1)
        while (size > 0) {
            // From the end, because the last steps are most often the ones that are not needed.
            var from = best.steps.size - size
            while (from > -size) {
                val start = from.coerceAtLeast(0)
                val end = (from + size).coerceAtMost(best.steps.size)
                if (start < end) attempt(best.copy(steps = best.steps.subList(0, start) + best.steps.subList(end, best.steps.size)))
                from -= size
            }
            size /= 2
        }
        for (index in best.steps.indices) {
            var again = true
            while (again) again = best.steps[index].simpler().any { simpler ->
                attempt(best.copy(steps = best.steps.toMutableList().also { it[index] = simpler }))
            }
        }
        if (best.setup.files > 0) attempt(best.copy(setup = best.setup.copy(files = best.setup.files / 2)))
        attempt(best.copy(setup = best.setup.copy(historyLimit = 1000)))
        attempt(best.copy(setup = best.setup.copy(clockErrors = listOf(0, 0))))
    } while (best != before && left > 0)
    return best
}

private fun Step.simpler(): List<Step> = when (this) {
    is Act -> if (stop == null) emptyList() else listOf(copy(stop = null))
    is Run -> troubles.map { copy(troubles = troubles - it) }
}

const val HOUR = 60L * 60 * 1000
