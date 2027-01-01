package com.weeklymeals

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

/** Finish week with a meal kept for next week, its ingredients already bought. */
class KeptMealsTest {
    private val mac = Recipe(1, "Chili Mac", "", 4, emptyList(), listOf(Ingredient(1.0, "lb", "Ground beef"), Ingredient(8.0, "oz", "Elbow macaroni")))
    private val burgers = Recipe(2, "Burgers", "", 4, emptyList(), listOf(Ingredient(1.0, "lb", "Ground beef"), Ingredient(1.0, "", "Onion")))
    private val recipes = mapOf(1 to mac, 2 to burgers)
    private val corn = Side("corn", "Corn", ingredients = listOf(Ingredient(4.0, "", "Corn on the cob")), steps = emptyList())
    private val slaw = Side("slaw", "Slaw", ingredients = listOf(Ingredient(1.0, "bag", "Coleslaw mix")), steps = emptyList())
    private val sides = mapOf("corn" to corn, "slaw" to slaw)
    private val week = UserState(
        week = listOf(2, 1), days = mapOf(2 to 0, 1 to 2), sides = mapOf(1 to "corn", 2 to "slaw"), servings = 4, doubled = setOf(1),
    )
    private fun next(bought: Boolean = true) = Kept.carryOver(week, UserState(servings = 4), setOf(1), emptySet(), bought)
    private fun buys(st: UserState) = Kept.toBuy(st, recipes, sides).associate { it.name to it.qty }

    @Test fun keepsDaySideAndSize() {
        val st = next()
        assertEquals(listOf(1), st.week)
        assertEquals(2, Logic.dayPlan(st).dayOf(1))
        assertEquals("corn", st.sides[1])
        assertEquals(setOf(1), st.doubled)
    }

    @Test fun boughtMealIsNotOnTheList() = assertTrue(buys(next()).isEmpty())

    @Test fun notBoughtMealIsOnTheList() = assertEquals(setOf("Ground beef", "Elbow macaroni", "Corn on the cob"), buys(next(bought = false)).keys)

    @Test fun anotherMealStillBuysItsOwn() {
        val st = next().copy(week = listOf(1, 2), doubled = emptySet())
        assertEquals(mapOf("Ground beef" to 1.0, "Onion" to 1.0), buys(st))
    }

    @Test fun needItPutsItBack() {
        val st = next().copy(week = listOf(1, 2), doubled = emptySet(), keptBuy = setOf(Logic.searchTerm("Ground beef")))
        assertEquals(2.0, buys(st)["Ground beef"]!!, 1e-9)
        assertTrue("Elbow macaroni" !in buys(st))
    }

    @Test fun newSideIsBought() = assertEquals(setOf("Coleslaw mix"), buys(next().copy(sides = mapOf(1 to "slaw"))).keys)

    @Test fun eatenLeavesOutTheKeptMeal() {
        val st = Kept.eaten(week, setOf(1), emptySet())
        assertEquals(listOf(2), st.week)
        assertEquals(0, Logic.dayPlan(st).dayOf(2))
    }

    private val fri = LocalDate.of(2027, 1, 1)

    @Test fun finishedEarlyMeansNextWeek() {
        // Finished Friday: Wednesday's kept meal is next Wednesday, before and after the weekend.
        val wed = LocalDate.of(2027, 1, 6)
        assertEquals(wed, Kept.dateOf(2, 0, fri, fri, true))
        assertEquals(wed, Kept.dateOf(2, 0, LocalDate.of(2027, 1, 4), fri, true))
        // Its own day, kept that same day.
        assertEquals(fri.plusDays(7), Kept.dateOf(4, 0, fri, fri, true))
        // Saturday hasn't come yet, and nothing moves when the week isn't finished.
        assertEquals(fri.plusDays(1), Kept.dateOf(5, 0, fri, fri))
        assertEquals(fri.minusDays(2), Kept.dateOf(2, 0, fri, null))
    }

    @Test fun finishedLateIsThisWeek() {
        val mon = LocalDate.of(2027, 1, 4)
        assertEquals(mon, Kept.dateOf(0, 0, mon, mon, true))
        assertEquals(mon.plusDays(2), Kept.dateOf(2, 0, mon, mon, true))
    }

    @Test fun meatFrozenAfterFinishingEarly() {
        val st = UserState(finishedAt = fri.atTime(12, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli())
        assertEquals(4, Kept.cookedFrom(st, fri))
        assertEquals(0, Kept.cookedFrom(st, fri.plusDays(5)))
    }
}
