package com.weeklymeals

import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max

data class ShopItem(
    val key: String,
    val name: String,
    val unit: String,
    val qty: Double,
    val aisle: String,
)

/** Pure logic: portion scaling, merging the shopping list, store sections, typing in recipes. */
object Logic {

    val AISLES = listOf(
        "🥬 Produce",
        "🥩 Meat & Seafood",
        "🧀 Dairy & Eggs",
        "🍞 Bakery",
        "🧊 Frozen",
        "🥫 Pantry",
        "🧂 Seasonings & Spices",
        "🛒 Extras",
    )

    /** Things you buy whole (cans, cloves, a bag...) round up to whole numbers. */
    private val COUNT_UNITS = setOf("", "can", "bag", "bunch", "clove", "slices", "jar", "pkg", "box")

    fun isFav(r: Recipe, st: UserState): Boolean =
        r.id !in st.hidden && r.id !in st.removed && (r.imported || r.id in st.favs)

    fun isDessert(r: Recipe): Boolean = "dessert" in r.tags

    /** Built-in meatless meals taken out of Browse (Nov 2026). Kept in the file so past weeks and favorites still open. */
    fun isRetired(r: Recipe): Boolean = "retired" in r.tags

    /** A meal typed onto a day without a recipe (see UserState.quick). Never shown in Browse or Favorites. */
    fun isQuick(r: Recipe): Boolean = "quick" in r.tags

    /** Servings to show a recipe at: ones you added and desserts (a loaf, a pan of bars) keep their own servings, the rest follow Cooking for. */
    fun servFor(r: Recipe, serv: Int): Int = if (r.imported || isDessert(r)) r.base else serv

    /** [servFor], twice over when the meal is made at double ([UserState.doubled]). */
    fun servFor(r: Recipe, serv: Int, double: Boolean): Int = servFor(r, serv) * (if (double) 2 else 1)

    /** What a recipe probably is, from its name: "dessert", "side" or "main". */
    fun guessKind(name: String): String {
        val n = name.lowercase()
        val mainWords = Regex("\\b(pot pie|shepherd|chicken|beef|pork|turkey|sausage|shrimp|salmon|crab|fish|meatloaf|lasagna|tacos?|casserole|pizza|burgers?)\\b")
        val sweet = Regex("\\b(cakes?|cupcakes?|cookies?|brownies?|blondies|pies?|cobbler|crisp|crumble|pudding|cheesecake|bars|fudge|tarts?|muffins?|" +
            "cinnamon rolls?|sweet bread|banana bread|pumpkin bread|ice cream|frosting|mousse|truffles?|jam|dessert|treats?|shortcake|custard|candy|caramel|sundae|parfait|donuts?|doughnuts?|scones?|macarons?)\\b")
        val side = Regex("\\b(salad|slaw|coleslaw|side|mashed|roasted (vegetables|veggies|potatoes|carrots|broccoli|brussels)|green beans|corn on the cob|rice pilaf|fries|biscuits|dinner rolls|garlic bread|cornbread|baked beans|mac and cheese|potato wedges|steamed)\\b")
        return when {
            sweet.containsMatchIn(n) && !mainWords.containsMatchIn(n) -> "dessert"
            side.containsMatchIn(n) && !mainWords.containsMatchIn(n) -> "side"
            else -> "main"
        }
    }

    /** Side sizes: half, normal or double. Sides are written for 4, so they scale as [sideServ] out of [SIDE_BASE]. */
    const val SIDE_HALF = 1
    const val SIDE_NORMAL = 2
    const val SIDE_DOUBLE = 4
    const val SIDE_BASE = 8
    fun sideServ(serv: Int, size: Int?): Int = serv * (size ?: SIDE_NORMAL)

    fun scale(i: Ingredient, serv: Int, base: Int): Ingredient {
        if (serv == base && i.q > 0) return i // not resized: keep the amount exactly as written
        var q = i.q * serv / base
        q = if (i.u in COUNT_UNITS) {
            max(1.0, ceil(q - 0.01))
        } else {
            max(0.25, Math.round(q * 4) / 4.0)
        }
        return i.copy(q = q)
    }

    /** Shopping-list key of a recipe ingredient (its name and unit). */
    fun shopKey(i: Ingredient): String = fixUnit(i).let { "${it.name}|${it.u}".lowercase() }

    /** One meal's amount for the shopping list: as the recipe page shows it for counted things, otherwise exact. */
    private fun shopAmount(i: Ingredient, serv: Int, base: Int): Ingredient =
        if (i.q > 0 && i.u in COUNT_UNITS) scale(i, serv, base) else exact(i, serv, base)

    /** An amount resized for [serv] servings without rounding (for adding up the shopping list). */
    fun exact(i: Ingredient, serv: Int, base: Int): Ingredient =
        if (serv == base || i.q <= 0 || base <= 0) i else i.copy(q = i.q * serv / base)

