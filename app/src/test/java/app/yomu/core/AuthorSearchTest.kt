package app.yomu.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AuthorSearchTest {

    @Test fun namesInAnyOrder() {
        assertTrue(AuthorSearch.authorMatches("Oda Eiichiro", "Eiichiro Oda"))
        assertTrue(AuthorSearch.authorMatches("Kishimoto Masashi, Oda Eiichiro", "Oda Eiichiro"))
        assertFalse(AuthorSearch.authorMatches("Kishimoto Masashi", "Oda Eiichiro"))
        assertFalse(AuthorSearch.authorMatches(null, "Oda"))
    }

    @Test fun splitsAuthorLists() {
        assertEquals(listOf("Oda Eiichiro", "Someone", "Other"), AuthorSearch.splitNames("Oda Eiichiro, Someone & Other (Art)"))
    }

    @Test fun detectsUncensored() {
        assertTrue(AuthorSearch.isUncensored("Some Title [Uncensored]"))
        assertTrue(AuthorSearch.isUncensored(null, "Action, Decensored"))
        assertFalse(AuthorSearch.isUncensored("Censorship Wars"))
    }

    @Test fun versionsShareATitleKey() {
        assertEquals(AuthorSearch.titleKey("My Comic"), AuthorSearch.titleKey("My Comic [Uncensored]"))
        assertEquals(AuthorSearch.titleKey("My Comic"), AuthorSearch.titleKey("my comic (Official)"))
        assertNotEquals(AuthorSearch.titleKey("My Comic"), AuthorSearch.titleKey("My Comic 2"))
    }

    @Test fun groupsDuplicatesButKeepsUncensoredApart() {
        val groups = AuthorSearch.group(
            listOf(
                AuthorSearch.Found("a", "My Comic", false),
                AuthorSearch.Found("b", "My Comic", false),
                AuthorSearch.Found("c", "My Comic [Uncensored]", true),
                AuthorSearch.Found("d", "Other", false),
            ),
        )
        assertEquals(3, groups.size)
        assertEquals(listOf("a", "b"), groups.first { !it.uncensored && it.copies.size == 2 }.copies)
        assertEquals(1, groups.count { it.uncensored })
    }
}
