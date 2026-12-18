package com.weeklymeals

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pad Thai's rewritten steps: the sauce ingredients are priced, shelved and shown in the steps. */
class PadThaiTest {
    private val recipe = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }
        .decodeFromString(RecipeBundle.serializer(), java.io.File("src/main/assets/recipes.json").readText())
        .recipes.first { it.id == 14 }

    private fun shown(factor: Double) = Cook.withAmounts(
        recipe.steps, recipe.ingredients.map { it.copy(q = it.q * factor) }, factor,
    ).map { p -> p.joinToString("") { if (it.isAmount) "[${it.text}]" else it.text } }

    @Test fun stepsShowEveryAmount() {
        val out = shown(1.0)
        out.forEach { println(it) }
        val all = out.joinToString("\n")
        for (a in listOf("[8 oz rice noodles]", "[4 tbsp fish sauce]", "[3 tbsp brown sugar]", "[2 tbsp tamarind paste]",
            "[½ cup peanuts]", "[2 lime]", "[2 tbsp oil]", "[1 lb shrimp]", "[2 eggs]", "[1 cup bean sprouts]")) {
            assertTrue("missing $a in\n$all", all.contains(a))
        }
    }

    @Test fun soakHasATimer() = assertTrue(Logic.stepTimes(recipe.steps[0]).isNotEmpty())

    @Test fun sauceIsInThePantryAisle() {
        assertEquals(Logic.AISLES[5], Logic.aisle("Fish sauce"))
        assertEquals(Logic.AISLES[5], Logic.aisle("Tamarind paste"))
        assertEquals(Logic.AISLES[5], Logic.aisle("Brown sugar"))
    }
    @Test fun tamarindHasAPrice() = assertEquals(3.99, Prices.packPrice("Tamarind paste")!!, 1e-9)
    @Test fun fishSauceHasAPrice() = assertEquals(3.49, Prices.packPrice("Fish sauce")!!, 1e-9)
}
