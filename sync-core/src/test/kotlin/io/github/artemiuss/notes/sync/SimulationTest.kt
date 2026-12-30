package io.github.artemiuss.notes.sync

import java.util.concurrent.Callable
import java.util.concurrent.Executors
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * Random runs against an engine. The system property `simulation.runs` is the number of seeds, starting from
 * `simulation.start`, which is 1 by default. With `simulation.seed` only that one seed runs:
 *
 *     ./gradlew :sync-core:test --tests '*SimulationTest' -Psimulation.seed=17
 */
class SimulationTest {
    /** A wrong value must fail here. Otherwise a test of one seed would silently run others. */
    private fun number(name: String, default: Int) = System.getProperty(name).orEmpty().ifEmpty { "$default" }.toInt()

    private val runs = number("simulation.runs", 300)
    private val seeds = System.getProperty("simulation.seed").orEmpty().ifEmpty { null }?.toInt()?.let { it..it }
        ?: number("simulation.start", 1).let { it..Math.addExact(it, runs - 1) }

    @Test
    fun `sync keeps every promise in random runs`() {
        // In parts, because millions of results do not fit into the memory. The first part with a failure is enough.
        val (part, violations) = seeds.asSequence().chunked(PART).map { it to violations(it, ::realEngine) }
            .firstOrNull { (_, violations) -> violations.isNotEmpty() } ?: return
        val byInvariant = violations.entries.groupBy({ it.value.invariant }, { it.key })
        // A few examples of each kind are enough to work with, and shrinking takes time.
        val examples = byInvariant.values.flatMap { it.take(3) }.joinToString("\n\n") { report(it, ::realEngine) }
        val failed = byInvariant.mapValues { (_, seeds) -> "${seeds.size}, seeds ${seeds.take(20)}" }
        val again = byInvariant.values.joinToString("\n") { "./gradlew :sync-core:test --tests '*SimulationTest' -Psimulation.seed=${it.first()}" }
        fail("${violations.size} of the runs ${part.first()} to ${part.last()} failed: $failed\nTo repeat it:\n$again\n\n$examples")
    }

    @Test
    fun `a naive engine loses texts and does not converge`() {
        val found = naiveViolations(null)
        assertTrue(Invariant.TEXT_LOST in found, "found only $found")
        assertTrue(Invariant.NOT_THE_SAME in found, "found only $found")
        assertTrue(Invariant.REMOVED_WITHOUT_COPY in found, "found only $found")
    }

    @Test
    fun `needless uploads are noticed`() =
        assertTrue(Invariant.NEVER_QUIET in naiveViolations(LastWriterWins.Flaw.UPLOADS_UNCHANGED_NOTES))

    @Test
    fun `endless copies are noticed`() =
        assertTrue(Invariant.ENDLESS_GROWTH in naiveViolations(LastWriterWins.Flaw.COPIES_NOTES))

    @Test
    fun `changes to files that are not notes are noticed`() =
        assertTrue(Invariant.FOREIGN_FILE_CHANGED in naiveViolations(LastWriterWins.Flaw.TOUCHES_OTHER_FILES))

    @Test
    fun `exceptions from a run are noticed`() =
        assertTrue(Invariant.ENGINE_THREW in naiveViolations(LastWriterWins.Flaw.THROWS))

    /** If this fails, the simulation accuses the engine of what users did to each other. */
    @Test
    fun `an engine that does nothing is guilty only of not syncing`() {
        val found = violations((1..NAIVE_RUNS).toList()) { notes, _ -> IdleEngine(notes) }
        assertEquals(setOf(Invariant.NOT_THE_SAME), found.values.map { it.invariant }.toSet())
    }

    @Test
    fun `a seed always gives the same run`() {
        val naive = { notes: Notes, drive: Drive -> LastWriterWins(notes, drive) }
        for (seed in 1..20) assertEquals(logOf(scenario(seed), naive), logOf(scenario(seed), naive))
    }

    @Test
    fun `a failure is reduced to a few steps`() {
        val naive = { notes: Notes, drive: Drive -> LastWriterWins(notes, drive) }
        val seed = violations((1..NAIVE_RUNS).toList(), naive).entries.first { it.value.invariant == Invariant.TEXT_LOST }.key
        val short = shrink(scenario(seed)) { violation(it, naive)?.invariant == Invariant.TEXT_LOST }
        assertEquals(Invariant.TEXT_LOST, violation(short, naive)?.invariant)
        assertTrue(short.steps.size <= 6, "still ${short.steps.size} steps:\n${logOf(short, naive)}")
    }

    private fun naiveViolations(flaw: LastWriterWins.Flaw?): Set<Invariant> =
        violations((1..NAIVE_RUNS).toList()) { notes, drive -> LastWriterWins(notes, drive, flaw) }
            .values.map { it.invariant }.toSet()

    private fun violation(scenario: Scenario, engine: (Notes, Drive) -> Syncer): Violation? = try {
        Simulation(scenario, engine).run()
        null
    } catch (e: Violation) {
        e
    }

    /** The violations by seed. Each seed is independent, so they run in parallel. */
    private fun violations(seeds: List<Int>, engine: (Notes, Drive) -> Syncer): Map<Int, Violation> {
        val threads = Executors.newFixedThreadPool(Runtime.getRuntime().availableProcessors())
        try {
            val results = seeds.map { seed -> seed to threads.submit(Callable { violation(scenario(seed), engine) }) }
            return results.mapNotNull { (seed, result) ->
                val violation = try {
                    result.get()
                } catch (e: java.util.concurrent.ExecutionException) {
                    throw e.cause ?: e
                }
                violation?.let { seed to it }
            }.toMap()
        } finally {
            threads.shutdownNow()
        }
    }

    private fun logOf(scenario: Scenario, engine: (Notes, Drive) -> Syncer): String = buildString {
        try {
            Simulation(scenario, engine) { appendLine(it) }.run()
        } catch (e: Violation) {
            appendLine("=> ${e.message}")
            e.cause?.stackTrace?.take(8)?.forEach { appendLine("       at $it") }
        }
    }

    private fun report(seed: Int, engine: (Notes, Drive) -> Syncer): String {
        val whole = scenario(seed)
        val invariant = violation(whole, engine)?.invariant ?: return "Seed $seed failed only once: the run is not repeatable"
        val short = shrink(whole) { violation(it, engine)?.invariant == invariant }
        return "=== Seed $seed, $invariant, reduced from ${whole.steps.size} to ${short.steps.size} steps\n" +
            "${short.setup}\n${logOf(short, engine)}"
    }

    private companion object {
        const val NAIVE_RUNS = 200
        const val PART = 50_000
    }
}