    /**
     * Recipes saved before these units were understood kept the unit in the name ("Stick butter",
     * "G pasta", "Heads garlic"): move it back to the unit.
     */
    fun fixUnit(i: Ingredient): Ingredient {
        if (i.u.isNotEmpty() || i.q <= 0) return i
        val words = i.name.trim().split(Regex("\\s+"))
        if (words.size < 2) return i
        val two = if (words.size > 2) unitMap["${words[0]} ${words[1]}".lowercase().trimEnd('.')] else null
        if (two != null) return i.copy(u = two, name = words.drop(2).joinToString(" ").replaceFirstChar { it.uppercase() })
        val one = unitMap[words[0].lowercase().trimEnd('.')]?.takeIf { it in NEW_UNITS } ?: return i
        return i.copy(u = one, name = words.drop(1).joinToString(" ").replaceFirstChar { it.uppercase() })
    }

    /** Units the recipe reader learned in Nov 2026 (older saved recipes have them in the name). */
    private val NEW_UNITS = setOf("stick", "head", "pint", "quart", "fl oz", "g", "kg", "ml", "l", "pinch")

    fun fmt(n: Double): String {
        val w = floor(n + 1e-9).toInt()
        // Thirds and eighths as written in a recipe ("⅓ cup", "⅛ tsp"); anything else to the nearest ¼.
        val exact = listOf(1 / 8.0 to "⅛", 1 / 3.0 to "⅓", 3 / 8.0 to "⅜", 5 / 8.0 to "⅝", 2 / 3.0 to "⅔", 7 / 8.0 to "⅞")
            .firstOrNull { Math.abs(n - w - it.first) < 0.01 }
        if (exact != null) return (if (w > 0) w.toString() else "") + exact.second
        val f = Math.round((n - w) * 4) / 4.0
        val frac = when (f) {
            0.25 -> "¼"
            0.5 -> "½"
            0.75 -> "¾"
            else -> ""
        }
        val whole = w + (if (f >= 1.0) 1 else 0)
        val s = (if (whole > 0) whole.toString() else "") + frac
        return s.ifEmpty { "0" }
    }

    fun ingText(i: Ingredient, serv: Int, base: Int): String {
        val s = scale(i, serv, base)
        return listOf(fmt(s.q), s.u, s.name).filter { it.isNotBlank() }.joinToString(" ")
    }

    /** An ingredient as one line you can edit ("1½ cup flour"); read back with [parseIngredient]. */
    fun ingLine(i: Ingredient): String =
        listOf(if (i.q > 0) fmt(i.q) else "", i.u, i.name).filter { it.isNotBlank() }.joinToString(" ")

    fun itemLabel(i: ShopItem): String =
        listOf(fmt(i.qty), i.unit, i.name).filter { it.isNotBlank() }.joinToString(" ")

    fun needText(i: ShopItem): String =
        listOf(fmt(i.qty), i.unit).filter { it.isNotBlank() }.joinToString(" ")

    // ---- Store sections ------------------------------------------------------

    private val seasonings = Regex("bay lea|peppercorn|whole cloves|masala|lemon pepper|paprika|coriander|cumin|turmeric|cayenne|cinnamon|oregano|seasoning|powder|pepper flakes|black pepper|kosher salt|dried|ground ginger")
    private val frozen = Regex("frozen|egg rolls|hash browns|pie crust|edamame|ice cream|whipped topping")
    private val deli = Regex("\\bham\\b|kielbasa|pepperoni|deli |smoked sausage")
    private val pantryFirst = Regex("gingersnap|broth|stock|soup|peanut butter|coconut|noodles|chips|breadcrumbs|panko|croutons|tuna|sun-dried|crushed|diced|pineapple|pickles|cornbread|sauce|dressing|pesto")
    private val produce = Regex("\\bkale\\b|eggplant|\\bpears?\\b|rosemary|fresh thyme|onion|garlic|bell pepper|jalape|chile|tomato|cucumber|lettuce|greens|spinach|broccoli|carrot|celery|potato|squash|zucchini|mushroom|avocado|lemon|lime|orange|apple|banana|berries|grapes|cilantro|basil|dill|parsley|ginger|asparagus|green beans|corn on the cob|cauliflower|bok choy|cabbage|coleslaw|sprouts|scallion|romaine|spring mix|salad mix|mesclun|arugula")
    private val meat = Regex("venison|chicken|beef|pork|sausage|chorizo|bacon|turkey|steak|salmon|shrimp|cod|fish|tenderloin")
    private val dairy = Regex("egg|milk|butter|cream|cheese|mozzarella|cheddar|parmesan|feta|goat|ricotta|yogurt|cotija|swiss")
    private val bakery = Regex("bread|baguette|buns|tortillas|pita|naan|rolls|flatbread|dough|wraps|hoagie")

    private val baking = Regex("\\b(flour|sugar|cocoa|chocolate chips|vanilla|baking|shortening|yeast|sprinkles|marshmallows|graham|condensed milk|evaporated milk|corn syrup|molasses|pectin|pudding mix|wafers|pie filling)\\b")

    fun aisle(name: String): String {
        val n = name.lowercase()
        return when {
            baking.containsMatchIn(n) -> AISLES[5]
            seasonings.containsMatchIn(n) -> AISLES[6]
            frozen.containsMatchIn(n) -> AISLES[4]
            deli.containsMatchIn(n) -> AISLES[1]
            pantryFirst.containsMatchIn(n) -> AISLES[5]
            produce.containsMatchIn(n) -> AISLES[0]
            meat.containsMatchIn(n) -> AISLES[1]
            dairy.containsMatchIn(n) -> AISLES[2]
            bakery.containsMatchIn(n) -> AISLES[3]
            else -> AISLES[5]
        }
    }

