package app.yomu.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LibrarySearchTest {

    @Test fun parsesHashtagsAndText() {
        val q = LibrarySearch.parse("#fun,#action  pirate king")
        assertEquals(listOf("fun", "action"), q.tags)
        assertEquals("pirate king", q.text)
    }

    @Test fun hashtagsAreDeduplicated() {
        assertEquals(listOf("Fun"), LibrarySearch.parse("#Fun #fun").tags)
    }

    @Test fun foldRemovesCaseAndAccents() {
        assertEquals("grosse cafe", LibrarySearch.fold("Größe Café"))
    }

    @Test fun tagKeyKeepsOnlyLettersAndDigits() {
        assertEquals("scifi", LibrarySearch.tagKey("Sci-Fi"))
        assertEquals("sliceoflife", LibrarySearch.tagKey("Slice of Life"))
    }

    @Test fun tagScoreSameRelatedAndNone() {
        assertEquals(3, LibrarySearch.tagScore("Action", "action"))
        assertEquals(2, LibrarySearch.tagScore("Sports", "sport"))
        assertTrue(LibrarySearch.tagScore("Fantasy", "fant") >= 1)
        assertEquals(0, LibrarySearch.tagScore("Romance", "horror"))
    }

    @Test fun splitGenresAndUserTags() {
        assertEquals(listOf("Action", "Comedy", "Slice of Life"), LibrarySearch.splitGenres("Action, Comedy;Slice of Life, action"))
        assertEquals(listOf("fun", "lustig", "Slice-of-Life"), LibrarySearch.splitUserTags("#fun lustig, Slice-of-Life"))
    }

    @Test fun nameSearchFindsTitle() {
        val docs = listOf(
            SearchDoc(key = "1", title = "One Piece"),
            SearchDoc(key = "2", title = "Naruto"),
        )
        val hits = LibrarySearch.search(docs, LibrarySearch.parse("piece"), LibrarySearch.Mode.NAME)
        assertEquals("1", hits.first().doc.key)
        assertTrue(hits.none { it.doc.key == "2" })
    }
}
