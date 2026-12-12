package com.weeklymeals

import org.junit.Assert.assertEquals
import org.junit.Test

/** How many King Soopers packages the Shop list orders for what the week's recipes need. */
class ConversionsTest {
    private fun item(q: Double, u: String, name: String) = ShopItem("$name|$u".lowercase(), name, u, q, Logic.aisle(name))
    private fun buy(size: String, vararg items: ShopItem) =
        Logic.suggestQty(Logic.needOf(items.toList()), Product(upc = "1", title = "x", size = size, price = 1.0))

    // ---- Produce sold one at a time -------------------------------------------
    @Test fun cupsOfOnionAreWholeOnions() = assertEquals(3, buy("1 each", item(3.0, "cup", "Onion")))
    @Test fun cupsOfBellPepperAreWholePeppers() = assertEquals(4, buy("1 each", item(3.0, "cup", "Bell pepper")))
    @Test fun poundsOfZucchiniAreWholeZucchini() = assertEquals(4, buy("1 each", item(1.5, "lb", "Zucchini")))
    @Test fun countedOnionsStayOneForOne() = assertEquals(2, buy("1 each", item(2.0, "", "Onion")))
    @Test fun onionsInABag() = assertEquals(1, buy("3 lb", item(2.0, "", "Onion"), item(1.0, "cup", "Onion")))
    @Test fun greenOnionStalksAreOneBunch() = assertEquals(1, buy("1 bunch", item(3.0, "", "Green onions")))
    @Test fun garlicClovesAddUpToBulbs() = assertEquals(2, buy("1 ct", item(20.0, "clove", "Garlic")))
    @Test fun fewGarlicClovesAreOneBulb() = assertEquals(1, buy("1 ct", item(4.0, "clove", "Garlic")))
    @Test fun mushroomsGoByWeight() = assertEquals(1, buy("8 oz", item(8.0, "oz", "Mushrooms")))
    @Test fun jalapenosStayCounted() = assertEquals(3, buy("1 each", item(3.0, "", "Jalapeño")))

    // ---- Adding up first, rounding once -----------------------------------------
    @Test fun twoQuarterOnionsAreOneOnion() {
        val r1 = Recipe(1, "A", "", 4, emptyList(), listOf(Ingredient(0.5, "", "Onion")))
        val r2 = Recipe(2, "B", "", 4, emptyList(), listOf(Ingredient(0.5, "", "Onion")))
        val list = Logic.shopList(listOf(1, 2), emptyMap(), mapOf(1 to r1, 2 to r2), emptyMap(), 2)
        assertEquals(0.5, list.single().qty, 1e-9)
        assertEquals(1, buy("1 each", *list.toTypedArray()))
    }
    @Test fun recipePageStillRounds() = assertEquals(1.0, Logic.scale(Ingredient(0.5, "", "Onion"), 2, 4).q, 1e-9)

    // ---- Recipe units ----------------------------------------------------------
    @Test fun sticksOfButter() = assertEquals(2, buy("16 oz", item(6.0, "stick", "Butter")))
    @Test fun headsOfGarlic() = assertEquals(2, buy("1 ct", item(2.0, "head", "Garlic")))
    @Test fun gramsOfPasta() = assertEquals(1, buy("16 oz", item(200.0, "g", "Pasta")))
    @Test fun mlOfStock() = assertEquals(1, buy("32 fl oz", item(500.0, "ml", "Chicken stock")))
    @Test fun parsesNewUnits() {
        assertEquals(Ingredient(1.0, "stick", "Butter"), Logic.parseIngredient("1 stick butter"))
        assertEquals(Ingredient(200.0, "g", "Pasta"), Logic.parseIngredient("200 g pasta"))
        assertEquals(Ingredient(16.0, "fl oz", "Milk"), Logic.parseIngredient("16 fl oz milk"))
        assertEquals(Ingredient(1.0, "pint", "Cherry tomatoes"), Logic.parseIngredient("1 pint cherry tomatoes"))
        assertEquals(Ingredient(2.0, "", "Lemons"), Logic.parseIngredient("Juice of 2 lemons"))
    }
    @Test fun oldSavedUnitsAreFixed() {
        assertEquals(Ingredient(1.0, "stick", "Butter"), Logic.fixUnit(Ingredient(1.0, "", "Stick butter")))
        assertEquals(Ingredient(200.0, "g", "Pasta"), Logic.fixUnit(Ingredient(200.0, "", "G pasta")))
        assertEquals(Ingredient(2.0, "", "Eggs"), Logic.fixUnit(Ingredient(2.0, "", "Eggs")))
    }

    // ---- Weights that used to be missing ---------------------------------------
    @Test fun arugulaCupsCountTowardBags() {
        assertEquals(1, buy("5 oz", item(6.0, "cup", "Arugula")))
        assertEquals(2, buy("5 oz", item(10.0, "cup", "Arugula")))
    }

    // ---- Same thing, different words -------------------------------------------
    @Test fun pluralOnionsMerge() = assertEquals(Logic.searchTerm("Onion"), Logic.searchTerm("Large onions, diced"))
    @Test fun shreddedMozzarellaMerges() = assertEquals("mozzarella", Logic.searchTerm("Shredded mozzarella cheese"))
    @Test fun dicedTomatoesStayCanned() = assertEquals("diced tomatoes", Logic.searchTerm("Diced tomatoes"))

    // ---- Multipacks ------------------------------------------------------------
    @Test fun multipackCans() = assertEquals(1, buy("6 ct / 12 fl oz", item(4.0, "cup", "Chicken broth")))

    // ---- Things that already worked keep working ---------------------------------
    @Test fun cansOneForOne() = assertEquals(2, buy("15 oz", item(2.0, "can", "Black beans")))
    @Test fun twoCansBrothIsOneCarton() = assertEquals(1, buy("32 fl oz", item(2.0, "can", "Chicken broth")))
    @Test fun groundBeefPounds() = assertEquals(2, buy("16 oz", item(2.0, "lb", "Ground beef")))
    @Test fun tortillasByCount() = assertEquals(2, buy("10 ct", item(12.0, "", "Flour tortillas")))
    @Test fun eggsByCount() = assertEquals(1, buy("12 ct", item(8.0, "", "Eggs"), item(2.0, "", "Egg yolks")))
    @Test fun shreddedCheeseCups() = assertEquals(2, buy("8 oz", item(4.0, "cup", "Shredded cheddar")))
    @Test fun spiceJar() = assertEquals(1, buy("3.75 oz", item(1.5, "tbsp", "Paprika")))

    // Two recipes with 1 red bell pepper each, sold by weight: 2 peppers, not 1.
    @Test fun countedPeppersSoldByWeight() = assertEquals(2, buy("8 oz", item(1.0, "", "Red bell pepper"), item(1.0, "", "Red bell pepper")))
    @Test fun onionsInAPoundBag() = assertEquals(2, buy("16 oz", item(4.0, "", "Onion")))
    // Two half peppers (recipes halved) with a pepper listed by its own weight: 1, not 2.
    @Test fun onePepperSoldByItsWeight() = assertEquals(1, buy("4 oz", item(0.5, "", "Red bell pepper"), item(0.5, "", "Red bell pepper")))
    @Test fun cutSquashOnePerPiece() = assertEquals(2, buy("6 oz", item(2.0, "", "Butternut squash")))
}
