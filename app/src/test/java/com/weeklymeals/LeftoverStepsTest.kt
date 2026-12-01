package com.weeklymeals

import org.junit.Assert.assertEquals
import org.junit.Test

/** Which shared (leftover) ingredients a cooking step names, so each gets its own note. */
class LeftoverStepsTest {
    private val beef = "ground beef"
    private val onion = "yellow onions"
    private val broth = "beef broth"
    private val groups = mapOf(
        onion to listOf(onion, "Onion"),
        beef to listOf(beef, "Ground beef"),
        broth to listOf(broth, "Beef broth"),
    )

    @Test fun beefAndOnionBothNoted() =
        assertEquals(listOf(beef, onion), Cook.mentionedGroups("Brown beef and onion on SAUTÉ", groups))

    @Test fun brothIsNotTheBeef() =
        assertEquals(listOf(broth), Cook.mentionedGroups("Add rice, cabbage, tomatoes, sauce, broth, sugar and vinegar", groups))

    @Test fun beefBrothByFullNameIsOnlyBroth() =
        assertEquals(listOf(broth), Cook.mentionedGroups("Pour in the beef broth", groups))

    @Test fun nothingShared() = assertEquals(emptyList<String>(), Cook.mentionedGroups("Stir and season", groups))

    @Test fun leanGroundBeefIsGroundBeef() {
        assertEquals(Logic.searchTerm("Ground beef"), Logic.searchTerm("Lean ground beef"))
        assertEquals(Logic.searchTerm("Ground beef"), Logic.searchTerm("93% lean ground beef"))
        assertEquals(Logic.searchTerm("Ground beef"), Logic.searchTerm("80/20 ground beef"))
        assertEquals(Logic.searchTerm("Ground turkey"), Logic.searchTerm("Extra-lean ground turkey"))
    }
}