    // ---- Shopping list -------------------------------------------------------

    fun shopList(
        week: List<Int>,
        sides: Map<Int, String>,
        recipes: Map<Int, Recipe>,
        sideMap: Map<String, Side>,
        serv: Int,
        sideSize: Map<Int, Int> = emptyMap(),
        doubled: Set<Int> = emptySet(),
    ): List<ShopItem> {
        val merged = LinkedHashMap<String, ShopItem>()
        for (id in week) {
            val r = recipes[id] ?: continue
            val sideIngredients = sides[id]?.let { sideMap[it] }?.ingredients ?: emptyList()
            // Same amounts as the recipe page: whole pieces (½ pepper -> 1) are rounded up per meal,
            // so two meals that each say "1 red bell pepper" buy 2 (Archie's choice, Dec 2026).
            // Cups, pounds and the like stay exact and are rounded once when packages are worked out.
            val all = r.ingredients.map { shopAmount(fixUnit(it), servFor(r, serv, id in doubled), r.base) } +
                sideIngredients.map { shopAmount(fixUnit(it), sideServ(serv, sideSize[id]), SIDE_BASE) }
            for (i in all) {
                val key = "${i.name}|${i.u}".lowercase() // same as [shopKey]
                val cur = merged[key]
                merged[key] = if (cur == null) {
                    ShopItem(key, i.name, i.u, i.q, aisle(i.name))
                } else {
                    cur.copy(qty = cur.qty + i.q)
                }
            }
        }
        return merged.values.sortedWith(
            compareBy<ShopItem>({ AISLES.indexOf(it.aisle) }, { it.name.lowercase() })
        )
    }

    // ---- Typing in your own recipe ------------------------------------------

    private val unitMap = mapOf(
        "cup" to "cup", "cups" to "cup", "c" to "cup",
        "tbsp" to "tbsp", "tablespoon" to "tbsp", "tablespoons" to "tbsp",
        "tsp" to "tsp", "teaspoon" to "tsp", "teaspoons" to "tsp",
        "lb" to "lb", "lbs" to "lb", "pound" to "lb", "pounds" to "lb",
        "oz" to "oz", "ounce" to "oz", "ounces" to "oz",
        "can" to "can", "cans" to "can",
        "clove" to "clove", "cloves" to "clove",
        "slice" to "slices", "slices" to "slices",
        "bunch" to "bunch",
        "jar" to "jar", "jars" to "jar",
        "pkg" to "pkg", "package" to "pkg", "packages" to "pkg",
        "box" to "box", "bag" to "bag", "bags" to "bag",
        "tbs" to "tbsp", "tbsps" to "tbsp", "tsps" to "tsp", "cloves," to "clove",
        "stick" to "stick", "sticks" to "stick",
        "head" to "head", "heads" to "head", "bulb" to "head", "bulbs" to "head",
        "pint" to "pint", "pints" to "pint", "pt" to "pint",
        "quart" to "quart", "quarts" to "quart", "qt" to "quart",
        "fl oz" to "fl oz", "fl. oz" to "fl oz", "fluid ounce" to "fl oz", "fluid ounces" to "fl oz",
        "g" to "g", "gram" to "g", "grams" to "g", "kg" to "kg", "kilogram" to "kg", "kilograms" to "kg",
        "ml" to "ml", "milliliter" to "ml", "milliliters" to "ml", "millilitre" to "ml", "millilitres" to "ml",
        "l" to "l", "liter" to "l", "liters" to "l", "litre" to "l", "litres" to "l",
        "pinch" to "pinch", "pinches" to "pinch", "dash" to "pinch", "dashes" to "pinch",
    )

    private fun num(t: String): Double? {
        val d = t.toDoubleOrNull()
        if (d != null) return d
        if ('/' in t) {
            val p = t.split("/")
            if (p.size == 2) {
                val a = p[0].toDoubleOrNull()
                val b = p[1].toDoubleOrNull()
                if (a != null && b != null && b != 0.0) return a / b
            }
        }
        val frac = mapOf('¼' to 0.25, '½' to 0.5, '¾' to 0.75, '⅓' to 1.0 / 3, '⅔' to 2.0 / 3, '⅛' to 0.125)
        t.lastOrNull()?.let { frac[it] }?.let { f ->
            val whole = t.dropLast(1)
            if (whole.isEmpty()) return f
            whole.toDoubleOrNull()?.let { return it + f } // "1½"
        }
        return null
    }

    /** "Juice of 2 lemons", "zest and juice of 1 lime": you buy the fruit. */
    private val juiceOf = Regex("^(?:zest and |the )?juice (?:and zest )?of (\\S+) (lemons?|limes?|oranges?)\\b", RegexOption.IGNORE_CASE)

