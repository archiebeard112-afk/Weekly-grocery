package com.weeklymeals

import org.junit.Assert.assertEquals
import org.junit.Test

/** Venison Sauerbraten's ingredients land in the right aisle and buy sensible packages. */
class SauerbratenTest {
    private fun item(q: Double, u: String, name: String) = ShopItem("$name|$u".lowercase(), name, u, q, Logic.aisle(name))
    private fun buy(size: String, vararg items: ShopItem) =
        Logic.suggestQty(Logic.needOf(items.toList()), Product(upc = "1", title = "x", size = size, price = 1.0))

    @Test fun gingersnapsAreNotProduce() = assertEquals(Logic.AISLES[5], Logic.aisle("Gingersnaps"))
    @Test fun venisonIsMeat() = assertEquals(Logic.AISLES[1], Logic.aisle("Venison chuck roast"))
    @Test fun wholeSpicesAreSeasonings() {
        assertEquals(Logic.AISLES[6], Logic.aisle("Bay leaves"))
        assertEquals(Logic.AISLES[6], Logic.aisle("Whole cloves"))
        assertEquals(Logic.AISLES[6], Logic.aisle("Black peppercorns"))
    }
    @Test fun shorteningIsBaking() = assertEquals(Logic.AISLES[5], Logic.aisle("Shortening"))

    @Test fun twelveGingersnapsAreOneBox() = assertEquals(1, buy("16 oz", item(12.0, "", "Gingersnaps")))
    @Test fun vinegarIsOneBottle() = assertEquals(1, buy("16 fl oz", item(1.5, "cup", "Red wine vinegar")))
    @Test fun gingersnapPriceIsABox() = assertEquals(4.29, Prices.packPrice("Gingersnaps")!!, 1e-9)
    @Test fun redWineVinegarPrice() = assertEquals(2.99, Prices.packPrice("Red wine vinegar")!!, 1e-9)
}
