package it.michele.diapason

import it.michele.diapason.library.nextName
import org.junit.Assert.assertEquals
import org.junit.Test

/** The name given to a new take, or proposed for a new loop. */
class NextNameTest {

    private fun next(vararg taken: String) = nextName(taken.toList()) { "Take $it" }

    @Test
    fun theNumberFollowsHowManyThereAre() {
        assertEquals("Take 1", next())
        assertEquals("Take 3", next("Take 1", "Take 2"))
        assertEquals("Take 3", next("Take 1", "Idea for the choir"))
    }

    @Test
    fun afterADeletionNoNameIsRepeated() {
        assertEquals("Take 4", next("Take 1", "Take 3"))
        assertEquals("Take 4", next("Take 2", "Take 3"))
        assertEquals("Take 6", next("Take 1", "Take 3", "Take 4", "Take 5"))
    }
}
