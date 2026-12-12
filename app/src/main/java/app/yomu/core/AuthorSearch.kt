package app.yomu.core

/**
 * Matching and de-duplication for "all works of an author across every source".
 * No Android code, so it can be tested on its own.
 */
object AuthorSearch {

    /** Words in a title that only mark a version of the same comic. */
    private val VERSION_WORDS = setOf(
        "uncensored", "decensored", "uncen", "unzensiert", "official", "offiziell", "raw", "raws",
    )

    private val UNCENSORED = Regex("\\b(uncensored|decensored|uncen|unzensiert|unzensierte?)\\b", RegexOption.IGNORE_CASE)

    /** Author/artist names in a field like "Oda Eiichiro, Someone & Other". */
    fun splitNames(field: String?): List<String> =
        field.orEmpty()
            .split(Regex("\\s*(?:,|;|/|&|\\||\\band\\b|\\bund\\b|\\(.*?\\))\\s*", RegexOption.IGNORE_CASE))
            .map { it.trim() }
            .filter { LibrarySearch.tagKey(it).length >= 2 }
            .distinctBy { LibrarySearch.tagKey(it) }

    private fun tokens(name: String): Set<String> =
        Regex("[\\p{L}\\p{N}]+").findAll(LibrarySearch.fold(name)).map { it.value }.toSet()

    /**
     * True if one of the names in [field] is [name]. Word order, case and accents don't matter
     * ("Oda Eiichiro" = "Eiichiro Oda"); a longer name containing all words also counts
     * ("Eiichiro Oda (Story)" = "Eiichiro Oda"). Single short words must match exactly.
     */
    fun authorMatches(field: String?, name: String): Boolean {
        val wanted = tokens(name)
        if (wanted.isEmpty()) return false
        return splitNames(field).any { candidate ->
            val have = tokens(candidate)
            when {
                have.isEmpty() -> false
                have == wanted -> true
                // "ONE" must not match "One Piece Studio": a one-word name needs an exact match.
                wanted.size == 1 || have.size == 1 -> LibrarySearch.tagKey(candidate) == LibrarySearch.tagKey(name)
                else -> have.containsAll(wanted) || wanted.containsAll(have)
            }
        }
    }

    fun isUncensored(vararg texts: String?): Boolean = texts.any { it != null && UNCENSORED.containsMatchIn(it) }

    /**
     * Identity of a comic regardless of source: folded title without brackets, version words,
     * punctuation and spaces. "Solo Leveling (Official)" = "solo-leveling" = "SOLO LEVELING".
     */
    fun titleKey(title: String): String {
        val noBrackets = title.replace(Regex("[\\(\\[\\{【「].*?[\\)\\]\\}】」]"), " ")
        val words = Regex("[\\p{L}\\p{N}]+").findAll(LibrarySearch.fold(noBrackets)).map { it.value }
            .filter { it !in VERSION_WORDS }
            .toList()
        val key = words.joinToString("")
        // A title that was nothing but version words: fall back to the whole thing.
        return key.ifEmpty { LibrarySearch.tagKey(title) }
    }

    /** One found copy of a comic on one source. */
    data class Found<T>(val item: T, val title: String, val uncensored: Boolean)

    /** Copies of the same comic grouped; a censored and an uncensored version stay separate. */
    data class Group<T>(val key: String, val title: String, val uncensored: Boolean, val copies: List<T>)

    fun <T> group(found: List<Found<T>>): List<Group<T>> =
        found.groupBy { titleKey(it.title) + if (it.uncensored) "|u" else "|n" }
            .map { (k, list) ->
                Group(k, list.first().title, list.first().uncensored, list.map { it.item })
            }
}
