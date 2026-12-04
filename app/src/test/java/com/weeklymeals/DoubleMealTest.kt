package com.weeklymeals

import org.junit.Assert.assertEquals
import org.junit.Test

/** A meal made at double needs twice the ingredients on the Shop list. */
class DoubleMealTest {
    private val r = Recipe(1, "Chili", "", 4, emptyList(), listOf(Ingredient(1.0, "lb", "Ground beef")))

    @Test fun normalMeal() =
        assertEquals(0.5, Logic.shopList(listOf(1), emptyMap(), mapOf(1 to r), emptyMap(), 2).single().qty, 1e-9)

    @Test fun doubledMeal() =
        assertEquals(1.0, Logic.shopList(listOf(1), emptyMap(), mapOf(1 to r), emptyMap(), 2, doubled = setOf(1)).single().qty, 1e-9)

    @Test fun doubledServings() {
        assertEquals(4, Logic.servFor(r, 2, true))
        assertEquals(2, Logic.servFor(r, 2, false))
    }
}
