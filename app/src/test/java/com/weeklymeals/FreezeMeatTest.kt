package com.weeklymeals

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime

/** Putting this week's meat in the freezer from Kitchen > Freezer. */
class FreezeMeatTest {
    private val fri = LocalDate.of(2027, 1, 1)
    private val noon = fri.atTime(12, 0)
    private val nightBefore = listOf(ThawTime())
    private fun bag(term: String, count: Int = 0, lb: Double = 0.0, id: String = term, at: Long = 0L) =
        FreezerItem(id, term, term, count, lb, at, byCount = count > 0)
    private fun choice(vararg days: Long, bought: Boolean = true) =
        FreezeChoice(bag("pork chop", lb = 3.0), days.map { FreezeMeal(fri.plusDays(it), "Meal") }, bought)

    @Test fun meatByAisle() {
        assertTrue(FreezeMeat.isMeat("chicken breast", Logic.AISLES[1]))
        assertTrue(FreezeMeat.isMeat("italian sausage", Logic.AISLES[1]))
        assertTrue(FreezeMeat.isMeat("shrimp", Logic.AISLES[4]))
        assertFalse(FreezeMeat.isMeat("frozen peas", Logic.AISLES[4]))
        assertFalse(FreezeMeat.isMeat("chicken broth", Logic.AISLES[5]))
    }

    @Test fun soonMealsStartUnticked() {
        assertFalse(FreezeMeat.startsTicked(choice(0), fri))
        assertFalse(FreezeMeat.startsTicked(choice(1, 4), fri))
        assertTrue(FreezeMeat.startsTicked(choice(2), fri))
        assertTrue(FreezeMeat.startsTicked(choice(-2, 3), fri))
        assertFalse(FreezeMeat.startsTicked(choice(-2), fri))
        assertTrue(FreezeMeat.startsTicked(choice(), fri))
        assertFalse(FreezeMeat.startsTicked(choice(3, bought = false), fri))
    }

    @Test fun reminderNotes() {
        assertEquals("Reminder Sun 8:00 PM", FreezeMeat.note(choice(3), true, nightBefore, noon))
        assertEquals("Needed tomorrow", FreezeMeat.note(choice(1), true, nightBefore, noon))
        assertEquals("Thaw reminders are off in Settings", FreezeMeat.note(choice(3), false, nightBefore, noon))
        assertEquals("No reminder time left before this meal", FreezeMeat.note(choice(3), true, emptyList(), noon))
    }

    @Test fun reminderAlreadyGoneIsSkipped() {
        val times = listOf(ThawTime(before = 2), ThawTime(before = 1))
        assertEquals(LocalDateTime.of(2027, 1, 2, 20, 0), FreezeMeat.reminderAt(fri.plusDays(2), times, fri.atTime(21, 0)))
    }

    @Test fun addsToTheSameBagAndKeepsTheOlderDate() {
        val out = FreezeMeat.putIn(listOf(bag("chicken breast", count = 2, id = "a", at = 5)), bag("chicken breast", count = 6, id = "b", at = 9), emptySet())
        assertEquals(listOf(bag("chicken breast", count = 8, id = "a", at = 5)), out)
    }

    @Test fun leavesABagSavedForATypedMeal() {
        val out = FreezeMeat.putIn(listOf(bag("ribs", lb = 3.0, id = "a")), bag("ribs", lb = 2.0, id = "b"), setOf("a"))
        assertEquals(listOf("a", "b"), out.map { it.id })
    }

    @Test fun poundsAndPiecesStaySeparate() =
        assertEquals(2, FreezeMeat.putIn(listOf(bag("steak", lb = 2.0, id = "a")), bag("steak", count = 3, id = "b"), emptySet()).size)
}