    /** "1 1/2 cup flour" -> 1.5 cup Flour. "3 eggs" -> 3 Eggs. "salt" -> Salt. */
    fun parseIngredient(line: String): Ingredient? {
        // "5 (13.75 ounce) cans broth" -> "5 cans broth"; "1 ½ cups" and "1½ cups" both work.
        val cleaned = line.replace(Regex("\\(.*?\\)"), " ").replace(Regex("^[-•*▢☐\\s]+"), "")
        juiceOf.find(cleaned.trim())?.let { m ->
            val n = num(m.groupValues[1]) ?: if (m.groupValues[1].lowercase() in setOf("a", "one")) 1.0 else null
            if (n != null) return Ingredient(n, "", m.groupValues[2].replaceFirstChar { it.uppercase() })
        }
        val t = cleaned.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }.toMutableList()
        if (t.isEmpty()) return null
        var q = 0.0
        var u = ""
        val first = num(t[0])
        if (first != null) {
            q = first
            t.removeAt(0)
            if (t.isNotEmpty()) {
                val f = num(t[0])
                if (f != null && f < 1.0) {
                    q += f
                    t.removeAt(0)
                }
            }
        }
        if (q > 0 && t.size > 2) {
            // Two-word units: "fl oz", "fluid ounces".
            val mapped = unitMap["${t[0]} ${t[1]}".lowercase().trimEnd('.')]
            if (mapped != null) {
                u = mapped
                t.removeAt(0)
                t.removeAt(0)
            }
        }
        if (u.isEmpty() && q > 0 && t.size > 1) {
            val mapped = unitMap[t[0].lowercase().trimEnd('.')]
            if (mapped != null) {
                u = mapped
                t.removeAt(0)
            }
        }
        if (t.isEmpty()) return null
        val name = t.joinToString(" ").replaceFirstChar { it.uppercase() }
        return Ingredient(q, u, name)
    }

    // ---- What to search for at the store ------------------------------------

    /** Recipe ingredients you get from buying something else (lemon zest -> lemons). */
    private val buyAs = mapOf(
        "lemon zest" to "lemons", "lemon" to "lemons",
        "lime zest" to "limes", "lime" to "limes",
        "orange zest" to "oranges", "orange" to "oranges",
        // Juice is its own item (the bottle), not the fruit.
        "fresh lemon juice" to "lemon juice", "fresh lime juice" to "lime juice", "fresh orange juice" to "orange juice",
        "cooked rice" to "long grain white rice", "cooked chicken" to "rotisserie chicken",
        "egg" to "eggs", "large egg" to "eggs", "large eggs" to "eggs",
        // An egg white or yolk is bought as a whole egg (2 egg whites = 2 eggs).
        "egg white" to "eggs", "egg whites" to "eggs", "egg yolk" to "eggs", "egg yolks" to "eggs",
        "large egg white" to "eggs", "large egg whites" to "eggs", "large egg yolk" to "eggs", "large egg yolks" to "eggs",
        "celery stalks" to "celery", "celery rib" to "celery", "celery ribs" to "celery",
        "scallion" to "green onions", "scallions" to "green onions",
        "garlic" to "garlic bulb",
        // However a recipe words it, garlic cloves are the same thing to buy (or have).
        "garlic clove" to "garlic bulb", "garlic cloves" to "garlic bulb",
        "clove garlic" to "garlic bulb", "cloves garlic" to "garlic bulb",
        "clove of garlic" to "garlic bulb", "cloves of garlic" to "garlic bulb",
        // Cooking oils are one item: any of them covers the others (bought and kept as olive oil).
        "vegetable oil" to "olive oil", "avocado oil" to "olive oil",
        "extra-virgin olive oil" to "olive oil", "extra virgin olive oil" to "olive oil",
        "light olive oil" to "olive oil", "evoo" to "olive oil",
        // Salt is one item: kosher or sea salt in a recipe is covered by the salt you have.
        "kosher salt" to "salt", "sea salt" to "salt", "table salt" to "salt", "coarse salt" to "salt",
        "fine sea salt" to "salt", "coarse kosher salt" to "salt", "flaky sea salt" to "salt",
        "fresh ginger" to "ginger root",
        "tomato" to "tomatoes", "large tomato" to "tomatoes",
        "bell pepper" to "bell peppers",
        "jalapeño" to "jalapeno peppers",
        "fresno chile" to "fresno chili peppers",
        "avocado" to "avocados",
        "cucumber" to "cucumbers",
        "onion" to "yellow onions", "yellow onion" to "yellow onions",
        "small yellow onion" to "yellow onions", "red onion" to "red onions",
        // Salad greens are a bag of fresh lettuce mix, not canned Southern-style (collard) greens.
        "mixed greens" to "spring mix", "mixed salad greens" to "spring mix", "salad greens" to "spring mix",
        "spring greens" to "spring mix", "baby greens" to "spring mix", "mesclun" to "spring mix",
        // Same thing to buy, worded differently by different recipes: one item, one package.
        // Wraps are flour tortillas (one bag covers wraps and burritos alike).
        "tortilla wraps" to "flour tortillas", "tortilla wrap" to "flour tortillas", "wraps" to "flour tortillas",
        "flour tortilla" to "flour tortillas", "flour tortilla wraps" to "flour tortillas",
        "large flour tortillas" to "flour tortillas", "burrito tortillas" to "flour tortillas",
        "burrito size tortillas" to "flour tortillas", "burrito-size tortillas" to "flour tortillas",
        "corn tortilla" to "corn tortillas",
        "boneless skinless chicken breast" to "chicken breast", "boneless skinless chicken breasts" to "chicken breast",
        "chicken breasts" to "chicken breast",
        "boneless skinless chicken thighs" to "chicken thigh", "boneless skinless chicken thigh" to "chicken thigh",
        "chicken thighs" to "chicken thigh",
        "boneless pork chops" to "pork chops", "pork chop" to "pork chops",
        "beef chuck" to "beef chuck roast", "chuck roast" to "beef chuck roast",
        "beef sirloin" to "sirloin steak",
        "mild italian sausage" to "italian sausage",
        "salmon fillet" to "salmon fillets",
        "mozzarella cheese" to "mozzarella", "shredded mozzarella" to "mozzarella", "shredded mozzarella cheese" to "mozzarella",
        "russet potato" to "potatoes", "russet potatoes" to "potatoes",
        "cheddar cheese" to "cheddar", "shredded cheddar" to "cheddar", "shredded cheddar cheese" to "cheddar",
        "plain greek yogurt" to "greek yogurt",
        "goat cheese log" to "goat cheese",
        "long-grain rice" to "long grain white rice", "long-grain white rice" to "long grain white rice",
        "long grain rice" to "long grain white rice", "white rice" to "long grain white rice",
        "penne pasta" to "penne", "shell pasta" to "pasta shells",
        "flour" to "all-purpose flour", "all purpose flour" to "all-purpose flour",
        "low-sodium chicken broth" to "chicken broth", "low-sodium vegetable broth" to "vegetable broth",
        "basil pesto" to "pesto",
        "refrigerated pie crust" to "pie crust",
        "oil-packed sun-dried tomatoes" to "sun-dried tomatoes", "sun-dried tomatoes in olive oil" to "sun-dried tomatoes",
        "sun-dried tomatoes in oil" to "sun-dried tomatoes",
        "crushed red pepper flakes" to "red pepper flakes", "crushed red pepper" to "red pepper flakes",
        // Fresh herbs and leaves: a bunch of basil is fresh basil; spinach by the cup is a bag of baby spinach.
        "basil" to "fresh basil", "fresh cilantro" to "cilantro",
        "spinach" to "baby spinach", "fresh spinach" to "baby spinach",
        // Plain spice names are the ground/dried jar.
        "cumin" to "ground cumin", "cinnamon" to "ground cinnamon", "oregano" to "dried oregano",
    )

    /** Product words that mean it isn't the fresh thing (canned collards for "mixed greens"). */
    private val notFreshWords = Regex(
        "\\b(canned|seasoned|southern style|cooked|soup|frozen|pickled|juice|chips|sauce|dried|dehydrated)\\b",
        RegexOption.IGNORE_CASE,
    )

    private fun notFresh(p: Product): Boolean =
        notFreshWords.containsMatchIn(p.title) ||
            (p.categories.isNotEmpty() && p.categories.none { it.contains("produce", true) } &&
                p.categories.any { it.contains("canned", true) || it.contains("frozen", true) })

    /** For produce, fresh products first: canned, cooked or frozen ones go to the end of the list. */
    fun freshFirst(options: List<Product>, aisle: String): List<Product> =
        if (aisle != AISLES[0]) options else options.sortedBy { notFresh(it) }

    /** Words describing how it's prepped or its size, not what to buy. */
    private val prepWords = Regex(
        "\\b(zest|zested|juiced|chopped|minced|sliced|grated|peeled|cooked|" +
            "drained|rinsed|softened|melted|large|small|medium|for serving|to taste)\\b",
        RegexOption.IGNORE_CASE,
    )

    /** Turns a recipe ingredient name into what to look for at King Soopers. */
    private val termMemo = HashMap<String, String>()

    /** Store search term for an ingredient name (remembered; it runs for every tile). */
    /** An extra's name without its row number ("Kool-Aid #2" -> "Kool-Aid"). */
    fun baseExtra(name: String): String = name.replace(Regex("\\s+#\\d+$"), "")

    /**
     * How a recipe counts a piece isn't a different thing to buy: "stalk of celery", "2 ribs celery",
     * "celery stalks" and "celery" are all celery. Same for heads, sprigs, bunches, sticks, pinches...
     */
    private val pieceOf = Regex(
        "^(stalks?|ribs?|sticks?|heads?|sprigs?|bunch(es)?|cloves?|pieces?|knobs?|leaf|leaves|pinch(es)?|" +
            "dash(es)?|splash(es)?|handfuls?|cans?|jars?|bags?|box(es)?|packages?|slices?|sheets?|loaf|loaves|" +
            "bottles?|cartons?|containers?|blocks?|wedges?)\\s+of\\s+",
    )
    /** Without "of", only words that can't start a product name ("rib eye", "stick butter" stay). */
    private val piecePrefix = Regex("^(stalks?|sprigs?|heads?|bunch(es)?)\\s+")
    private val pieceSuffix = Regex("\\s+(stalks?|sprigs?|heads?|bunch(es)?)$")

    private fun stripPieceWords(n: String): String {
        val out = n.replace(pieceOf, "").replace(piecePrefix, "")
            .replace(pieceSuffix, "")
            .trim()
        return out.ifEmpty { n }
    }

    /** "Lean", "extra-lean", "93% lean" or "80/20" in front of ground meat: the same ground beef. */
    private val leanGround = Regex("^(?:(?:extra[- ]?)?lean|\\d+\\s*%\\s*(?:lean)?|\\d+/\\d+)\\s+(?=ground )")

    fun searchTerm(name: String): String = termMemo.getOrPut(name) { searchTermOf(name) }

    /** [buyAs] for a name, also tried in the singular ("onions" is "onion": yellow onions). */
    private fun synonym(n: String): String? = buyAs[n] ?: singular(n)?.let { buyAs[it] }

    private fun singular(n: String): String? = when {
        n.endsWith("oes") -> n.dropLast(2)          // tomatoes, potatoes
        n.endsWith("ies") -> n.dropLast(3) + "y"
        n.endsWith("s") && !n.endsWith("ss") -> n.dropLast(1)
        else -> null
    }

    private fun searchTermOf(name: String): String {
        var n = name.lowercase()
            .replace(Regex("\\(.*?\\)"), " ")   // "(drained)"
            .substringBefore(",")                // "lemon, zested"
            .trim()
        if (" or " in n) {                       // "cotija or feta cheese" -> "cotija cheese"
            val first = n.substringBefore(" or ").trim()
            val rest = n.substringAfter(" or ").trim().split(" ")
            n = if (first.contains(" ") || rest.size == 1) first else "$first ${rest.drop(1).joinToString(" ")}"
        }
        n = stripPieceWords(n)
        n = n.replace(leanGround, "")           // "93% lean ground beef" -> "ground beef"
        synonym(n)?.let { return it }
        val stripped = n.replace(prepWords, " ").replace(Regex("\\s+"), " ").trim()
        synonym(stripped)?.let { return it }
        return stripped.ifEmpty { n }
    }

    // ---- How many packages to buy --------------------------------------------

    /**
     * How much the recipes call for: pounds (meat), whole pieces, and grams for anything measured
     * by volume or weight (cups, tbsp, fl oz, oz…), plus the typical weight of one piece.
     */
    data class Need(val lb: Double = 0.0, val count: Double = 0.0, val grams: Double = 0.0, val pieceLb: Double = 0.0,
        /** Measured by volume (cups, tbsp…): an "oz" package size then means fluid ounces. */
        val volume: Boolean = false,
        /** Number of cans when every line is counted in cans ("6 cans broth"). */
        val cans: Double = 0.0,
        /** Fresh produce: bought whole, so cups or pounds turn into pieces ([pieceLb] each). */
        val produce: Boolean = false,
    )

    /** Rough weight of one piece, for recipes that count meat or fish by the piece. */
    private val pieceLb = listOf(
        "pork tenderloin" to 1.25, "tenderloin" to 0.12, "thigh" to 0.3, "drumstick" to 0.25,
        "wing" to 0.12, "breast" to 0.5, "chop" to 0.45, "fillet" to 0.4, "steak" to 0.6,
        "sausage" to 0.25, "bratwurst" to 0.25,
    )

    fun needOf(items: List<ShopItem>): Need {
        var lb = 0.0
        var count = 0.0
        var grams = 0.0
        var piece = 0.0
        var volume = false
        val allCans = items.isNotEmpty() && items.all { it.unit == "can" }
        val produce = items.isNotEmpty() && items.all { aisle(it.name) == AISLES[0] }
        for (i in items) {
            if (i.unit in setOf("cup", "cups", "tbsp", "tsp", "fl oz", "ml", "l", "qt", "pt", "gal", "quart", "pint")) volume = true
            when (i.unit) {
                "lb" -> lb += i.qty
                "oz" -> lb += i.qty / 16.0
                "" -> if (produce && bunchSold.containsMatchIn(i.name.lowercase())) {
                    // 3 green onions are stalks from one bunch, not 3 bunches.
                    grams += Nutrition.grams(Ingredient(i.qty, "", i.name)) ?: 0.0
                } else {
                    val w = pieceLb.firstOrNull { i.name.lowercase().contains(it.first) }?.second
                    if (w != null) lb += i.qty * w else {
                        count += i.qty
                        if (piece <= 0) piece = buyPieceGrams(i.name) / 453.6
                    }
                }
                else -> grams += Nutrition.grams(Ingredient(i.qty, i.unit, i.name)) ?: 0.0
            }
            // Produce measured in cups or pounds still needs a piece weight to count whole ones.
            if (produce && piece <= 0) piece = buyPieceGrams(i.name) / 453.6
        }
        // Weights in lb/oz also count toward grams (for packages sized in oz or fl oz).
        return Need(lb, count, grams + lb * 453.6, piece, volume, if (allCans) items.sumOf { it.qty } else 0.0, produce)
    }

    /** Sold by the bunch: a count in a recipe is stalks or sprigs, not bunches. */
    private val bunchSold = Regex("\\b(green onions?|scallions?|cilantro|parsley|basil|mint|dill)\\b")

    /** Weight of one piece as you buy it: a garlic bulb (not a clove), a bunch of herbs, otherwise one medium piece. */
    private fun buyPieceGrams(name: String): Double {
        val n = name.lowercase()
        if (Regex("\\bgarlic\\b").containsMatchIn(n)) return 50.0
        if (bunchSold.containsMatchIn(n)) return Nutrition.grams(Ingredient(1.0, "bunch", n)) ?: 0.0
        return Nutrition.grams(Ingredient(1.0, "", n.replace(Regex("\\b(large|small|extra[- ]large|jumbo)\\b"), " ").trim())) ?: 0.0
    }

    private val sizeRx = Regex("(\\d+(?:\\.\\d+)?)\\s*(lbs?|oz|ct|count|pk|pack|each|ea)\\b")

    /** Package size from text like "1.5 lb", "16 oz", "3 ct": (amount, isWeightInLb), or null if unknown. */
    fun packAmount(size: String): Pair<Double, Boolean>? {
        val m = sizeRx.find(size.lowercase()) ?: return null
        val v = m.groupValues[1].toDoubleOrNull()?.takeIf { it > 0 } ?: return null
        return when (val u = m.groupValues[2]) {
            "oz" -> v / 16.0 to true
            else -> if (u.startsWith("lb")) v to true else v to false
        }
    }

    /**
     * Number of packages to add, using the product's size ("1.5 lb", "3 ct", "16 oz").
     * 4 chicken thighs (~1.2 lb) with a 1.5 lb pack -> 1. 3 lemons sold each -> 3.
     */
    fun suggestQty(need: Need, p: Product?): Int {
        if (p == null) return 1
        val size = p.size.lowercase()
        // A multipack ("6 ct / 12 fl oz"): work out single cans, then whole packs of them.
        val q = multiPack.find(size)?.let { m ->
            val n = m.groupValues[1].toDouble()
            if (n > 0) packages(need, m.groupValues[3]) / n else null
        } ?: packages(need, size)
        // Round up so you're never short; a sliver over (under 5%) doesn't add another package.
        return ceil(q - 0.05).toInt().coerceIn(1, 20)
    }

    private val multiPack = Regex("(\\d+)\\s*(ct|count|pk|pack)\\s*/\\s*(\\d+(?:\\.\\d+)?\\s*(?:fl\\.?\\s*oz|oz|ml|l|g)\\b)")

    /** Packages of [size] that cover [need], before rounding. */
    private fun packages(need: Need, size: String): Double {
        val parsed = Pantry.parseSize(size)
        val v = parsed?.first?.takeIf { it > 0 }
        val unit = parsed?.second.orEmpty()
        val counted = unit == "ct" || unit == "count"
        // Loose produce: priced per pound ("1 lb") or "1 ct", but you order it one at a time.
        val each = Regex("\\b(each|ea|bunch)\\b").containsMatchIn(size) ||
            (unit.startsWith("lb") && (v ?: 0.0) <= 1.0) || (counted && v == 1.0)
        val packG = if (unit == "oz" && need.volume && v != null) v * 29.57 else Prices.productGrams(size)
        // Produce in cups or pounds as whole pieces: 3 cups diced onion = 2 onions.
        val pieceG = need.pieceLb * 453.6
        // Only for real whole pieces (an onion, a bunch); mushrooms or cherry tomatoes go by weight.
        val pieces = if (need.produce && pieceG >= 40) need.count + need.grams / pieceG else 0.0
        return when {
            pieces > 0 && each -> pieces
            pieces > 0 && v != null && counted -> pieces / v
            need.count > 0 && each ->
                need.count + if (need.pieceLb > 0) (need.grams - need.lb * 453.6).coerceAtLeast(0.0) / (need.pieceLb * 453.6) else 0.0
            need.count > 0 && v != null && counted -> need.count / v
            // A bag by weight (3 lb onions): how many bags hold that many pieces.
            need.count > 0 && v != null && unit.startsWith("lb") && need.pieceLb > 0 -> (need.count * need.pieceLb + need.grams / 453.6) / v
            need.lb > 0 && v != null && unit.startsWith("lb") -> need.lb / v
            // Whole produce against a package sized by weight (2 red bell peppers sold as "8 oz" each,
            // 4 onions in a 1 lb bag): weigh the pieces, or any number of them came out as 1 package.
            // A package that holds about one piece is that piece sold by weight (a hothouse pepper
            // listed as "4 oz"), and one lighter than a piece is cut up (6 oz cubed squash): one per piece.
            need.count > 0 && pieces > 0 && packG != null && packG > 0 && !counted ->
                if (packG >= pieceG * 1.5) pieces * pieceG / packG else pieces
            // Cans in the recipe, cans at the store: one for one (6 cans broth -> 6, not by weight).
            need.cans > 0 && packG != null && packG <= 850 -> need.cans
            // Volume or weight against the package size: 36 fl oz of broth in 12 oz cans -> 3.
            need.grams > 0 && packG != null && packG > 0 -> need.grams / packG
            need.count > 0 && v == null -> need.count
            else -> 1.0
        }
    }

    // ---- Cooking times -------------------------------------------------------

    /** A time found in a step, e.g. "4-5 min per side" -> 5 minutes, per side. */
    data class StepTime(val minutes: Int, val perSide: Boolean)

    private val timeRx = Regex(
        "(\\d+)(?:\\s*(?:-|–|to)\\s*(\\d+))?\\s*(minutes|minute|mins|min|hours|hour|hrs|hr)\\b(\\s+(?:per|each) side)?",
        RegexOption.IGNORE_CASE,
    )

    fun stepTimes(step: String): List<StepTime> = timeRx.findAll(step).mapNotNull { m ->
        val n = (m.groupValues[2].ifEmpty { m.groupValues[1] }).toIntOrNull() ?: return@mapNotNull null
        val mins = if (m.groupValues[3].lowercase().startsWith("h")) n * 60 else n
        if (mins <= 0) null else StepTime(mins, m.groupValues[4].isNotEmpty())
    }.toList()

    /** Rough total time: prep (based on ingredient count) plus every timed step. */
    fun cookMinutes(r: Recipe): Int {
        val prep = 8 + r.ingredients.size
        val cook = r.steps.sumOf { s ->
            val t = stepTimes(s)
            if (t.isEmpty()) 3 else t.sumOf { if (it.perSide) it.minutes * 2 else it.minutes }
        }
        return ((prep + cook + 4) / 5) * 5
    }

    fun fmtMinutes(m: Int): String = when {
        m < 60 -> "$m min"
        m % 60 == 0 -> "${m / 60} hr"
        else -> "${m / 60} hr ${m % 60} min"
    }

    fun fmtShort(m: Int): String = when {
        m < 60 -> "${m}m"
        m % 60 == 0 -> "${m / 60}h"
        else -> "${m / 60}h ${m % 60}m"
    }

    // ---- Day-by-day week ------------------------------------------------------

    val DAY_SHORT = listOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun")
    val DAY_LONG = listOf("Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday", "Sunday")

    /** Seven day slots (Mon..Sun) plus any meals that don't fit. */
    data class DayPlan(val slots: List<Int?>, val extras: List<Int>, val desserts: Map<Int, Int> = emptyMap()) {
        fun dayOf(id: Int): Int? = slots.indexOf(id).takeIf { it >= 0 } ?: desserts[id]
        /** Every placed meal -> its day. */
        fun asMap(): Map<Int, Int> = slots.withIndex().mapNotNull { (d, id) -> id?.let { it to d } }.toMap()
    }

    /** Meals keep their chosen day; meals without one fill the first empty days in order. */
    /** The 7 days (0 = Mon .. 6 = Sun) in your week's order, starting on [start]. */
    fun dayOrder(start: Int): List<Int> = (0..6).map { (start + it) % 7 }

    /** Where a day falls in your week (0 = first day). */
    fun dayRank(day: Int, start: Int): Int = (day - start + 7) % 7

    /** This week's dinners by day (desserts ride along on their days without taking a dinner spot). */
    fun dayPlan(st: UserState): DayPlan = dayPlan(st.mains, st.days, st.weekStart).copy(desserts = st.dessertDays)

    fun dayPlan(week: List<Int>, days: Map<Int, Int>, start: Int = 0): DayPlan {
        val slots = arrayOfNulls<Int>(7)
        val rest = mutableListOf<Int>()
        for (id in week) {
            val d = days[id]
            if (d != null && d in 0..6 && slots[d] == null) slots[d] = id else rest += id
        }
        val extras = mutableListOf<Int>()
        // New meals fill the first empty day, starting from the day your week starts.
        val order = dayOrder(start)
        for (id in rest) {
            val free = order.firstOrNull { slots[it] == null }
            if (free != null) slots[free] = id else extras += id
        }
        return DayPlan(slots.toList(), extras)
    }

    /** Today as 0 (Mon) .. 6 (Sun). */
    fun todayIndex(): Int = (java.util.Calendar.getInstance().get(java.util.Calendar.DAY_OF_WEEK) + 5) % 7

    // ---- Badges --------------------------------------------------------------

    private val BADGES = linkedMapOf(
        "crockpot" to "Crock-Pot",
        "instantpot" to "Instant Pot",
        "airfryer" to "Air fryer",
        "sheetpan" to "Sheet pan",
        "grill" to "Grill",
        "onepan" to "One pan",
        "breadmaker" to "Bread maker",
        "oven" to "Oven",
        "stovetop" to "Stovetop",
        "nobake" to "No bake",
        "budget" to "Budget",
    )

    /** Badge labels for a recipe, cooking method first, then Budget. */
    /** Cooking-method badges, then 💲 Budget when [budget] (it depends on prices and what you have). */
    /** Tile badges as (filter key, icon), most useful first: cooking methods, then Budget. */
    fun badgeKeys(r: Recipe, budget: Boolean = false): List<Pair<String, String>> =
        BADGES.filterKeys { it != "budget" && it in r.tags }.map { (k, v) -> k to v } +
            if (budget) listOf("budget" to "Budget") else emptyList()

    fun badges(r: Recipe, budget: Boolean = false): List<String> =
        BADGES.filterKeys { it != "budget" && it in r.tags }.values.toList() + if (budget) listOf("Budget") else emptyList()

    fun productLabel(p: Product): String = buildString {
        append(p.title)
        if (p.size.isNotBlank()) append(" · ").append(p.size)
        if (p.price != null) append(" · \$").append(String.format("%.2f", p.price))
        if (p.lowStock) append(" · ⚠️ Low stock")
    }
}
