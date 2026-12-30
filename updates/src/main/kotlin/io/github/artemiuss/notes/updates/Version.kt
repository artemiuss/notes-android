package io.github.artemiuss.notes.updates

/** A version such as `0.4.0` or `0.4.0-rc.1`, in the order of https://semver.org. `0.4` is the same as `0.4.0`. */
internal class Version private constructor(private val numbers: List<Long>, private val suffix: List<String>) : Comparable<Version> {
    val isPreRelease: Boolean get() = suffix.isNotEmpty()

    override fun compareTo(other: Version): Int {
        for (i in 0 until maxOf(numbers.size, other.numbers.size)) {
            val order = (numbers.getOrNull(i) ?: 0).compareTo(other.numbers.getOrNull(i) ?: 0)
            if (order != 0) return order
        }
        // A pre-release comes before the release.
        if (!isPreRelease || !other.isPreRelease) return isPreRelease.compareTo(other.isPreRelease) * -1
        for ((a, b) in suffix.zip(other.suffix)) {
            val order = compare(a, b)
            if (order != 0) return order
        }
        return suffix.size.compareTo(other.suffix.size)
    }

    /** Numbers are compared as numbers and come before words. */
    private fun compare(a: String, b: String): Int {
        val (isNumberA, isNumberB) = a.isNumber() to b.isNumber()
        return when {
            isNumberA && isNumberB -> a.toBigInteger().compareTo(b.toBigInteger())
            isNumberA -> -1
            isNumberB -> 1
            else -> a.compareTo(b)
        }
    }

    /** `-1` is a word here. */
    private fun String.isNumber() = all { it in '0'..'9' }

    companion object {
        /** Not `\d`: on Android, that includes the digits of other scripts. */
        private val PATTERN = Regex(
            """([0-9]{1,9}(?:\.[0-9]{1,9}){1,3})(?:-([0-9A-Za-z-]{1,20}(?:\.[0-9A-Za-z-]{1,20}){0,4}))?""",
        )

        /** Null if [text] is something else. */
        fun parse(text: String): Version? {
            val (numbers, suffix) = PATTERN.matchEntire(text)?.destructured ?: return null
            return Version(numbers.split('.').map { it.toLong() }, suffix.split('.').filter { it.isNotEmpty() })
        }
    }
}
