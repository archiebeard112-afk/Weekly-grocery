package com.weeklymeals

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.serialization.json.Json
import java.util.UUID

/** The King Soopers product choice for one shopping-list item. */
data class CartLine(
    /** What gets searched at the store, e.g. "lemons" (also used to remember your pick). */
    val term: String,
    /** The search currently shown (starts as [term]; you can type your own). */
    val search: String = term,
    val searching: Boolean = false,
    /** A short heads-up, e.g. your usual product is out of stock. */
    val note: String? = null,
    /** Total amount needed when looked up, used to work out how many packages to add. */
    val needAmount: Logic.Need = Logic.Need(),
    val options: List<Product>,
    val selected: Int = 0,
    val quantity: Int = 1,
    /** The list's amount ([ShopGroup.need]) this line was worked out for; when it changes, the quantity is redone. */
    val needText: String = "",
) {
    val product: Product? get() = options.getOrNull(selected)
}

/** One line on the Shop tab: everything bought as the same thing (Lemons + Lemon zest). */
data class ShopGroup(
    val term: String,
    val items: List<ShopItem>,
    val aisle: String,
    /** Which meals (or Snacks / Usual items / Added) need it. */
    val sources: List<String>,
) {
    /** "7 slices" rather than "3 slices, 4 slices": amounts in the same unit are added up. */
    val need: String get() = items.groupBy { it.unit.lowercase().removeSuffix("s") }.values
        .joinToString(", ") { same ->
            val total = same.sumOf { it.qty }
            // "slice" + "slices" -> the plural one; "1 cup" + "1 cup" -> "2 cups".
            var unit = same.map { it.unit }.maxBy { it.length }
            if (total > 1 && unit in PLURALS) unit += if (unit.endsWith("ch") || unit.endsWith("x")) "es" else "s"
            Logic.needText(same.first().copy(qty = total, unit = unit)).ifBlank { "1" }
        }

    private companion object {
        val PLURALS = setOf("cup", "can", "clove", "slice", "bunch", "bag", "jar", "box", "head", "stalk", "sprig", "package", "pinch")
    }
}

/** The Shop section for everything that isn't from a recipe. */
const val EXTRAS = "🛒 Extras"

class MealsViewModel(app: Application) : AndroidViewModel(app) {
    private val store = Store(app)
    private val api = KrogerApi()
    private val json = Json { ignoreUnknownKeys = true }

    val bundle: RecipeBundle = app.assets.open("recipes.json").bufferedReader().use {
        json.decodeFromString(RecipeBundle.serializer(), it.readText())
    }
    private val baseSides: Map<String, Side> = bundle.sides.associateBy { it.key }

    val state: StateFlow<UserState> =
        store.flow.stateIn(viewModelScope, SharingStarted.Eagerly, UserState())

    private var sideCache: Pair<List<Any>, Map<String, Side>>? = null
    private var recipeSideCache: Pair<List<Any>, Map<String, Side>>? = null

    /** Every side's recipe, with your edits: built-in ones, then ones you added (online or typed in). */
    private fun sideRecipes(st: UserState): Map<String, Side> {
        val deps = listOf<Any>(st.customSides, st.sideEdits)
        recipeSideCache?.let { (d, v) -> if (d.indices.all { d[it] === deps[it] }) return v }
        val m = baseSides.mapValues { (k, v) -> st.sideEdits[k] ?: v } + st.customSides.associateBy { it.key }
        recipeSideCache = deps to m
        return m
    }

    /**
     * All sides as you'll shop and cook them: built-in ones, online sides you added ("web:…"), and
     * store-bought ones ("buy:<upc>"). A side you buy instead of making has no ingredients or steps
     * here (see [Side.buy]); [sideRecipe] still has its recipe.
     */
    val sideMap: Map<String, Side>
        get() {
            val st = state.value
            val deps = listOf<Any>(st.storeSides, st.customSides, st.sideEdits, st.sideBuy)
            sideCache?.let { (d, v) -> if (d.indices.all { d[it] === deps[it] }) return v }
            val m = sideRecipes(st).mapValues { (k, sd) -> st.sideBuy[k]?.let { boughtSide(sd, it) } ?: sd } +
                st.storeSides.values.flatten().associate { storeSideKey(it.upc) to storeSide(it) }
            sideCache = deps to m
            return m
        }

    /** A side's full recipe (with your edits), even when you buy it instead of making it. */
    fun sideRecipe(st: UserState, key: String): Side? = sideRecipes(st)[key] ?: sideMap[key]

    /** Buy this side at King Soopers instead of making it (every dish it goes with). */
    fun setSideBuy(key: String, p: Product) {
        val title = p.title.trim()
        if (title.isEmpty()) return
        val term = Logic.searchTerm(title)
        products.update { it + (term to CartLine(term = term, search = title, options = listOf(p), selected = 0, quantity = 1)) }
        edit { s ->
            s.copy(
                sideBuy = s.sideBuy + (key to StoreSide(p.upc, title)),
                kroger = s.kroger.copy(choices = s.kroger.choices + ("term:$term" to Choice(p.upc, title, title))),
            )
        }
        suggestions.value = emptyList()
        message.value = "You'll buy $title instead"
    }

    /** Back to making this side from its recipe. */
    fun makeSideInstead(key: String) = edit { it.copy(sideBuy = it.sideBuy - key) }

    fun isSideEdited(st: UserState, key: String) = key in st.sideEdits

    /** Saves your changes to a side. Built-in sides keep their original (Reset brings it back). */
    fun saveSideEdit(key: String, name: String, emoji: String, ingText: String, stepText: String): Boolean {
        val st = state.value
        val orig = sideRecipes(st)[key] ?: return false
        val ings = editedIngredients(ingText, orig.ingredients)
        val steps = parseSteps(stepText)
        if (name.isBlank() || ings.isEmpty() || steps.isEmpty()) return false
        val changed = orig.copy(label = "${emoji.ifBlank { "🍽️" }} ${name.trim()}", ingredients = ings, steps = steps)
        edit { s ->
            when {
                s.customSides.any { it.key == key } -> s.copy(customSides = s.customSides.map { if (it.key == key) changed else it })
                key in baseSides -> s.copy(sideEdits = if (changed == baseSides[key]) s.sideEdits - key else s.sideEdits + (key to changed))
                else -> s
            }
        }
        message.value = "Saved ${name.trim()}"
        return true
    }

    /** Puts a built-in side back the way it came. */
    fun resetSide(key: String) = edit { it.copy(sideEdits = it.sideEdits - key) }

    /** Recommended sides for a recipe: its usual sides, then ones you've used with it. */
    fun sideOptions(st: UserState, r: Recipe): List<Side> {
        val all = sideMap
        if (Logic.isQuick(r)) return usualSides(st).let { keys ->
            (keys + st.storeSides[r.id].orEmpty().map { storeSideKey(it.upc) }).distinct()
                .filter { it !in st.hiddenSides }.mapNotNull { all[it] }
        }
        val keys = r.sides + st.recipeSides[r.id].orEmpty() +
            st.storeSides[r.id].orEmpty().map { storeSideKey(it.upc) }
        val skip = st.hiddenSides + st.notForDish[r.id].orEmpty()
        return keys.distinct().filter { it !in skip }.mapNotNull { all[it] }
    }

    /**
     * The sides you use most (past weeks and this one), for a meal typed in without a recipe.
     * Before there's any history, your favorite sides.
     */
    fun usualSides(st: UserState): List<String> {
        val counts = (st.history.flatMap { it.sides.values } + st.sides.values)
            .filterNot { it.startsWith("buy:") }.groupingBy { it }.eachCount()
        val top = counts.entries.sortedByDescending { it.value }.map { it.key }.filter { it in sideMap }.take(6)
        return top.ifEmpty { favoriteSides(st).map { it.key }.take(6) }
    }

    /** Every side you can cook (built-in and online ones you've added), A to Z. */
    fun allSides(st: UserState): List<Side> =
        sideRecipes(st).values.filter { it.key !in st.hiddenSides }.sortedBy { it.label.substringAfter(" ").lowercase() }

    /** Adds the meal with this side (or changes its side), and remembers it for the recipe. */
    /** A meal that was just added to the week: the app jumps to Week and highlights it. */
    val justAdded = MutableStateFlow<Int?>(null)

    private fun markAdded(id: Int) {
        if (id !in state.value.week) justAdded.value = id
    }

    /** Puts [key] with meal [id] (null takes the side off), made at [size] (Logic.SIDE_HALF / NORMAL / DOUBLE). */
    fun chooseSide(id: Int, key: String?, size: Int = Logic.SIDE_NORMAL) = markAdded(id).let { edit { s00 ->
        val s0 = s00.copy(sideSize = if (key == null || size == Logic.SIDE_NORMAL) s00.sideSize - id else s00.sideSize + (id to size))
        val r = recipes(s0)[id]
        val s1 = if (key != null && key in s0.notForDish[id].orEmpty())
            s0.copy(notForDish = s0.notForDish + (id to (s0.notForDish[id].orEmpty() - key))) else s0
        val s = if (key != null && r != null && !Logic.isQuick(r) && key !in r.sides && !key.startsWith("buy:")) {
            val list = (s1.recipeSides[id].orEmpty() - key + key).takeLast(6)
            s1.copy(recipeSides = s1.recipeSides + (id to list))
        } else s1
        if (id in s.week) s.copy(sides = if (key == null) s.sides - id else s.sides + (id to key))
        else withMeal(s, id, key)
    } }

    fun isBuiltInSide(key: String) = key in baseSides

    /** Make meal [id] at double the amount (or back to normal). */
    fun setDouble(id: Int, double: Boolean) = edit {
        it.copy(doubled = if (double) it.doubled + id else it.doubled - id)
    }

    /** Half, normal or double the side for meal [id]. */
    fun setSideSize(id: Int, size: Int) = edit {
        it.copy(sideSize = if (size == Logic.SIDE_NORMAL) it.sideSize - id else it.sideSize + (id to size))
    }

    /** Calories per serving for a meal: the main, plus its side once it's in your week. */
    fun mealCalories(st: UserState, r: Recipe): Int? {
        val main = Nutrition.perServing(r) ?: return null
        val side = if (r.id in st.week) Nutrition.side(st.sides[r.id]?.let { sideMap[it] }) else null
        return main + (side ?: 0)
    }

    /** Takes a side off one dish's Recommended list (it stays under More sides). */
    fun removeSideFromDish(id: Int, key: String) = edit { s ->
        s.copy(
            notForDish = s.notForDish + (id to (s.notForDish[id].orEmpty() + key)),
            recipeSides = s.recipeSides + (id to (s.recipeSides[id].orEmpty() - key)),
            storeSides = if (key.startsWith("buy:")) s.storeSides + (id to s.storeSides[id].orEmpty().filterNot { storeSideKey(it.upc) == key }) else s.storeSides,
        )
    }

    /** Meals this week using [key] keep their spot but lose the side. */
    private fun dropFromWeek(s: UserState, key: String) = s.copy(sides = s.sides.filterValues { it != key })

    /** Hides a built-in side for every dish (Settings brings it back). */
    fun hideSide(key: String) = edit { s -> dropFromWeek(s, key).copy(hiddenSides = s.hiddenSides + key) }

    fun restoreSide(key: String) = edit { it.copy(hiddenSides = it.hiddenSides - key) }

    /** Deletes a side you added (online or store-bought) for good. */
    fun deleteSide(key: String) = edit { s0 ->
        val s = dropFromWeek(s0, key)
        s.copy(
            customSides = s.customSides.filterNot { it.key == key },
            favSides = s.favSides - key,
            sideBuy = s.sideBuy - key,
            storeSides = s.storeSides.mapValues { (_, l) -> l.filterNot { storeSideKey(it.upc) == key } },
            recipeSides = s.recipeSides.mapValues { (_, l) -> l - key },
        )
    }

    /** Saves an online recipe as a side dish (amounts set for 4, like built-in sides) and uses it. */
    fun saveWebSide(recipeId: Int, d: WebRecipeDetail) {
        if (d.ingredients.isEmpty() || d.steps.isEmpty()) {
            message.value = "This recipe is missing ingredients or steps"
            return
        }
        val key = "web:${d.id}"
        val side = Side(
            key, "${d.emoji} ${d.title}",
            d.ingredients.map { it.copy(q = it.q * 4.0 / d.servings) }, d.steps,
            rating = d.rating, ratingCount = d.ratingCount, countLabel = d.countLabel, reviews = d.reviews,
        )
        edit { s -> if (s.customSides.any { it.key == key }) s else s.copy(customSides = s.customSides + side) }
        chooseSide(recipeId, key)
        message.value = "Added ${d.title} as a side"
    }

    /** Saves an online recipe as one of your sides (shows in Favorites → Sides), without putting it on a meal. */
    fun saveWebSideOnly(d: WebRecipeDetail) {
        if (d.ingredients.isEmpty() || d.steps.isEmpty()) {
            message.value = "This recipe is missing ingredients or steps"
            return
        }
        val key = "web:${d.id}"
        val side = Side(
            key, "${d.emoji} ${d.title}",
            d.ingredients.map { it.copy(q = it.q * 4.0 / d.servings.coerceAtLeast(1)) }, d.steps,
            rating = d.rating, ratingCount = d.ratingCount, countLabel = d.countLabel, reviews = d.reviews,
        )
        edit { s -> if (s.customSides.any { it.key == key }) s else s.copy(customSides = s.customSides + side) }
        message.value = "Added ${d.title} to your sides"
    }

    /** What a side costs to make (for your servings), priced like a recipe written for 4. */
    fun sideCost(st: UserState, sd: Side): MealCost? =
        if (sd.ingredients.isEmpty()) null
        else mealCost(st, Recipe(id = -1 - Math.floorMod(sd.key.hashCode(), 1_000_000), name = sd.label, emoji = "", steps = sd.steps, ingredients = sd.ingredients))

    /** Sides in Favorites: the ones you added (always) and built-in ones you hearted. */
    fun favoriteSides(st: UserState): List<Side> =
        sideRecipes(st).values.filter { sd -> st.customSides.any { it.key == sd.key } || (sd.key in st.favSides && sd.key !in st.hiddenSides) }
            .sortedBy { it.label.substringAfter(" ").lowercase() }

    fun isFavSide(st: UserState, key: String) = key in st.favSides || st.customSides.any { it.key == key }

    fun addFavSide(key: String) = edit { it.copy(favSides = it.favSides + key) }

    /** Built-in sides just lose the heart; sides you added are deleted (like recipes you added). */
    fun removeFavSide(key: String) {
        if (isBuiltInSide(key)) edit { it.copy(favSides = it.favSides - key) } else deleteSide(key)
    }

    fun setFavKind(kind: String) = edit { it.copy(favKind = kind) }

    // Online search inside the "Pick a side" pop-up.
    val sideWeb = MutableStateFlow(WebSearch())
    private var sideJob: kotlinx.coroutines.Job? = null

    fun searchSideWeb(query: String) {
        val q = query.trim().lowercase()
        val st = state.value
        val source = RecipeSources.effective(st)
        sideJob?.cancel()
        if (q.length < 3 || source == RecipeSources.OFF ||
            (source == RecipeSources.SPOONACULAR && st.spoonKey.isBlank())
        ) {
            sideWeb.value = WebSearch(q, source)
            return
        }
        val cacheKey = "$source|$q"
        webCache[cacheKey]?.let { sideWeb.value = WebSearch(q, source, results = it); return }
        sideWeb.value = WebSearch(q, source, loading = true)
        sideJob = viewModelScope.launch {
            sideWeb.value = try {
                val found = RecipeSources.search(source, st.spoonKey, q)
                webCache[cacheKey] = found
                WebSearch(q, source, results = found)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                WebSearch(q, source, error = e.message ?: "Couldn't search online")
            }
        }
    }

    /** One-line messages shown as a snackbar (success or error). */
    val message = MutableStateFlow<String?>(null)
    val busy = MutableStateFlow(false)

    /** King Soopers products looked up for the Shop tab, by search term. */
    val products = MutableStateFlow<Map<String, CartLine>>(emptyMap())
    private var productsStore = ""
    /** The week [products] were looked up in (see [weekKey]); a new week looks everything up again. */
    private var productsWeek = ""
    /** Done once the saved Shop lookups (shop_cache.json) have been read back. */
    private val productsReady = kotlinx.coroutines.CompletableDeferred<Unit>()
    /** Picks to keep when Refresh prices looks everything up again. */
    private var refreshPicks: Map<String, Choice> = emptyMap()

    /** (done, total) while products are being looked up; null when idle. */
    val productsLoading = MutableStateFlow<Pair<Int, Int>?>(null)

    /** The item whose product list is open (search term), or null. */
    val picking = MutableStateFlow<String?>(null)

    /** The 10 recipes currently on the Browse tab. */
    val browse = MutableStateFlow<List<Int>>(emptyList())

    /** Browse shows only meals saving at least the sale threshold (Settings) when this is on. */
    val saleOnly = MutableStateFlow(false)

    /** Sets of 10 shown so far (newest last), so swiping right can go back. */
    private val browseSets = mutableListOf<List<Int>>()
    private var browseAt = -1

    /**
     * Ideas already shown since the deck was last reshuffled, kept on the phone so Browse doesn't
     * repeat a meal until you've seen every other one (even after closing the app).
     */
    private val seenPrefs = app.getSharedPreferences("browse_seen", android.content.Context.MODE_PRIVATE)
    private val browseSeen: MutableSet<Int> =
        seenPrefs.getString("ids", "").orEmpty().split(',').mapNotNull { it.toIntOrNull() }.toMutableSet()

    private fun saveSeen() = seenPrefs.edit().putString("ids", browseSeen.joinToString(",")).apply()

    init {
        refreshBrowse()
        // Read back this week's King Soopers lookups, then save them whenever they change.
        viewModelScope.launch {
            try {
                val st = store.flow.first()
                val saved = withContext(Dispatchers.IO) { ShopCacheFile.load(getApplication<Application>()) }
                if (saved.week == weekKey(st) && saved.store == st.kroger.store.id && saved.store.isNotEmpty()) {
                    products.update { now -> saved.lines.mapValues { it.value.line() } + now }
                    productsStore = saved.store
                    productsWeek = saved.week
                }
            } finally {
                productsReady.complete(Unit)
            }
            products.drop(1).collectLatest { m ->
                delay(800)
                val cache = ShopCache(productsWeek, productsStore, m.mapValues { it.value.saved() })
                withContext(Dispatchers.IO) { ShopCacheFile.save(getApplication<Application>(), cache) }
            }
        }
        // Keep the thaw reminder alarms in step with the week and the settings.
        viewModelScope.launch {
            store.flow.map { runCatching { thawPlan(it) }.getOrNull() }.distinctUntilChanged().collect { p ->
                if (p != null) Thaw.update(getApplication<Application>(), p)
            }
        }
        // Pantry items from before freshness tracking start their clock today.
        viewModelScope.launch {
            store.update { s ->
                // Spice jars say "Best if used by": spices with no date yet default to BIUB.
                fun spiceBiub(p: PantryItem) = p.shelf == "spices" && p.bestBy == 0L && p.dateKind == "best"
                if (s.pantry.none { it.addedAt == 0L || spiceBiub(it) }) s else {
                    val now = System.currentTimeMillis()
                    s.copy(pantry = s.pantry.map {
                        val a = if (it.addedAt == 0L) it.copy(addedAt = now) else it
                        if (spiceBiub(a)) a.copy(dateKind = "biub") else a
                    })
                }
            }
        }
        // One time: seed Quick add with what your receipts show you buy most.
        viewModelScope.launch {
            store.update { s ->
                if (s.receiptsSeeded) s else {
                    // Mountain Dew can't be delivered, so it's not suggested.
                    val bought = s.bought.filterKeys { !it.contains("mountain dew") }.toMutableMap()
                    Receipts.quickAdd.forEach { (name, weeks) ->
                        val term = Logic.searchTerm(name)
                        val old = bought[term]
                        bought[term] = Bought(old?.name ?: name, maxOf(old?.count ?: 0, weeks), maxOf(old?.last ?: 0L, Receipts.LATEST))
                    }
                    s.copy(receiptsSeeded = true, bought = bought)
                }
            }
        }
        // One time: 2% milk was removed from Quick add by accident; put it back with its receipt history.
        viewModelScope.launch {
            store.update { s ->
                if (s.milkRestored) s else {
                    val term = Logic.searchTerm("2% milk")
                    val weeks = Receipts.quickAdd.firstOrNull { it.first == "2% milk" }?.second ?: 1
                    s.copy(
                        milkRestored = true,
                        bought = if (term in s.bought) s.bought else s.bought + (term to Bought("2% milk", weeks, Receipts.LATEST)),
                    )
                }
            }
        }
        // One time: seed Quick add with the snacks and usual items picked before.
        viewModelScope.launch {
            store.update { s ->
                if (s.boughtSeeded) s else {
                    val now = System.currentTimeMillis()
                    val names = (s.lastSnacks + s.snacks + s.lastStaples + s.pickedStaples + s.lastExtraItems).distinctBy { it.lowercase() }
                    s.copy(
                        boughtSeeded = true,
                        bought = s.bought + names.associate { Logic.searchTerm(it) to Bought(it, 1, now) },
                    )
                }
            }
        }
    }

    private var recipeMemo: Triple<Pair<List<Recipe>, List<Recipe>>, Set<String>, Map<Int, Recipe>>? = null

    /**
     * All recipes (built-in and yours). Cuts you cook whole become "1 per person" so every
     * screen, the shopping list and cooking show e.g. "2 chicken breasts" when cooking for 2.
     */
    fun recipes(st: UserState = state.value): Map<Int, Recipe> {
        recipeMemo?.let { (c, w, m) -> if (c.first === st.custom && c.second === st.quick && w == st.wholeCuts) return m }
        val m = (bundle.recipes + st.custom).map { juiceOnly(wholeCuts(it, st.wholeCuts)) }.associateBy { it.id } +
            st.quick.associateBy { it.id }
        recipeMemo = Triple(st.custom to st.quick, st.wholeCuts, m)
        return m
    }

    /**
     * A recipe that lists whole limes or lemons but only uses their juice (no zest) needs juice:
     * "1 lime" becomes "2 tbsp lime juice (1 lime)", so a bottle in the fridge covers it.
     */
    private fun juiceOnly(r: Recipe): Recipe {
        val steps = r.steps.joinToString(" ").lowercase()
        var changed = false
        val ings = r.ingredients.map { i ->
            val term = Logic.searchTerm(i.name)
            val fruit = when (term) { "limes" -> "lime"; "lemons" -> "lemon"; else -> null }
            val n = i.name.lowercase()
            if (fruit != null && i.u in setOf("", "whole") && "$fruit juice" in steps && "zest" !in steps && "zest" !in n &&
                "wedge" !in n && "slice" !in n
            ) {
                changed = true
                val perFruit = if (fruit == "lime") 2.0 else 3.0 // tbsp of juice in one
                val count = Logic.fmt(i.q)
                Ingredient(i.q * perFruit, "tbsp", "$fruit juice ($count $fruit${if (i.q > 1) "s" else ""})")
            } else i
        }
        return if (changed) r.copy(ingredients = ings) else r
    }

    private fun wholeCuts(r: Recipe, cuts: Set<String>): Recipe {
        if (cuts.isEmpty()) return r
        var changed = false
        val ings = r.ingredients.map { i ->
            if (i.u in setOf("lb", "oz", "") && Packs.wholeCut(Logic.searchTerm(i.name), cuts) != null) {
                changed = true
                Ingredient(r.base.toDouble(), "", i.name) // scales to 1 per serving
            } else i
        }
        return if (changed) r.copy(ingredients = ings) else r
    }

    fun toggleWholeCut(cut: String) = edit { s ->
        s.copy(wholeCuts = if (cut in s.wholeCuts) s.wholeCuts - cut else s.wholeCuts + cut)
    }

    fun canGoBackBrowse(): Boolean = browseAt > 0

    /** A brand-new set (e.g. after turning Sale on or off), dropping any "forward" sets. */
    private fun newBrowseSet() {
        while (browseSets.size > browseAt + 1) browseSets.removeAt(browseSets.size - 1)
        refreshBrowse()
    }

    /** Next set of 10 (a new one, or forward again after going back). */
    fun refreshBrowse() {
        if (browseAt in 0 until browseSets.size - 1) {
            browseAt++
            browse.value = browseSets[browseAt]
            return
        }
        val set = pickTen()
        browseSets += set
        if (browseSets.size > 30) browseSets.removeAt(0)
        browseAt = browseSets.size - 1
        browse.value = set
    }

    /** Previous set of 10. */
    fun previousBrowse() {
        if (browseAt > 0) {
            browseAt--
            browse.value = browseSets[browseAt]
        }
    }

    /** Main protein, used to mix up each set of 10. */
    private fun protein(r: Recipe): String {
        val text = (r.name + " " + r.ingredients.joinToString(" ") { it.name }).lowercase()
        return listOf(
            "seafood" to listOf("shrimp", "salmon", "cod", "fish", "tilapia", "tuna", "clam"),
            "chicken" to listOf("chicken", "turkey"),
            "beef" to listOf("beef", "steak", "chuck", "sirloin"),
            "pork" to listOf("pork", "sausage", "bacon", "ham", "chorizo", "kielbasa"),
            "pasta" to listOf("pasta", "spaghetti", "penne", "linguine", "macaroni", "ziti", "noodle", "tortellini", "gnocchi"),
        ).firstOrNull { (_, words) -> words.any { text.contains(it) } }?.first ?: "veggie"
    }

    /**
     * Ten ideas, dealt like cards from a shuffled deck: no meal comes back until every other
     * meal has been shown once. Skips meals already planned or made in the last 3 weeks,
     * keeps any one protein to 4 per set, and leans toward sale and 👍 meals.
     */
    private fun pickTen(): List<Int> {
        val st = state.value
        val cache = salesCache(st)
        if (saleOnly.value) {
            val pool = recipes(st).values.filter { !Logic.isDessert(it) && !Logic.isRetired(it) && !Logic.isQuick(it) && it.id !in st.removed && st.ratings[it.id] != -1 && Sales.savings(it, st.servings, cache) >= st.saleMin }.map { it.id }
            if (pool.isEmpty()) message.value = "No meals save ${Sales.money(st.saleMin)} or more at your store today"
            return pool.shuffled().take(10)
        }
        val cutoff = System.currentTimeMillis() - 21L * 86_400_000L
        val recent = st.history.filter { it.date >= cutoff }.flatMap { it.recipes }.toSet()
        val lastShown = browseSets.lastOrNull().orEmpty().toSet()
        // 👎 meals never come up as ideas (you can still search for them).
        val all = bundle.recipes.filter {
            !it.imported && !Logic.isDessert(it) && !Logic.isRetired(it) && !Logic.isQuick(it) && it.id !in st.removed && st.ratings[it.id] != -1
        }
        var eligible = all.filter { it.id !in st.week && it.id !in recent }
        if (eligible.size < 10) eligible = all.filter { it.id !in st.week }
        // Start a fresh deck once fewer than 10 unseen meals are left (the set just shown still waits a turn).
        var unseen = eligible.filter { it.id !in browseSeen && it.id !in lastShown }
        if (unseen.size < 10) {
            browseSeen.clear()
            browseSeen += lastShown
            unseen = eligible.filter { it.id !in lastShown }.ifEmpty { eligible }
        }
        // A weighted shuffle: sale and 👍 meals tend to come up sooner, 😐 meals later.
        val deck = unseen.map { r ->
            var w = 1.0
            if (Sales.savings(r, st.servings, cache) >= st.saleMin) w *= 2.0
            when (st.ratings[r.id]) { 1 -> w *= 2.0; 2 -> w *= 0.4 }
            r to Math.pow(Math.random(), 1.0 / w)
        }.sortedByDescending { it.second }.map { it.first }
        val picked = mutableListOf<Recipe>()
        // Up to 3 meals that use up this week's leftovers go in first.
        deck.filter { usesLeftovers(st, it) }.take(3).forEach { picked += it }
        // Then deal in deck order, at most 4 of any one protein, so each set is a mix.
        for (r in deck) {
            if (picked.size >= 10) break
            if (r !in picked && picked.count { protein(it) == protein(r) } < 4) picked += r
        }
        for (r in deck) {
            if (picked.size >= 10) break
            if (r !in picked) picked += r
        }
        browseSeen += picked.map { it.id }
        saveSeen()
        return picked.map { it.id }.shuffled()
    }

    // ---- Sales -------------------------------------------------------------------

    /** (done, total) while sale prices are being checked; null when idle. */
    val salesProgress = MutableStateFlow<Pair<Int, Int>?>(null)

    /** Today's sale prices for your store (empty if stale or another store). */
    fun salesCache(st: UserState = state.value): SalesCache =
        st.sales.takeIf {
            it.day == Sales.today() && it.storeId == st.kroger.store.id && it.version == Sales.CACHE_VERSION
        }?.let { c ->
            // A "sale" on meat that still costs more per pound than what you usually buy isn't a deal: skip it.
            c.copy(options = c.options.mapValues { (term, list) -> list.filter { cheaperThanUsual(term, it) } }.filterValues { it.isNotEmpty() })
        } ?: SalesCache()

    /** Per-pound price from a price and a store size: packs over 1 lb are priced per pack, the rest per pound. */
    private fun perLbOf(price: Double, size: String?): Double {
        val lb = size?.let { Pantry.parseSize(it) }?.let { (n, u) ->
            when (u) { "lb", "lbs" -> n; "oz" -> n / 16; "kg" -> n * 2.2046; "g" -> n / 453.6; else -> null }
        }
        return if (lb != null && lb > 1.05) price / lb else price
    }

    private fun cheaperThanUsual(term: String, sale: SaleItem): Boolean {
        if (!Packs.weighed(term)) return true
        val usual = products.value[term]?.product
        val usualLb = usual?.let { p -> (p.promo ?: p.price)?.let { perLbOf(it, p.size) } } ?: Prices.perLb(term) ?: return true
        return perLbOf(sale.promo, sale.size) < usualLb - 0.005
    }

    /** One sale check at a time (the daily one in the background, or one you asked for). */
    private val salesLock = Mutex()
    /** Show the progress screen for a background check too (you asked for sale prices while it ran). */
    @Volatile private var watchSales = false
    @Volatile private var lastProgress: Pair<Int, Int>? = null

    private fun reportSales(p: Pair<Int, Int>, quiet: Boolean) {
        lastProgress = p
        if (!quiet || watchSales) salesProgress.value = p
    }

    private suspend fun fetchSales(terms: Collection<String>, quiet: Boolean = false) = salesLock.withLock {
        fetchSalesLocked(terms, quiet)
    }

    /**
     * Once a day, the first time the app opens: quietly loads today's sale prices for every recipe's
     * main ingredients and saves them for the rest of the day (Browse, recipe pages, On sale use them).
     */
    fun dailySales() {
        viewModelScope.launch {
            try {
                val st = store.flow.first()
                val k = st.kroger
                if (k.store.id.isEmpty() || k.clientId.isBlank()) return@launch
                val terms = recipes(st).values.flatMap { Sales.terms(it, st.servings) }.toSet()
                val cache = salesCache(st)
                if (terms.all { it in cache.checked }) return@launch
                // Wait until the saved settings have loaded into the app's state.
                state.first { it.kroger.store.id == k.store.id && it.kroger.clientId == k.clientId }
                fetchSales(terms, quiet = true)
            } catch (_: Exception) {
                // No internet: try again next time the app opens.
            }
        }
    }

    private suspend fun fetchSalesLocked(terms: Collection<String>, quiet: Boolean) {
        val st = state.value
        val k = st.kroger
        val cache = salesCache(st)
        val todo = terms.filter { it !in cache.checked }.distinct()
        if (todo.isEmpty()) return
        val token = api.clientToken(k.clientId, k.clientSecret)
        val found = ConcurrentHashMap<String, List<SaleItem>>()
        val done = AtomicInteger(0)
        reportSales(0 to todo.size, quiet)
        try {
            coroutineScope {
                val gate = Semaphore(4)
                todo.map { t ->
                    async {
                        gate.withPermit {
                            runCatching { api.searchProducts(token, k.store.id, t, limit = 15) }.getOrNull()
                                ?.let { Sales.saleOptions(t, it) }
                                ?.takeIf { it.isNotEmpty() }
                                ?.let { found[t] = it }
                            reportSales(done.incrementAndGet() to todo.size, quiet)
                        }
                    }
                }.awaitAll()
            }
            store.update { s ->
                val c = s.sales.takeIf {
                    it.day == Sales.today() && it.storeId == k.store.id && it.version == Sales.CACHE_VERSION
                } ?: SalesCache()
                s.copy(
                    sales = c.copy(
                        day = Sales.today(), storeId = k.store.id, version = Sales.CACHE_VERSION,
                        checked = c.checked + todo, options = c.options + found, items = emptyMap(),
                    ),
                )
            }
        } finally {
            lastProgress = null
            if (!quiet || watchSales) salesProgress.value = null
        }
    }

    /** Before a check you asked for: if the daily one is running, show its progress while you wait. */
    private fun watchRunning() {
        if (salesLock.isLocked) { watchSales = true; lastProgress?.let { salesProgress.value = it } }
    }

    private fun storeReady(): Boolean {
        val k = state.value.kroger
        if (k.store.id.isEmpty() || k.clientId.isBlank()) {
            message.value = "Pick your King Soopers store in Settings first"
            return false
        }
        return true
    }

    fun setSaleOnly(on: Boolean) {
        if (!on) {
            saleOnly.value = false
            newBrowseSet()
            return
        }
        if (!storeReady() || salesProgress.value != null) return
        watchRunning()
        viewModelScope.launch {
            try {
                val st = state.value
                fetchSales(recipes(st).values.flatMap { Sales.terms(it, st.servings) }.toSet())
                saleOnly.value = true
                newBrowseSet()
            } catch (e: Exception) {
                message.value = e.message ?: "Could not check sale prices"
            } finally {
                watchSales = false; salesProgress.value = null
            }
        }
    }

    /** Checks sale prices for just one recipe's main ingredients. */
    fun checkSales(r: Recipe) {
        if (!storeReady() || salesProgress.value != null) return
        watchRunning()
        viewModelScope.launch {
            try {
                fetchSales(Sales.terms(r, state.value.servings))
            } catch (e: Exception) {
                message.value = e.message ?: "Could not check sale prices"
            } finally {
                watchSales = false; salesProgress.value = null
            }
        }
    }

    // ---- App updates -----------------------------------------------------------

    val update = MutableStateFlow<UpdateState>(UpdateState.Idle)

    fun checkForUpdate() {
        if (update.value is UpdateState.Checking || update.value is UpdateState.Downloading) return
        update.value = UpdateState.Checking
        viewModelScope.launch {
            update.value = try {
                val r = Updater.latest()
                val mine = Updater.currentVersionCode(getApplication())
                if (r == null || r.versionCode <= mine) UpdateState.UpToDate else UpdateState.Available(r)
            } catch (e: Exception) {
                UpdateState.Error(e.message ?: "Could not check for updates")
            }
        }
    }

    /** A newer version found when the app opened: shows the update pop-up. */
    val autoUpdate = MutableStateFlow<AppRelease?>(null)
    private var lastAutoCheck = 0L

    /** Quietly looks for a newer version (when the app opens, or after 30+ minutes away). */
    fun autoCheck() {
        // Today's sale prices, once a day (does nothing if they're already saved for today).
        dailySales()
        val now = System.currentTimeMillis()
        if (now - lastAutoCheck < 30 * 60_000L) return
        if (update.value is UpdateState.Checking || update.value is UpdateState.Downloading) return
        lastAutoCheck = now
        viewModelScope.launch {
            try {
                val r = Updater.latest() ?: return@launch
                val mine = Updater.currentVersionCode(getApplication())
                if (r.versionCode > mine) {
                    update.value = UpdateState.Available(r)
                    if (r.versionCode != store.flow.first().skippedVersion) autoUpdate.value = r
                }
            } catch (_: Exception) {
                // No internet or GitHub unreachable: try again next time.
            }
        }
    }

    fun skipVersion(r: AppRelease) {
        autoUpdate.value = null
        edit { it.copy(skippedVersion = r.versionCode) }
    }

    fun downloadUpdate(r: AppRelease) {
        if (update.value is UpdateState.Downloading) return
        update.value = UpdateState.Downloading(0)
        viewModelScope.launch {
            update.value = try {
                val f = Updater.download(getApplication(), r) { pct -> update.value = UpdateState.Downloading(pct) }
                UpdateState.Ready(f)
            } catch (e: Exception) {
                UpdateState.Error(e.message ?: "Download failed")
            }
        }
    }

    // ---- Open the King Soopers cart ---------------------------------------------

    /** A recipe link shared to the app from the browser, waiting to be imported. */
    val sharedLink = MutableStateFlow<String?>(null)

        /** Set to true to ask the screen to open the King Soopers cart. */
    val openCart = MutableStateFlow(false)

    private fun edit(block: (UserState) -> UserState) {
        viewModelScope.launch { store.update(block) }
    }

    // ---- Week ----------------------------------------------------------------

    /** Adds a meal to the next empty day (or "Extra meals" if the week is full). */
    fun addToWeek(id: Int) = addToWeek(id, null, useDefaultSide = true)

    /** Adds a meal with the chosen side (null = no side). */
    fun addToWeek(id: Int, side: String?, useDefaultSide: Boolean = false) {
        markAdded(id)
        edit { s -> withMeal(s, id, side, useDefaultSide) }
    }

    private fun withMeal(s: UserState, id: Int, side: String?, useDefaultSide: Boolean = false): UserState =
        if (id in s.week) s else {
            val r = recipes(s)[id]
            val chosen = if (useDefaultSide) s.sides[id] ?: r?.sides?.firstOrNull() else side
            val plan = Logic.dayPlan(s)
            val free = Logic.dayOrder(s.weekStart).firstOrNull { plan.slots[it] == null } ?: -1
            s.copy(
                week = s.week + id,
                days = if (free >= 0) plan.asMap() + (id to free) else plan.asMap(),
                sides = if (chosen != null) s.sides + (id to chosen) else s.sides - id,
            )
        }

    /** Adds a meal with a King Soopers product as its side; remembers it for that recipe. */
    fun addToWeekWithProduct(id: Int, p: Product) {
        markAdded(id)
        val title = p.title.trim()
        if (title.isEmpty()) return
        val term = Logic.searchTerm(title)
        products.update { it + (term to CartLine(term = term, search = title, options = listOf(p), selected = 0, quantity = 1)) }
        edit { s0 ->
            val saved = s0.storeSides[id].orEmpty().filterNot { it.upc == p.upc } + StoreSide(p.upc, title)
            val s = s0.copy(
                storeSides = s0.storeSides + (id to saved.takeLast(5)),
                kroger = s0.kroger.copy(choices = s0.kroger.choices + ("term:$term" to Choice(p.upc, title, title))),
            )
            if (id in s.week) s.copy(sides = s.sides + (id to storeSideKey(p.upc)))
            else withMeal(s, id, storeSideKey(p.upc))
        }
        suggestions.value = emptyList()
    }

    // ---- Store-bought meals: a King Soopers product on a day (frozen pizza) -------------

    /** King Soopers products matching the Browse search while its scope is "King Soopers". */
    val storeResults = MutableStateFlow<List<Product>>(emptyList())
    val storeSearching = MutableStateFlow(false)
    private var latestStoreQuery = ""

    fun setBrowseScope(scope: String) = edit { it.copy(browseScope = scope) }

    fun setSharedOpen(open: Boolean) = edit { it.copy(sharedClosed = !open) }

    /** 👍 (1), 😐 (2), 👎 (-1) or skipped (0). Tapping the same thumb again clears it. */
    fun rate(id: Int, v: Int) = edit { s ->
        s.copy(ratings = if (v != 0 && s.ratings[id] == v) s.ratings + (id to 0) else s.ratings + (id to v))
    }

    fun searchStore(query: String) {
        val q = query.trim()
        latestStoreQuery = q
        val k = state.value.kroger
        if (q.length < 2 || k.store.id.isEmpty() || k.clientId.isBlank()) {
            storeResults.value = emptyList()
            storeSearching.value = false
            return
        }
        storeSearching.value = true
        viewModelScope.launch {
            val found = runCatching { api.searchProducts(appToken(k), k.store.id, q, limit = 30) }.getOrDefault(emptyList())
            if (q == latestStoreQuery) {
                storeResults.value = found.filter { it.available }.distinctBy { it.upc }.take(20)
                storeSearching.value = false
            }
        }
    }

    /** Puts a King Soopers product on a day as a meal. Not a recipe: it isn't saved to recipes or favorites. */
    fun addStoreMeal(day: Int, p: Product) {
        val title = p.title.trim()
        if (title.isEmpty() || day !in 0..6) return
        val term = Logic.searchTerm(title)
        val meal = StoreMeal(UUID.randomUUID().toString(), p.upc, title, p.size, p.promo ?: p.price, day, image = p.image)
        // The same product on two days is two in the cart.
        val n = state.value.storeMeals.count { it.upc == p.upc } + 1
        products.update { it + (term to CartLine(term = term, search = title, options = listOf(p), selected = 0, quantity = n)) }
        edit { s ->
            s.copy(
                storeMeals = s.storeMeals + meal,
                recentStoreMeals = (listOf(meal.copy(day = -1)) + s.recentStoreMeals.filterNot { it.upc == p.upc }).take(10),
                kroger = s.kroger.copy(choices = s.kroger.choices + ("term:$term" to Choice(p.upc, title, title))),
            )
        }
        message.value = "Added to ${Logic.DAY_LONG[day]}"
    }

    /** Adds one of the recent store meals again, with today's price (or says it's not available). */
    fun addRecentStoreMeal(day: Int, m: StoreMeal) {
        val k = state.value.kroger
        viewModelScope.launch {
            val fresh = if (k.store.id.isNotEmpty() && k.clientId.isNotBlank())
                runCatching { api.productsById(appToken(k), k.store.id, listOf(m.upc)) }.getOrNull()?.firstOrNull { it.upc == m.upc }
            else null
            if (fresh != null && !fresh.available) {
                message.value = "That's not available at your store right now"
                return@launch
            }
            addStoreMeal(day, fresh ?: Product(m.upc, m.title, m.size, m.price, image = m.image))
        }
    }

    // ---- Quick meals: typed onto a day, no recipe ("Ribs from the freezer") -------

    /**
     * Puts a meal you typed on [day]. It has no ingredients, so it adds nothing to Shop; a side
     * picked for it works like any meal's side. [freezerId] links a freezer item to thaw.
     * Then opens "Pick a side".
     */
    fun addQuickMeal(day: Int, name: String, freezerId: String? = null) {
        val n = name.trim()
        if (n.isEmpty() || day !in 0..6) return
        viewModelScope.launch {
            var id = 0
            store.update { s ->
                id = -(s.quickSeq + 1)
                val r = Recipe(id = id, name = n, emoji = "🍽️", base = s.servings, steps = emptyList(), ingredients = emptyList(), tags = listOf("quick"))
                val plan = Logic.dayPlan(s).asMap().toMutableMap()
                // Whatever was on that day moves to the next free day (or Extra meals).
                plan.entries.firstOrNull { it.value == day }?.let { plan.remove(it.key) }
                s.copy(
                    quick = s.quick + r,
                    quickSeq = s.quickSeq + 1,
                    week = s.week + id,
                    days = plan + (id to day),
                    quickFreezer = if (freezerId != null) s.quickFreezer + (id to freezerId) else s.quickFreezer,
                    recentQuick = (listOf(n) + s.recentQuick.filterNot { it.equals(n, ignoreCase = true) }).take(8),
                )
            }
            justAdded.value = id
            // Wait until the screen can see it, then ask for a side.
            state.first { s -> s.quick.any { it.id == id } }
            sidePicker.value = id
        }
    }

    fun renameQuickMeal(id: Int, name: String) {
        val n = name.trim()
        if (n.isEmpty()) return
        edit { s -> s.copy(quick = s.quick.map { if (it.id == id) it.copy(name = n) else it }) }
    }

    /** Links a freezer item to a quick meal (null unlinks it). */
    fun linkQuickFreezer(id: Int, freezerId: String?) = edit { s ->
        s.copy(quickFreezer = if (freezerId == null) s.quickFreezer - id else s.quickFreezer + (id to freezerId))
    }

    fun forgetRecentQuick(name: String) = edit { s -> s.copy(recentQuick = s.recentQuick - name) }

    fun removeStoreMeal(id: String) {
        val cur = state.value.storeMeals
        val gone = cur.firstOrNull { it.id == id } ?: return
        val remaining = cur.count { it.upc == gone.upc && it.id != id }
        val term = Logic.searchTerm(gone.title)
        if (remaining > 0) products.update { m -> m[term]?.let { m + (term to it.copy(quantity = remaining)) } ?: m }
        edit { s -> s.copy(storeMeals = s.storeMeals.filterNot { it.id == id }) }
    }

    fun forgetRecentStoreMeal(upc: String) = edit { s -> s.copy(recentStoreMeals = s.recentStoreMeals.filterNot { it.upc == upc }) }

    /** The recipe waiting for a side to be picked before it's added (shows the "Pick a side" pop-up). */
    val sidePicker = MutableStateFlow<Int?>(null)

    /** The dessert waiting for a day to be picked before it's added (shows "Which day?"). */
    val dessertPicker = MutableStateFlow<Int?>(null)

    /** Add from a tile or recipe page: asks for a side first, or for a day if it's a dessert. */
    fun requestAdd(id: Int) {
        val r = recipes()[id] ?: return
        if (id in state.value.week) return
        if (Logic.isDessert(r)) dessertPicker.value = id else sidePicker.value = id
    }

    /** Puts a dessert on a day (or moves it there). It doesn't take that day's dinner spot. */
    fun addDessert(id: Int, day: Int) {
        if (day !in 0..6) return
        markAdded(id)
        edit { s -> s.copy(week = if (id in s.week) s.week else s.week + id, dessertDays = s.dessertDays + (id to day)) }
        message.value = "Dessert added to ${Logic.DAY_LONG[day]}"
    }

    /** Change the side on a meal that's already planned (same picker as when adding). */
    fun changeSide(id: Int) { sidePicker.value = id }

    fun removeFromWeek(id: Int) = edit { s ->
        s.copy(
            week = s.week - id, sides = s.sides - id, doubled = s.doubled - id, days = Logic.dayPlan(s).asMap() - id, dessertDays = s.dessertDays - id,
            // A quick meal is only ever on the week, so it goes away for good.
            quick = s.quick.filterNot { it.id == id }, quickFreezer = s.quickFreezer - id,
            kept = s.kept - id,
        )
    }

    /** A message with an Undo button: the text, and what Undo does. */
    val undo = MutableStateFlow<Pair<String, () -> Unit>?>(null)

    /** Takes a meal off the week, with Undo putting it back on the same day with the same side. */
    fun removeFromWeekUndoable(id: Int, name: String) {
        val s0 = state.value
        val side = s0.sides[id]
        val size = s0.sideSize[id]
        val double = id in s0.doubled
        val day = Logic.dayPlan(s0).asMap()[id]
        val dessert = s0.dessertDays[id]
        val quick = s0.quick.firstOrNull { it.id == id }
        val frozen = s0.quickFreezer[id]
        val kept = s0.kept[id]
        removeFromWeek(id)
        undo.value = "Removed $name from your week" to {
            edit { s ->
                if (id in s.week) s else {
                    val plan = Logic.dayPlan(s).asMap()
                    // Back on its day, unless something else took that day meanwhile.
                    val free = day != null && dessert == null && plan.values.none { it == day }
                    s.copy(
                        quick = if (quick != null) s.quick + quick else s.quick,
                        quickFreezer = if (frozen != null) s.quickFreezer + (id to frozen) else s.quickFreezer,
                        week = s.week + id,
                        sides = if (side != null) s.sides + (id to side) else s.sides,
                        sideSize = if (size != null) s.sideSize + (id to size) else s.sideSize,
                        doubled = if (double) s.doubled + id else s.doubled,
                        kept = if (kept != null) s.kept + (id to kept) else s.kept,
                        days = if (free) plan + (id to day!!) else plan,
                        dessertDays = if (dessert != null) s.dessertDays + (id to dessert) else s.dessertDays,
                    )
                }
            }
        }
    }

    /** Moves a meal to a day; if that day already has a meal, the two swap. */
    fun moveToDay(id: Int, day: Int) = edit { s ->
        if (id in s.dessertDays) return@edit if (day in 0..6) s.copy(dessertDays = s.dessertDays + (id to day)) else s
        val plan = Logic.dayPlan(s)
        val occupant = plan.slots.getOrNull(day)
        if (occupant == id || day !in 0..6) s else {
            val m = plan.asMap().toMutableMap()
            val from = m[id]
            m[id] = day
            if (occupant != null) {
                if (from != null) m[occupant] = from else m.remove(occupant)
            }
            s.copy(days = m)
        }
    }

    fun setSide(id: Int, key: String?) = edit { s ->
        s.copy(sides = if (key == null) s.sides - id else s.sides + (id to key))
    }

    /** Opens the Shop list again (just what isn't on the receipt yet) to add more to the cart. */
    fun setShopMore(on: Boolean) = edit { it.copy(shopMore = on) }

    /** You placed the order on King Soopers: the receipt says so. */
    fun markOrdered(ordered: Boolean = true) = edit { s ->
        s.receipt?.let { s.copy(receipt = it.copy(orderedAt = if (ordered) System.currentTimeMillis() else 0L)) } ?: s
    }

    /** Drops this week's receipt so the Shop tab is a shopping list again (Finish week does this too). */
    fun clearReceipt() = edit { it.copy(receipt = null, shopMore = false) }

    /**
     * Saves this week to History, then clears it so you can plan the next one. Meals in [keep] (and store
     * meals in [keepStore]) weren't eaten: they stay on their day for next week, off the Shop list when [bought].
     */
    fun finishWeek(keep: Set<Int> = emptySet(), keepStore: Set<String> = emptySet(), bought: Boolean = true) = edit { s00 ->
        val s0 = Kept.eaten(s00, keep, keepStore).copy(receipt = null, shopMore = false)
        val keptFood = itemsOf(s00, s00.week.filter { it in keep }).keys
        // Freezer items a quick meal used ("Ribs from the freezer") come out of the freezer.
        val thawed = s0.quickFreezer.filterKeys { it in s0.week }.values.toSet()
        val s = if (s0.week.isEmpty()) s0 else s0.copy(
            pantry = binAfterWeek(s0, usedUp(s0)), freezer = freezerAfterWeek(s0, keptFood).filterNot { it.id in thawed },
        )
        val quickIds = s.quick.map { it.id }.toSet()
        val sideNames = sideMap
        val cleared = if (s.week.isEmpty() && s.snacks.isEmpty() && s.storeMeals.isEmpty() && keep.isEmpty() && keepStore.isEmpty()) s else s.copy(
            history = if (s.week.isEmpty() && s.storeMeals.isEmpty()) s.history else
                listOf(
                    PastWeek(
                        System.currentTimeMillis(),
                        Logic.dayPlan(s).let { p -> Logic.dayOrder(s.weekStart).mapNotNull { p.slots[it] } + p.extras }.filter { it !in quickIds },
                        s.sides.filterKeys { it in s.week && it !in quickIds }, s.servings,
                        storeMeals = s.storeMeals.sortedBy { Logic.dayRank(it.day, s.weekStart) }.map { Logic.DAY_SHORT.getOrElse(it.day) { "" } + " · " + it.title },
                        desserts = s.dessertDays.filterKeys { it in s.week },
                        quickMeals = Logic.dayPlan(s).let { p ->
                            val dayOf = p.asMap()
                            (Logic.dayOrder(s.weekStart).mapNotNull { p.slots[it] } + p.extras).mapNotNull { id ->
                                val q = s.quick.firstOrNull { it.id == id } ?: return@mapNotNull null
                                val side = s.sides[id]?.let { sideNames[it] }?.label?.let(::plainLabel)
                                listOfNotNull(dayOf[id]?.let { Logic.DAY_SHORT.getOrElse(it) { "" } + " · " }).joinToString("") +
                                    q.name + (side?.let { " + $it" } ?: "")
                            }
                        },
                    ),
                ) +
                    s.history.take(99),
            storeMeals = emptyList(),
            quick = emptyList(),
            quickFreezer = emptyMap(),
            frozenBought = emptyMap(),
            week = emptyList(),
            dessertDays = emptyMap(),
            usedAll = emptyMap(),
            days = emptyMap(),
            sides = emptyMap(),
            doubled = emptySet(),
            checked = emptySet(),
            lastSnacks = if (s.snacks.isEmpty()) s.lastSnacks else s.snacks,
            snacks = emptySet(),
            lastStaples = if (s.pickedStaples.isEmpty()) s.lastStaples else s.pickedStaples,
            pickedStaples = emptySet(),
            lastExtraItems = if (s.extraItems.isEmpty()) s.lastExtraItems else s.extraItems,
            extraItems = emptyList(),
            haveTerms = emptySet(),
            pantryBuy = emptySet(),
            finishedAt = System.currentTimeMillis(),
        )
        if (keep.isEmpty() && keepStore.isEmpty()) cleared else Kept.carryOver(s00, cleared, keep, keepStore, bought)
    }

    /** "Need it" on a kept meal's item: back on the Shop list, even if the Kitchen or freezer has some. */
    fun buyKept(term: String) = edit { s ->
        s.copy(keptBuy = s.keptBuy + term, pantryBuy = s.pantryBuy + term, haveTerms = s.haveTerms - term)
    }

    /** Puts a past week's recipes back into this week (keeps anything already planned). */
    fun repeatWeek(w: PastWeek) = edit { s ->
        val all = recipes(s)
        val add = w.recipes.filter { it in all && it !in s.week }
        val sweets = w.desserts.filterKeys { it in all && it !in s.week && it !in add }
        s.copy(
            week = s.week + add + sweets.keys, sides = s.sides + w.sides.filterKeys { it in add },
            dessertDays = s.dessertDays + sweets,
        )
    }

    fun deletePastWeek(w: PastWeek) = edit { s -> s.copy(history = s.history - w) }

    // ---- Cooking timers --------------------------------------------------------

    fun startTimer(key: String, label: String, minutes: Int) {
        val now = System.currentTimeMillis()
        val end = now + minutes * 60_000L
        Timers.schedule(getApplication(), key, label, end)
        edit { it.copy(timers = it.timers + (key to end), timerStarts = it.timerStarts + (key to now)) }
    }

    // ---- Cooking bubble ---------------------------------------------------------

    /** Opens cooking mode for a recipe (a different recipe replaces the one you were cooking). */
    fun startCooking(id: Int) = edit { s ->
        val now = System.currentTimeMillis()
        if (s.cookingId == id) s.copy(cookingSince = now)
        else s.copy(cookingId = id, cookingSince = now, cookScroll = 0, cookDone = emptySet())
    }

    /** Remembers your spot when you leave the cook screen. */
    fun saveCookPlace(id: Int, scroll: Int, done: Set<Int>) = edit { s ->
        if (s.cookingId == id) s.copy(cookScroll = scroll, cookDone = done) else s
    }

    fun toggleShelf(key: String) = edit { s ->
        s.copy(openShelves = if (key in s.openShelves) s.openShelves - key else s.openShelves + key)
    }

    /** Set when the floating cooking bubble is tapped: open the cook screen. */
    val openCook = MutableStateFlow(false)

    fun setOverlayAsked() = edit { it.copy(overlayAsked = true) }

    /** "Used it all": the other meals that shared this get their own (back on the Shop list). */
    fun useAll(term: String, id: Int) = edit { it.copy(usedAll = it.usedAll + (term to id)) }

    fun undoUseAll(term: String) = edit { it.copy(usedAll = it.usedAll - term) }

    fun stopCooking() = edit { it.copy(cookingId = null, cookScroll = 0, cookDone = emptySet()) }

    fun setBubblePos(x: Float, y: Float) = edit { it.copy(bubbleX = x, bubbleY = y) }

    fun stopTimer(key: String) {
        Timers.cancel(getApplication(), key)
        edit { it.copy(timers = it.timers - key, timerStarts = it.timerStarts - key) }
    }

    fun setServings(n: Int) = edit { it.copy(servings = n.coerceIn(1, 12)) }

    fun setWeekStart(day: Int) = edit { it.copy(weekStart = day.coerceIn(0, 6)) }

    // ---- Thaw reminders --------------------------------------------------------

    fun setThawOn(on: Boolean) = edit { it.copy(thawOn = on) }
    fun setThawTimes(times: List<ThawTime>) = edit { it.copy(thawTimes = times) }
    fun setThawBeat(key: String) = edit { it.copy(thawBeat = key) }
    fun setThawSnooze(minutes: Int) = edit { it.copy(thawSnooze = minutes) }

    /**
     * This week's meals that use meat from the freezer, by date: the freezer is used up in day order,
     * so a later meal only counts if there's still some left for it.
     */
    fun thawPlan(st: UserState): ThawPlan {
        val left = st.freezer.groupBy { it.term }.mapValues { (_, l) -> l.sumOf { it.amount() } }.toMutableMap()
        val byCount = st.freezer.filter { it.byCount }.map { it.term }.toSet()
        val names = st.freezer.associate { it.term to it.name }
        val frozenOn = st.freezer.filter { it.frozenAt > 0 }.groupBy { it.term }.mapValues { (_, l) -> frozenDay(l.minOf { it.frozenAt }) }
        val all = recipes(st)
        val plan = Logic.dayPlan(st)
        val days = mutableListOf<ThawDay>()
        // Freezer items linked to a quick meal are saved for that meal, not used by recipes.
        val linked = st.quickFreezer.filterKeys { it in st.week }.mapNotNull { (id, fid) -> st.freezer.firstOrNull { it.id == fid }?.let { id to it } }.toMap()
        linked.values.forEach { f -> left[f.term] = ((left[f.term] ?: 0.0) - f.amount()).coerceAtLeast(0.0) }
        if (st.freezer.isNotEmpty()) for (day in Logic.dayOrder(st.weekStart).sortedBy { Kept.dateOf(st, it, plan.slots[it]) }) {
            val id = plan.slots[day] ?: continue
            val r = all[id] ?: continue
            val thaw = mutableListOf<ThawItem>()
            // A quick meal linked to the freezer ("Ribs from the freezer") thaws all of that item.
            linked[id]?.let { f -> thaw += ThawItem(f.name, thawAmount(f), r.name) }
            val date = Kept.dateOf(st, day, id)
            val items = Logic.shopList(listOf(id), st.sides.filterKeys { it == id }, all, sideMap, st.servings, st.sideSize, st.doubled)
            items.groupBy { Logic.searchTerm(it.name) }.forEach { (term, list) ->
                val have = left[term] ?: 0.0
                if (have <= 1e-6) return@forEach
                // Cooked before this meat went in the freezer: that meal didn't use it.
                if (frozenOn[term]?.let { date.isBefore(it) } == true) return@forEach
                // Sausage, bacon and the like may have no weight to go by, so the whole bag thaws for the first meal.
                val need = meatNeed(st, term, list)
                val take = if (Packs.weighed(term) || (need > 0 && term !in byCount)) minOf(have, need) else have
                if (take <= 1e-6) return@forEach
                left[term] = have - take
                val amount = if (term in byCount) Math.round(take).toInt().let { "$it ${if (it == 1) "piece" else "pieces"}" }
                else Logic.fmt(Math.round(take * 4) / 4.0) + " lb"
                thaw += ThawItem(names[term] ?: term.replaceFirstChar { it.uppercase() }, amount, r.name)
            }
            if (thaw.isNotEmpty()) days += ThawDay(date.toString(), thaw)
        }
        return ThawPlan(st.thawOn, st.thawTimes, st.thawBeat, st.thawSnooze, days)
    }

    // ---- Favorites -----------------------------------------------------------

    fun addFav(id: Int) = edit { it.copy(favs = it.favs + id, hidden = it.hidden - id) }

    /** Call only after the "are you sure?" dialog is confirmed. */
    fun removeFav(id: Int) = edit { it.copy(favs = it.favs - id, hidden = it.hidden + id) }

    // ---- Online recipes (Spoonacular) --------------------------------------------

    /** Online search results for the Browse search box. */
    data class WebSearch(
        val query: String = "",
        val source: String = "",
        val loading: Boolean = false,
        val results: List<WebRecipe> = emptyList(),
        val error: String? = null,
    )

    val webSearch = MutableStateFlow(WebSearch())
    private val webCache = mutableMapOf<String, List<WebRecipe>>()
    private val detailCache = mutableMapOf<String, WebRecipeDetail>()
    private var webJob: kotlinx.coroutines.Job? = null

    fun setSpoonKey(key: String) {
        webCache.clear()
        edit { it.copy(spoonKey = key.trim()) }
        message.value = "Saved"
    }

    fun setWebSource(source: String) = edit { it.copy(webSource = source) }

    fun setWebSort(sort: String) = edit { it.copy(webSort = sort) }

    /** If a search page didn't show ratings, read them from each recipe page (also makes previews instant). */
    private suspend fun fillRatings(q: String, source: String, cacheKey: String, found: List<WebRecipe>) {
        if (source != RecipeSources.ALLRECIPES || found.any { it.rating != null }) return
        val gate = kotlinx.coroutines.sync.Semaphore(4)
        kotlinx.coroutines.coroutineScope {
            found.forEach { w ->
                launch {
                    val d = gate.withPermit {
                        detailCache[w.id] ?: runCatching { RecipeSources.details(w.id, "") }.getOrNull()?.also { detailCache[w.id] = it }
                    } ?: return@launch
                    val cur = webSearch.value
                    if (cur.query != q || cur.source != source) return@launch
                    val updated = cur.results.map {
                        if (it.id == w.id) it.copy(rating = d.rating, ratingCount = d.ratingCount, minutes = it.minutes ?: d.minutes) else it
                    }
                    webCache[cacheKey] = updated
                    webSearch.value = cur.copy(results = updated)
                }
            }
        }
    }

    fun searchWeb(query: String) {
        val q = query.trim().lowercase()
        val st = state.value
        val source = RecipeSources.effective(st)
        webJob?.cancel()
        if (q.length < 3 || source == RecipeSources.OFF ||
            (source == RecipeSources.SPOONACULAR && st.spoonKey.isBlank())
        ) {
            webSearch.value = WebSearch(q, source)
            return
        }
        val cacheKey = "$source|$q"
        webCache[cacheKey]?.let { webSearch.value = WebSearch(q, source, results = it); return }
        webSearch.value = WebSearch(q, source, loading = true)
        webJob = viewModelScope.launch {
            webSearch.value = try {
                val found = RecipeSources.search(source, st.spoonKey, q)
                webCache[cacheKey] = found
                WebSearch(q, source, results = found).also {
                    webSearch.value = it
                    fillRatings(q, source, cacheKey, found)
                }.let { webSearch.value }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                WebSearch(q, source, error = e.message ?: "Couldn't search online")
            }
        }
    }

    /** The online recipe being previewed (null = loading or none). */
    val webPreview = MutableStateFlow<WebRecipeDetail?>(null)
    val webPreviewError = MutableStateFlow<String?>(null)

    fun openWebRecipe(id: String) {
        webPreviewError.value = null
        detailCache[id]?.let { webPreview.value = it; return }
        webPreview.value = null
        viewModelScope.launch {
            try {
                val d = RecipeSources.details(id, state.value.spoonKey)
                detailCache[id] = d
                webPreview.value = d
            } catch (e: Exception) {
                webPreviewError.value = e.message ?: "Couldn't load this recipe"
            }
        }
    }

    /** The saved recipe for an online result, if you've already added it. */
    fun savedWebRecipe(st: UserState, ref: String): Recipe? = st.custom.firstOrNull { it.webRef == ref }

    /** Saves an approved online recipe to your recipes (it shows in Favorites). Returns its new id. */
    fun saveWebRecipe(d: WebRecipeDetail, kind: String = "main"): Int? {
        if (d.ingredients.isEmpty() || d.steps.isEmpty()) {
            message.value = "This recipe is missing ingredients or steps"
            return null
        }
        savedWebRecipe(state.value, d.id)?.let { return it.id }
        val st = state.value
        val newId = (recipes(st).keys.maxOrNull() ?: 99).coerceAtLeast(99) + 1
        val r = Recipe(
            id = newId, name = d.title, emoji = d.emoji, base = d.servings,
            steps = d.steps, ingredients = d.ingredients,
            sides = if (kind == "dessert") emptyList() else bundle.sides.take(4).map { it.key }, imported = true,
            tags = if (kind == "dessert") (d.tags + "dessert").distinct() else d.tags, webRef = d.id,
            rating = d.rating, ratingCount = d.ratingCount, countLabel = d.countLabel, reviews = d.reviews,
            calories = d.calories,
        )
        edit { s -> if (s.custom.any { it.webRef == d.id }) s else s.copy(custom = s.custom + r) }
        message.value = "Added to Favorites"
        return newId
    }

    /**
     * Hold-to-delete: recipes you added are deleted for good; built-in ones are hidden
     * (Settings → Hidden recipes brings them back). Either way it comes off this week.
     */
    fun deleteRecipe(r: Recipe) {
        edit { s ->
            val base = s.copy(
                week = s.week - r.id,
                days = s.days - r.id,
                dessertDays = s.dessertDays - r.id,
                sides = s.sides - r.id,
                kept = s.kept - r.id,
                favs = s.favs - r.id,
                storeSides = s.storeSides - r.id,
            )
            if (r.id !in builtInIds) base.copy(
                custom = s.custom.filterNot { it.id == r.id },
                deletedNames = s.deletedNames + (r.id to "${r.emoji} ${r.name}"),
            ) else base.copy(removed = s.removed + r.id)
        }
        browse.value = browse.value - r.id
        for (i in browseSets.indices) browseSets[i] = browseSets[i] - r.id
        message.value = if (r.imported) "Deleted ${r.name}" else "Hid ${r.name}"
    }

    fun restoreRecipe(id: Int) = edit { it.copy(removed = it.removed - id) }

    private val reviewTried = mutableSetOf<Int>()

    /** Recipes saved from online before reviews were kept: fetch their rating and reviews once. */
    fun fetchReviewsIfMissing(r: Recipe) {
        if (r.webRef.isEmpty() || r.rating != null || r.reviews.isNotEmpty() || !reviewTried.add(r.id)) return
        viewModelScope.launch {
            val d = runCatching { RecipeSources.details(r.webRef, state.value.spoonKey) }.getOrNull() ?: return@launch
            if (d.rating == null && d.reviews.isEmpty()) return@launch
            edit { s ->
                s.copy(custom = s.custom.map {
                    if (it.id == r.id) it.copy(
                        rating = d.rating, ratingCount = d.ratingCount, countLabel = d.countLabel,
                        reviews = d.reviews, calories = d.calories ?: it.calories,
                    ) else it
                })
            }
        }
    }

    private val builtIns: Map<Int, Recipe> by lazy { bundle.recipes.associateBy { it.id } }
    private val builtInIds: Set<Int> get() = builtIns.keys

    /** Ingredient lines from the editor: lines you didn't change keep their exact amounts. */
    private fun editedIngredients(text: String, before: List<Ingredient>): List<Ingredient> {
        val known = before.associateBy { Logic.ingLine(it) }
        return text.lines().map { it.trim() }.filter { it.isNotEmpty() }.mapNotNull { known[it] ?: Logic.parseIngredient(it) }
    }

    private fun parseSteps(text: String) =
        text.lines().map { it.trim().replace(Regex("^\\d+[.)]\\s*"), "") }.filter { it.isNotEmpty() }

    /** A recipe as written (your edited copy if you changed it), before any app adjustments. */
    fun rawRecipe(st: UserState, id: Int): Recipe? = st.custom.lastOrNull { it.id == id } ?: builtIns[id]

    /** True for a built-in recipe you've changed (Reset to original brings back the old one). */
    fun isEditedBuiltIn(st: UserState, id: Int) = id in builtInIds && st.custom.any { it.id == id }

    /** Saves your changes to a recipe. Built-in recipes keep their original for Reset. */
    fun saveRecipeEdit(id: Int, name: String, emoji: String, base: Int, ingText: String, stepText: String): Boolean {
        val orig = rawRecipe(state.value, id) ?: return false
        val ings = editedIngredients(ingText, orig.ingredients)
        val steps = parseSteps(stepText)
        if (name.isBlank() || ings.isEmpty() || steps.isEmpty()) return false
        val r = orig.copy(
            name = name.trim(), emoji = emoji.ifBlank { "🍽️" }, base = base.coerceAtLeast(1),
            ingredients = ings, steps = steps,
            // The site's calorie count no longer fits once the ingredients change: estimate instead.
            calories = if (ings == orig.ingredients && base == orig.base) orig.calories else null,
        )
        edit { s ->
            when {
                s.custom.any { it.id == id } ->
                    if (builtIns[id] == r) s.copy(custom = s.custom.filterNot { it.id == id })
                    else s.copy(custom = s.custom.map { if (it.id == id) r else it })
                r == builtIns[id] -> s
                else -> s.copy(custom = s.custom + r)
            }
        }
        message.value = "Saved ${r.name}"
        return true
    }

    /** Puts a built-in recipe back the way it came. */
    fun resetRecipe(id: Int) {
        if (id !in builtInIds) return
        edit { s -> s.copy(custom = s.custom.filterNot { it.id == id }) }
        message.value = "Back to the original recipe"
    }

    /** Saves a recipe you typed in or imported from a link: [kind] is "main", "side" or "dessert". */
    fun addCustomRecipe(name: String, emoji: String, base: Int, ingText: String, stepText: String, kind: String = "main"): Boolean {
        val ings = ingText.lines().mapNotNull { Logic.parseIngredient(it) }
        val steps = stepText.lines().map { it.trim().replace(Regex("^\\d+[.)]\\s*"), "") }.filter { it.isNotEmpty() }
        if (name.isBlank() || ings.isEmpty() || steps.isEmpty()) return false
        if (kind == "side") {
            // Sides are written for 4, like the built-in ones.
            val serves = base.coerceAtLeast(1)
            val side = Side(
                "my:" + UUID.randomUUID().toString(), "${emoji.ifBlank { "🍽️" }} ${name.trim()}",
                ings.map { it.copy(q = it.q * 4.0 / serves) }, steps,
            )
            edit { s -> s.copy(customSides = s.customSides + side) }
            return true
        }
        edit { s ->
            val nextId = (recipes(s).keys.maxOrNull() ?: 99).coerceAtLeast(99) + 1
            val r = Recipe(
                id = nextId, name = name.trim(), emoji = emoji.ifBlank { "🍽️" },
                base = base.coerceAtLeast(1), steps = steps, ingredients = ings,
                sides = if (kind == "dessert") emptyList() else bundle.sides.take(4).map { it.key }, imported = true,
                tags = if (kind == "dessert") listOf("dessert") else emptyList(),
            )
            s.copy(custom = s.custom + r)
        }
        return true
    }

    // ---- Shopping list ---------------------------------------------------------

    fun shopItems(st: UserState = state.value): List<ShopItem> =
        Kept.toBuy(st, recipes(st), sideMap) +
            // A shared ingredient you used all of in one meal: buy it again for the others ("… #2").
            st.usedAll.flatMap { (term, used) ->
                st.week.filter { it != used && it !in st.kept }.flatMap { id -> mealItems(st, id)[term].orEmpty() }
                    .mapIndexed { n, i -> ShopItem("rebuy:$term|$n", "$term #2", i.unit, i.qty, Logic.aisle(term)) }
            } +
            st.snacks.sorted().map { n ->
                ShopItem("snack:${n.lowercase()}", n, "", SnackCatalog.find(n).qty, EXTRAS)
            } +
            st.staples.filter { it in st.pickedStaples }.map { n ->
                ShopItem("usual:${n.lowercase()}", n, "", 1.0, EXTRAS)
            } +
            st.extraItems.map { n -> ShopItem("extra:${n.lowercase()}", n, "", 1.0, EXTRAS) } +
            // Store-bought sides: one of the product per meal it goes with.
            st.week.mapNotNull { id ->
                st.sides[id]?.let { sideMap[it] }?.takeIf { isStoreSide(it) }
                    ?.takeIf { !Kept.sideBought(st, id) || Logic.searchTerm(storeSideTitle(it)) in st.keptBuy }
            }
                .groupBy { storeSideUpc(it) }
                .map { (upc, l) ->
                    val title = storeSideTitle(l.first())
                    ShopItem("side:$upc", title, "", l.size.toDouble(), Logic.aisle(title))
                } +
            // Store-bought meals (frozen pizza on Wednesday): one of the product per day it's planned.
            st.storeMeals.filter { it.id !in st.keptStore || Logic.searchTerm(it.title) in st.keptBuy }.groupBy { it.upc }.map { (upc, list) ->
                ShopItem("meal:$upc", list.first().title, "", list.size.toDouble(), Logic.aisle(list.first().title))
            }

    /** Shopping list grouped by what you'd buy at the store, in store-section order. */
    fun shopGroups(st: UserState = state.value): List<ShopGroup> {
        val all = recipes(st)
        // Which meals need each ingredient (same key format as Logic.shopList).
        val from = mutableMapOf<String, MutableSet<String>>()
        for (id in st.week) {
            val r = all[id] ?: continue
            // A kept meal you already bought for only needs what you marked "Need it".
            if (id in st.kept) {
                mealItems(st, id).forEach { (term, l) -> if (term in st.keptBuy) l.forEach { from.getOrPut(it.key) { mutableSetOf() } += r.name } }
                if (Kept.sideBought(st, id)) {
                    st.sides[id]?.let { sideMap[it] }?.takeIf { isStoreSide(it) }?.let { sd -> from.getOrPut("side:${storeSideUpc(sd)}") { mutableSetOf() } += "for ${r.name}" }
                    continue
                }
            } else r.ingredients.forEach { from.getOrPut(Logic.shopKey(it)) { mutableSetOf() } += r.name }
            st.sides[id]?.let { sideMap[it] }?.takeIf { isStoreSide(it) }?.let { sd ->
                from.getOrPut("side:${storeSideUpc(sd)}") { mutableSetOf() } += "for ${r.name}"
            }
            st.sides[id]?.let { sideMap[it] }?.let { sd ->
                sd.ingredients.forEach { from.getOrPut(Logic.shopKey(it)) { mutableSetOf() } += sd.label.substringAfter(" ") }
            }
        }
        for (m in st.storeMeals) {
            from.getOrPut("meal:${m.upc}") { mutableSetOf() } += "Store meal · " + Logic.DAY_SHORT.getOrElse(m.day) { "" }
        }
        fun sourceOf(i: ShopItem): List<String> = when {
            i.key.startsWith("snack:") -> listOf("Snacks")
            i.key.startsWith("usual:") -> listOf("Usual items")
            i.key.startsWith("extra:") -> listOf("Added")
            i.key.startsWith("rebuy:") -> listOf("Again (used it all earlier)")
            else -> from[i.key]?.toList().orEmpty()
        }
        return shopItems(st).groupBy { Logic.searchTerm(it.name) }.map { (term, items) ->
            ShopGroup(term, items, items.first().aisle, items.flatMap { sourceOf(it) }.distinct())
        }.sortedWith(compareBy<ShopGroup>({ Logic.AISLES.indexOf(it.aisle) }, { it.term }))
    }

    fun toggleHave(term: String) = edit { s ->
        s.copy(haveTerms = if (term in s.haveTerms) s.haveTerms - term else s.haveTerms + term)
    }

    fun clearHave() = edit { it.copy(haveTerms = emptySet()) }

    fun addExtraItem(name: String) {
        val n = name.trim().replaceFirstChar { it.uppercase() }
        if (n.isEmpty()) return
        edit { s -> if (s.extraItems.any { it.equals(n, true) }) s else s.copy(extraItems = s.extraItems + n) }
    }

    fun setPickedStaples(picked: Set<String>) = edit { it.copy(pickedStaples = picked) }

    fun toggleStaple(name: String) = edit { s ->
        s.copy(pickedStaples = if (name in s.pickedStaples) s.pickedStaples - name else s.pickedStaples + name)
    }

    fun toggleExtraItem(name: String) = edit { s ->
        if (s.extraItems.any { it.equals(name, true) }) s.copy(extraItems = s.extraItems.filterNot { it.equals(name, true) })
        else s.copy(extraItems = s.extraItems + name)
    }

    // ---- Search-as-you-type for the Add box --------------------------------------

    /** King Soopers products matching what's typed in the Add box. */
    val suggestions = MutableStateFlow<List<Product>>(emptyList())
    private var cachedToken: Pair<String, Long>? = null

    private suspend fun appToken(k: KrogerState): String {
        cachedToken?.let { (t, until) -> if (System.currentTimeMillis() < until) return t }
        val t = api.clientToken(k.clientId, k.clientSecret)
        cachedToken = t to System.currentTimeMillis() + 20 * 60_000L
        return t
    }

    fun searchSuggestions(query: String) {
        val q = query.trim()
        val k = state.value.kroger
        if (q.length < 2 || k.store.id.isEmpty() || k.clientId.isBlank()) {
            suggestions.value = emptyList()
            return
        }
        viewModelScope.launch {
            val found = runCatching { api.searchProducts(appToken(k), k.store.id, q, limit = 12) }.getOrDefault(emptyList())
            suggestions.value = found.filter { it.available }.take(8)
        }
    }

    /** Adds a specific King Soopers product to Extras, already picked. */
    fun addExtraProduct(p: Product) {
        val name = p.title.trim()
        if (name.isEmpty()) return
        val term = Logic.searchTerm(name)
        products.update { it + (term to CartLine(term = term, search = name, options = listOf(p), selected = 0, quantity = 1)) }
        edit { s ->
            s.copy(
                extraItems = if (s.extraItems.any { it.equals(name, true) }) s.extraItems else s.extraItems + name,
                kroger = s.kroger.copy(choices = s.kroger.choices + ("term:$term" to Choice(p.upc, p.title, name))),
            )
        }
        suggestions.value = emptyList()
    }

    // ---- Snacks ----------------------------------------------------------------

    fun toggleSnack(name: String) = edit { s ->
        s.copy(snacks = if (name in s.snacks) s.snacks - name else s.snacks + name)
    }

    fun addSnacks(names: Set<String>) = edit { s -> s.copy(snacks = s.snacks + names) }

    fun addCustomSnack(name: String) {
        val n = name.trim().replaceFirstChar { it.uppercase() }
        if (n.isEmpty()) return
        edit { s -> s.copy(customSnacks = (s.customSnacks + n).distinct(), snacks = s.snacks + n) }
    }

    fun removeCustomSnack(name: String) = edit { s ->
        s.copy(customSnacks = s.customSnacks - name, snacks = s.snacks - name, lastSnacks = s.lastSnacks - name)
    }

    // ---- Usual items -----------------------------------------------------------

    fun addStaple(name: String) {
        val n = name.trim().replaceFirstChar { it.uppercase() }
        if (n.isEmpty()) return
        edit { s -> if (s.staples.any { it.equals(n, true) }) s else s.copy(staples = s.staples + n) }
    }

    fun removeStaple(name: String) = edit { s ->
        s.copy(staples = s.staples - name, lastStaples = s.lastStaples - name)
    }

    fun toggleChecked(key: String) = edit { s ->
        s.copy(checked = if (key in s.checked) s.checked - key else s.checked + key)
    }

    fun clearChecked() = edit { it.copy(checked = emptySet()) }

    // ---- King Soopers ----------------------------------------------------------

    fun saveKrogerSettings(clientId: String, secret: String, zip: String) = edit { s ->
        val k = s.kroger
        val changedApp = k.clientId != clientId.trim()
        s.copy(
            kroger = k.copy(
                clientId = clientId.trim(), clientSecret = secret.trim(), zip = zip.trim(),
                accessToken = if (changedApp) "" else k.accessToken,
                refreshToken = if (changedApp) "" else k.refreshToken,
            ),
        )
    }

    fun findStore(clientId: String, secret: String, zip: String) {
        val k = KrogerState(clientId = clientId.trim(), clientSecret = secret.trim(), zip = zip.trim())
        if (k.clientId.isBlank() || k.clientSecret.isBlank() || k.zip.isBlank()) {
            message.value = "Enter client ID, secret and ZIP first"
            return
        }
        viewModelScope.launch {
            busy.value = true
            try {
                store.update { s ->
                    val old = s.kroger
                    val changedApp = old.clientId != k.clientId
                    s.copy(kroger = old.copy(
                        clientId = k.clientId, clientSecret = k.clientSecret, zip = k.zip,
                        accessToken = if (changedApp) "" else old.accessToken,
                        refreshToken = if (changedApp) "" else old.refreshToken,
                    ))
                }
                val token = api.clientToken(k.clientId, k.clientSecret)
                val found = api.findStore(token, k.zip)
                if (found == null) message.value = "No stores found within 50 miles of ${k.zip}. Check the ZIP code."
                else {
                    store.update { it.copy(kroger = it.kroger.copy(store = StoreInfo(found.id, found.name))) }
                    message.value = "Store set: ${found.name}"
                }
            } catch (e: Exception) {
                message.value = e.message ?: "Could not reach Kroger"
            } finally {
                busy.value = false
            }
        }
    }

    /** Returns the web address to open in a Custom Tab, or null if settings are missing. */
    fun beginLogin(clientId: String, secret: String): Uri? {
        if (clientId.isBlank() || secret.isBlank()) {
            message.value = "Add your Kroger client ID and secret first"
            return null
        }
        val st = UUID.randomUUID().toString()
        edit {
            it.copy(kroger = it.kroger.copy(
                clientId = clientId.trim(), clientSecret = secret.trim(), pendingState = st,
            ))
        }
        return api.authorizeUrl(clientId.trim(), st)
    }

    /** Called from MainActivity when Kroger sends you back via weeklymeals://kroger */
    fun handleRedirect(uri: Uri) {
        val code = uri.getQueryParameter("code")
        val returned = uri.getQueryParameter("state")
        val err = uri.getQueryParameter("error")
        if (err != null) {
            message.value = "Sign-in cancelled ($err)"
            return
        }
        viewModelScope.launch {
            val k = state.value.kroger
            if (code == null || returned != k.pendingState || k.pendingState.isEmpty()) {
                message.value = "Sign-in response did not match, try again"
                return@launch
            }
            busy.value = true
            try {
                val t = api.exchangeCode(k.clientId, k.clientSecret, code)
                store.update {
                    it.copy(kroger = it.kroger.copy(
                        accessToken = t.accessToken, refreshToken = t.refreshToken,
                        expiresAt = t.expiresAt, pendingState = "",
                    ))
                }
                message.value = "Signed in to King Soopers"
            } catch (e: Exception) {
                message.value = e.message ?: "Sign-in failed"
            } finally {
                busy.value = false
            }
        }
    }

    fun signOut() = edit {
        it.copy(kroger = it.kroger.copy(accessToken = "", refreshToken = "", expiresAt = 0L))
    }

    val signedIn: Boolean get() = state.value.kroger.refreshToken.isNotEmpty() ||
        state.value.kroger.accessToken.isNotEmpty()

    /** Returns a valid user token, refreshing if needed, or null if sign-in is required. */
    private suspend fun userToken(): String? {
        val k = state.value.kroger
        if (k.accessToken.isNotEmpty() && System.currentTimeMillis() < k.expiresAt) return k.accessToken
        if (k.refreshToken.isEmpty()) return null
        return try {
            val t = api.refresh(k.clientId, k.clientSecret, k.refreshToken)
            store.update {
                it.copy(kroger = it.kroger.copy(
                    accessToken = t.accessToken, refreshToken = t.refreshToken, expiresAt = t.expiresAt,
                ))
            }
            t.accessToken
        } catch (e: Exception) {
            null
        }
    }

    /** Looks up King Soopers products for any Shop items that don't have one yet. */
    fun loadProducts() {
        if (!productsReady.isCompleted) {
            viewModelScope.launch { productsReady.await(); loadProducts() }
            return
        }
        val k = state.value.kroger
        if (k.store.id.isEmpty() || k.clientId.isBlank() || productsLoading.value != null) return
        val week = weekKey(state.value)
        if (productsStore != k.store.id || productsWeek != week) {
            products.value = emptyMap()
            productsStore = k.store.id
            productsWeek = week
        }
        val groups = shopGroups()
        // Items already looked up this week whose amount changed: redo the quantity here, no store search.
        val changed = groups.filter { g -> products.value[g.term]?.let { it.needText != g.need } == true }
        if (changed.isNotEmpty()) products.update { m ->
            m + changed.associate { g ->
                val l = m.getValue(g.term)
                val needAmount = Logic.needOf(g.items)
                // Lines added straight from a product (store meals, Add box) keep their own count the first time.
                val q = when {
                    l.needText.isEmpty() -> l.quantity
                    isExact(g) -> g.items.sumOf { it.qty }.toInt().coerceAtLeast(1)
                    else -> Logic.suggestQty(needAmount, l.product)
                }
                g.term to l.copy(needAmount = needAmount, needText = g.need, quantity = q)
            }
        }
        val todo = groups.filter { it.term !in products.value }
        if (todo.isEmpty()) return
        productsLoading.value = 0 to todo.size
        viewModelScope.launch {
            var ok = false
            try {
                val token = api.clientToken(k.clientId, k.clientSecret)
                val done = AtomicInteger(0)
                coroutineScope {
                    val gate = Semaphore(4)
                    todo.map { g ->
                        async {
                            gate.withPermit {
                                val line = lookup(token, k, g)
                                products.update { it + (g.term to line) }
                                productsLoading.value = done.incrementAndGet() to todo.size
                            }
                        }
                    }.awaitAll()
                }
                ok = true
            } catch (e: Exception) {
                message.value = e.message ?: "Could not look up King Soopers products"
            } finally {
                productsLoading.value = null
                refreshPicks = emptyMap()
            }
            // Items added while this was running get looked up next.
            if (ok && shopGroups().any { it.term !in products.value }) loadProducts()
        }
    }

    private suspend fun lookup(token: String, k: KrogerState, g: ShopGroup): CartLine {
        // Your pick, or else the product your receipts show you usually buy.
        val saved = refreshPicks[g.term] ?: k.choices["term:${g.term}"] ?: g.items.firstNotNullOfOrNull { k.choices[it.key] } ?: Receipts.usual(g.term)
        val search = saved?.search?.ifBlank { null } ?: Logic.baseExtra(g.term)
        val all = runCatching { api.searchProducts(token, k.store.id, search) }.getOrDefault(emptyList())
        // Leave out anything out of stock, not sold here, or not deliverable. For produce, the
        // fresh ones come first (never canned greens for a salad).
        val options = Logic.freshFirst(all.filter { it.available }, g.aisle)
        val remembered = saved?.let { c -> options.indexOfFirst { it.upc == c.upc } } ?: -1
        val note = if (saved != null && remembered < 0 && all.any { it.upc == saved.upc && !it.available }) {
            "Your usual (${saved.label}) isn't available this week"
        } else null
        val needAmount = Logic.needOf(g.items)
        val sel = if (remembered >= 0) remembered else 0
        return CartLine(
            term = g.term, search = search, options = options, selected = sel, needAmount = needAmount,
            note = note, needText = g.need,
            quantity = if (isExact(g)) g.items.sumOf { it.qty }.toInt().coerceAtLeast(1) else Logic.suggestQty(needAmount, options.getOrNull(sel)),
        )
    }

    /** Store-bought meals and sides are exact products: one per day or meal, whatever the package size says. */
    private fun isExact(g: ShopGroup) = g.items.isNotEmpty() && g.items.all { it.key.startsWith("meal:") || it.key.startsWith("side:") }

    /** First day of the current week (by the week's start day), e.g. "2026-10-27". */
    private fun weekKey(st: UserState): String =
        java.time.LocalDate.now().minusDays(((Logic.todayIndex() - st.weekStart + 7) % 7).toLong()).toString()

    /** Shop ⋮ menu: looks every item up at King Soopers again for today's prices, keeping your picks. */
    fun refreshProducts() {
        if (productsLoading.value != null) return
        refreshPicks = products.value.mapNotNull { (term, l) ->
            l.product?.let { p -> term to Choice(p.upc, p.title, if (l.search != l.term) l.search else "") }
        }.toMap()
        products.value = emptyMap()
        loadProducts()
    }

    fun updateLine(term: String, block: (CartLine) -> CartLine) {
        products.update { m -> m[term]?.let { m + (term to block(it)) } ?: m }
    }

    fun setQuantity(term: String, q: Int) = updateLine(term) { it.copy(quantity = q.coerceIn(1, 20)) }

    /** Takes an Extras item (snack, usual item or added item) off this week's list. */
    fun removeExtra(g: ShopGroup) = edit { s ->
        var out = s
        g.items.forEach { i ->
            out = when {
                i.key.startsWith("snack:") -> out.copy(snacks = out.snacks.filterNot { it.equals(i.name, true) }.toSet())
                i.key.startsWith("usual:") -> out.copy(pickedStaples = out.pickedStaples.filterNot { it.equals(i.name, true) }.toSet())
                i.key.startsWith("extra:") -> out.copy(extraItems = out.extraItems.filterNot { it.equals(i.name, true) })
                else -> out
            }
        }
        out
    }

    /** Your most-added extras: how many you've added, with a boost for recent buys. Top 12. */
    fun quickAdd(st: UserState = state.value): List<Pair<String, Bought>> {
        val now = System.currentTimeMillis()
        val day = 86_400_000.0
        return st.bought.entries
            .sortedByDescending { (_, b) -> b.count + 2.0 / (1.0 + (now - b.last) / (7 * day)) }
            .take(12)
            .map { it.key to it.value }
    }

    /** True if this extra is on this week's list (as a snack, usual item or added item). */
    fun onList(st: UserState, name: String): Boolean =
        st.extraItems.any { it.equals(name, true) } || st.snacks.any { it.equals(name, true) } ||
            st.pickedStaples.any { it.equals(name, true) }

    /**
     * Quick add: each tap adds another one as its own row ("Kool-Aid #2", "#3"…), so you can
     * pick a different product (flavor) for each. Remove extras from the list itself.
     */
    fun toggleQuickAdd(name: String) = edit { s ->
        var n = name
        var k = 2
        while (s.extraItems.any { it.equals(n, true) }) n = "$name #${k++}"
        s.copy(extraItems = s.extraItems + n)
    }

    /** How many rows of this Quick add item are on the list. */
    fun quickCount(st: UserState, name: String): Int =
        st.extraItems.count { Logic.baseExtra(it).equals(name, true) }

    /** Quick add long-press: takes one of this item off the list (the newest row). The chip stays. */
    fun removeOneQuickAdd(name: String) = edit { s ->
        val i = s.extraItems.indexOfLast { Logic.baseExtra(it).equals(name, true) }
        if (i < 0) s else s.copy(extraItems = s.extraItems.filterIndexed { j, _ -> j != i })
    }

    /** Puts every Quick add chip you removed back. */
    fun restoreQuickAdd() = edit { s -> s.copy(bought = s.quickRemoved + s.bought, quickRemoved = emptyMap()) }

    /** Searches King Soopers again for one item with your own words (e.g. "jasmine rice"). */
    fun researchLine(term: String, query: String) {
        val q = query.trim()
        val k = state.value.kroger
        if (q.isEmpty()) return
        updateLine(term) { it.copy(search = q, searching = true) }
        viewModelScope.launch {
            try {
                val token = api.clientToken(k.clientId, k.clientSecret)
                val options = api.searchProducts(token, k.store.id, q).filter { it.available }
                updateLine(term) {
                    it.copy(
                        options = options, selected = 0, searching = false, note = null,
                        quantity = Logic.suggestQty(it.needAmount, options.firstOrNull()),
                    )
                }
                if (options.isEmpty()) message.value = "Nothing available for delivery for \"$q\""
            } catch (e: Exception) {
                updateLine(term) { it.copy(searching = false) }
                message.value = e.message ?: "Could not search products"
            }
        }
    }

    /** Picks a different product and recalculates how many packages it needs. */
    fun selectProduct(term: String, n: Int) = updateLine(term) {
        it.copy(selected = n, note = null, quantity = Logic.suggestQty(it.needAmount, it.options.getOrNull(n)))
    }

    /** Lines that will go to the cart: not "Already have", with a product found. */
    // ---- Pantry -------------------------------------------------------------------

    /** Every ingredient name the recipes use, for matching pantry products ("thyme"). */
    private val knownTerms: Set<String> by lazy {
        (bundle.recipes.flatMap { it.ingredients } + bundle.sides.flatMap { it.ingredients })
            .map { Logic.searchTerm(it.name) }.toSet()
    }

    fun pantryItem(st: UserState, term: String): PantryItem? =
        st.pantry.firstOrNull { it.term == term } ?: st.pantry.firstOrNull { Pantry.covers(it, term) }

    /** How much of a shopping-list group the week needs, in the pantry item's measure (null = can't tell). */
    private fun need(item: PantryItem, g: ShopGroup): Double? {
        var total = 0.0
        for (i in g.items) total += Pantry.usage(item, i.qty, i.unit) ?: return null
        return total
    }

    enum class PantryStatus { COVERED, LOW, EXPIRED }

    /** Past its date and you haven't said you're fine using it. */
    fun isExpired(item: PantryItem): Boolean =
        !item.useAnyway && Pantry.freshness(item) == Pantry.Fresh.EXPIRED

    /** Ingredients on a recipe page that are past their date in the pantry: term -> label. */
    fun expiredTerms(st: UserState): Map<String, String> =
        st.pantry.filter { isExpired(it) }.flatMap { p ->
            val label = if (Pantry.isSpice(p)) "may be weak" else "check date"
            listOf(p.term to label, Logic.searchTerm(p.term) to label)
        }.toMap()

    /** Keep using an item past its date (or stop). */
    fun setUseAnyway(term: String, on: Boolean) = edit { s ->
        s.copy(pantry = s.pantry.map { if (Pantry.covers(it, term)) it.copy(useAnyway = on) else it })
    }

    /** Whether the pantry covers this item for the week, is short, or doesn't have it (null). */
    fun pantryStatus(st: UserState, g: ShopGroup): PantryStatus? {
        if (g.aisle == EXTRAS) return null
        val item = pantryItem(st, g.term) ?: return null
        if (isExpired(item)) return PantryStatus.EXPIRED
        // What's set aside for a kept meal isn't there for the others.
        val held = heldItems(st)[g.term]?.let { need(item, g.copy(items = it)) } ?: 0.0
        val n = need(item, g)?.plus(held)
        val enough = if (n != null && item.measure != "") item.left + 1e-6 >= n else !Pantry.isLow(item)
        return if (enough) PantryStatus.COVERED else PantryStatus.LOW
    }

    /** Goes in "Already have": you said so, or the pantry has enough (unless you chose to buy it anyway). */
    fun isHave(st: UserState, g: ShopGroup): Boolean =
        g.term in st.haveTerms || (Pantry.alwaysHave(g.term) && g.term !in st.pantryBuy) ||
            (g.term !in st.pantryBuy && (pantryStatus(st, g) == PantryStatus.COVERED || freezerCovers(st, g)))

    fun togglePantryBuy(term: String) = edit { s ->
        s.copy(pantryBuy = if (term in s.pantryBuy) s.pantryBuy - term else s.pantryBuy + term)
    }

    /** A new pantry item from a product name and size (full, on its guessed shelf). */
    fun pantryDraft(title: String, size: String = "", upc: String = "", shelf: String? = null): PantryItem {
        val term = Pantry.termFor(title, knownTerms)
        val (guessShelf, kind) = Pantry.classify(term + " " + title) ?: ("dry" to "box")
        val (measure, full) = Pantry.measureFor(term + " " + title, kind, size)
        return PantryItem(
            id = java.util.UUID.randomUUID().toString(), name = title.trim(), term = term,
            shelf = shelf ?: guessShelf, kind = kind, upc = upc, size = size,
            measure = measure, full = full, left = full, addedAt = System.currentTimeMillis(),
            dateKind = if ((shelf ?: guessShelf) == "spices") "biub" else "best",
        )
    }

    /** Adds or updates a pantry item. */
    fun savePantryItem(item: PantryItem) = edit { s ->
        val exists = s.pantry.any { it.id == item.id }
        val old = s.pantry.firstOrNull { it.id == item.id }
        var saved = if (item.addedAt == 0L) item.copy(addedAt = System.currentTimeMillis()) else item
        // A new date (or "Just bought") means it's fresh again: stop the "use anyway".
        if (old != null && (old.bestBy != saved.bestBy || old.dateKind != saved.dateKind || old.addedAt != saved.addedAt)) {
            saved = saved.copy(useAnyway = false)
        }
        s.copy(pantry = if (exists) s.pantry.map { if (it.id == item.id) saved else it } else s.pantry + saved)
    }

    fun removePantryItem(id: String) = edit { s -> s.copy(pantry = s.pantry.filterNot { it.id == id }) }

    /** What the week's meals used, taken out of the pantry (on Finish week). */
    private fun usedUp(s: UserState): List<PantryItem> {
        val used = Logic.shopList(s.week, s.sides, recipes(s), sideMap, s.servings, s.sideSize, s.doubled)
            .groupBy { Logic.searchTerm(it.name) }
        return s.pantry.map { found ->
            val items = used[found.term] ?: used[Logic.searchTerm(found.term)] ?: return@map found
            // A plain jar (level only) starts being measured once its size can be turned into teaspoons.
            val item = if (found.measure != "") found else {
                val (m, full) = Pantry.measureFor(found.term + " " + found.name, found.kind, found.size, found.cupOz)
                if (m == Pantry.TSP) found.copy(measure = m, full = full, left = found.level * full) else return@map found
            }
            var total = 0.0
            for (i in items) total += Pantry.usage(item, i.qty, i.unit) ?: 0.0
            item.copy(left = (item.left - total).coerceAtLeast(0.0))
        }
    }

    /**
     * Finish week: what's left of bagged produce (potatoes), butter and eggs goes in the Kitchen —
     * the package size from King Soopers (5 lb, 4 sticks, 12 eggs) minus what the meals used,
     * if at least ½ lb, ¼ stick or 1 egg is left.
     */
    private fun binAfterWeek(s: UserState, pantry: List<PantryItem>): List<PantryItem> {
        val out = pantry.toMutableList()
        val now = System.currentTimeMillis()
        for (g in shopGroups(s)) {
            val butter = Pantry.isButter(g.term)
            val egg = Pantry.isEgg(g.term)
            if (!(Pantry.isBinProduce(g.term) || butter || egg) || g.term in s.haveTerms) continue
            val probe = PantryItem("", g.term, g.term, if (butter || egg) "fridge" else "produce", if (butter || egg) "box" else "bag",
                measure = if (egg) Pantry.EGG else if (butter) Pantry.STICK else Pantry.LB)
            val need = g.items.sumOf { Pantry.usage(probe, it.qty, it.unit) ?: 0.0 }
            if (need <= 0) continue
            val before = s.pantry.firstOrNull { it.term == g.term }?.left ?: 0.0
            val buy = need - before
            if (buy <= 1e-6) continue // the bin covered it (already taken out above)
            val size = products.value[g.term]?.product?.size.orEmpty()
            val bag = when {
                egg -> Pantry.sizeEggs(size) ?: 12.0
                butter -> Pantry.sizeSticks(size) ?: 4.0
                else -> Pantry.sizeLb(size) ?: 5.0
            }
            val bags = kotlin.math.ceil(buy / bag - 1e-6).coerceAtLeast(1.0)
            // Eggs are whole; everything else rounds to quarters.
            val leftover = if (egg) Math.floor(bags * bag - buy + 1e-6) else Math.round((bags * bag - buy) * 4) / 4.0
            // Potatoes under ½ lb aren't worth logging; butter keeps quarter sticks; eggs need at least 1.
            if (leftover < (if (egg) 1.0 else if (butter) 0.25 else 0.5)) continue
            val i = out.indexOfFirst { it.term == g.term }
            if (i >= 0) {
                val cur = out[i]
                val left = cur.left + leftover
                out[i] = cur.copy(left = left, full = maxOf(cur.full, bag, left), addedAt = now)
            } else {
                out += PantryItem(
                    java.util.UUID.randomUUID().toString(), g.term.replaceFirstChar { it.uppercase() }, g.term,
                    shelf = probe.shelf, kind = probe.kind, measure = probe.measure, full = bag, left = leftover, addedAt = now,
                )
            }
        }
        return out
    }

    /** Pantry items bought through the cart are refilled; new pantry-type items are added. */
    private fun refilled(pantry: List<PantryItem>, lines: List<CartLine>): List<PantryItem> {
        val out = pantry.toMutableList()
        for (l in lines) {
            val p = l.product ?: continue
            // Potatoes and butter are logged on Finish week instead (what's left of the package).
            if (Pantry.loggedLeftovers(l.term + " " + p.title)) continue
            val i = out.indexOfFirst { it.term == l.term || (p.upc.isNotEmpty() && it.upc == p.upc) }
            if (i >= 0) {
                val cur = out[i]
                out[i] = if (cur.measure == "") {
                    cur.copy(left = cur.full, upc = p.upc, size = p.size.ifBlank { cur.size }, addedAt = System.currentTimeMillis(), bestBy = 0L, useAnyway = false)
                } else {
                    val (m, pack) = Pantry.measureFor(cur.term + " " + p.title, cur.kind, p.size, cur.cupOz)
                    val add = (if (m == cur.measure) pack else cur.full) * l.quantity
                    val left = cur.left + add
                    cur.copy(
                        left = left, full = maxOf(cur.full, left), upc = p.upc, size = p.size.ifBlank { cur.size },
                        addedAt = System.currentTimeMillis(), bestBy = 0L,
                    )
                }
            } else if (Pantry.classify(l.term + " " + p.title) != null) {
                val d = pantryDraft(p.title, p.size, p.upc)
                out += d.copy(term = l.term, left = d.full * l.quantity, full = d.full * maxOf(1, l.quantity))
            }
        }
        return out
    }

    /** Looks up a scanned barcode: King Soopers first, then Open Food Facts. */
    suspend fun lookupBarcode(code: String): Product? {
        val digits = code.filter { it.isDigit() }
        if (digits.isEmpty()) return null
        val k = state.value.kroger
        // Kroger product ids are the UPC without its check digit, padded to 13.
        val ids = listOf(digits.dropLast(1).padStart(13, '0'), digits.padStart(13, '0')).distinct()
        if (k.clientId.isNotBlank() && k.store.id.isNotEmpty()) {
            runCatching { api.productsById(appToken(k), k.store.id, ids) }.getOrNull()?.firstOrNull()?.let { return it }
        }
        return runCatching { OpenFoodFacts.lookup(digits) }.getOrNull()
    }

    // ---- Backup -------------------------------------------------------------------

    /** Everything in the app as one file (sign-in tokens left out). */
    fun backupText(): String {
        val s = state.value
        return store.toJson(
            s.copy(
                kroger = s.kroger.copy(accessToken = "", refreshToken = "", expiresAt = 0L, pendingState = ""),
                timers = emptyMap(),
                timerStarts = emptyMap(),
            ),
        )
    }

    /** Replaces everything with a backup file. Returns false if it isn't a backup. */
    fun restoreBackup(text: String): Boolean {
        val restored = runCatching { store.fromJson(text) }.getOrNull() ?: return false
        viewModelScope.launch { store.update { restored } }
        message.value = "Backup restored"
        return true
    }

    fun setSaleMin(v: Double) = edit { it.copy(saleMin = v) }

    fun setBudgetMax(v: Double) = edit { it.copy(budgetMax = v) }

    /** What a meal costs: [total] to buy, and [saved] by what you already have (pantry, Already have). */
    /** One shopping item's price for a meal; [have] = you already have it; [note] e.g. "≈3 lb pack". */
    data class PriceLine(val cost: Double, val have: Boolean, val note: String = "", val zone: String? = null)

    /** Where you keep what covers a shopping item: "freezer", "fridge", "produce" or "pantry" (null if you don't have it). */
    fun haveZone(st: UserState, term: String): String? = when {
        freezerFor(st, term) != null -> "freezer"
        else -> pantryItem(st, term)?.let { zoneOf(it.shelf) }
    }

    data class MealCost(
        val total: Double,
        val saved: Double,
        /** Price per shopping item (by store search term). */
        val lines: Map<String, PriceLine> = emptyMap(),
    )

    private val costCache = HashMap<List<Any?>, MealCost?>()

    /** A meat pack worked out for a shopping item: how many packs, what's left, and the price. */
    data class MeatPack(
        val pack: Packs.Pack, val packs: Int, val cost: Double, val leftoverLb: Double, val key: String,
        /** For cuts cooked whole: pieces per pack, whether you set it, and pieces left over. */
        val perPack: Int = 0, val perPackYours: Boolean = false, val leftoverPieces: Int = 0, val cut: String? = null,
    )

    /**
     * Whole-pack price for meat sold by the pound, for [needLb]. Uses the sale price, then the
     * King Soopers product, then a typical price. Null if this isn't meat sold by weight.
     */
    fun meatPack(st: UserState, term: String, needLb: Double, product: Product?, sale: SaleItem?, pieces: Double = 0.0): MeatPack? {
        val cut = Packs.wholeCut(term, st.wholeCuts)
        if (cut != null && pieces > 0) return piecePack(st, term, cut, pieces, product, sale)
        if (needLb <= 0 || !Packs.weighed(term)) return null
        val title = sale?.title ?: product?.title
        val size = sale?.size ?: product?.size
        val upc = product?.upc.orEmpty()
        val key = if (upc.isNotEmpty()) upc else "term:$term"
        val yours = st.packWeights[key] ?: st.packWeights["term:$term"]
        val listed = Packs.packFor(term, title, size, yours)
        var price = sale?.promo ?: product?.let { it.promo ?: it.price } ?: Prices.perLb(term) ?: return null
        val ground = Packs.isGround(term)
        // Ground meat: 1 lb packs (unless you set a size). A bigger listed pack is priced per pound.
        val pack = if (ground && yours == null) {
            if (!listed.perLb && listed.lb > 1.05) price /= listed.lb
            Packs.Pack(1.0, true, listed.source)
        } else listed
        // Typical prices are per pound, so a fixed-size pack still costs weight × price.
        val p = if (sale == null && product == null) pack.copy(perLb = true) else pack
        val (packs, cost) = Packs.cost(needLb, price, p)
        // Ground meat is used up completely: no leftovers.
        val leftover = if (ground) 0.0 else (packs * p.lb - needLb).coerceAtLeast(0.0)
        return MeatPack(p, packs, cost, leftover, key)
    }

    /** Whole cuts: how many packs for [pieces], priced by the pack. */
    private fun piecePack(st: UserState, term: String, cut: String, pieces: Double, product: Product?, sale: SaleItem?): MeatPack? {
        val title = sale?.title ?: product?.title
        val size = sale?.size ?: product?.size
        val upc = product?.upc.orEmpty()
        val key = if (upc.isNotEmpty()) upc else "term:$term"
        val pack = Packs.packFor(term, title, size, st.packWeights[key] ?: st.packWeights["term:$term"])
        val yoursCount = st.packCounts[key] ?: st.packCounts["term:$term"]
        val perPack = yoursCount ?: Math.round(pack.lb / Packs.pieceLb(cut)).toInt().coerceAtLeast(1)
        val price = sale?.promo ?: product?.let { it.promo ?: it.price } ?: Prices.perLb(term) ?: return null
        val p = if (sale == null && product == null) pack.copy(perLb = true) else pack
        val need = kotlin.math.ceil(pieces - 1e-6).toInt().coerceAtLeast(1)
        val packs = ((need + perPack - 1) / perPack).coerceAtLeast(1)
        val cost = packs * (if (p.perLb) p.lb * price else price)
        return MeatPack(p, packs, cost, 0.0, key, perPack, yoursCount != null, packs * perPack - need, cut)
    }

    fun setPackCount(key: String, n: Int?) = edit { s ->
        s.copy(packCounts = if (n == null || n <= 0) s.packCounts - key else s.packCounts + (key to n))
    }

    // ---- Freezer -------------------------------------------------------------------

    /** How much of a shopping item the week needs: pieces for whole cuts, else pounds. */
    fun meatNeed(st: UserState, term: String, items: List<ShopItem>): Double =
        if (Packs.wholeCut(term, st.wholeCuts) != null) items.filter { it.unit == "" }.sumOf { it.qty }
        else Logic.needOf(items).lb

    fun freezerFor(st: UserState, term: String): FreezerItem? {
        val saved = savedForQuick(st)
        return st.freezer.firstOrNull { it.term == term && it.id !in saved }
    }

    /** What's in the freezer after setting aside what kept meals need (null if nothing is). */
    fun freezerFree(st: UserState, term: String): FreezerItem? {
        val f = freezerFor(st, term) ?: return null
        val held = heldItems(st)[term]?.let { meatNeed(st, term, it) } ?: return f
        // No weight to go by (bacon, sausage): the bag is the kept meal's.
        if (held <= 0) return null
        val left = f.amount() - held
        if (left <= 1e-6) return null
        return if (f.byCount) f.copy(count = Math.round(left).toInt()) else f.copy(lb = left)
    }

    /** Freezer bags set aside for a typed-in meal; recipes don't use those. */
    private fun savedForQuick(st: UserState): Set<String> = st.quickFreezer.filterKeys { it in st.week }.values.toSet()

    private fun frozenDay(at: Long): java.time.LocalDate =
        java.time.Instant.ofEpochMilli(at).atZone(java.time.ZoneId.systemDefault()).toLocalDate()

    /** The date each planned meal is on this week (extra meals without a day are left out). */
    private fun mealDates(st: UserState): Map<Int, java.time.LocalDate> {
        val plan = Logic.dayPlan(st)
        return st.week.mapNotNull { id -> plan.dayOf(id)?.let { id to Kept.dateOf(st, it, id) } }.toMap()
    }

    /** What these meals use, by shopping item. */
    private fun itemsOf(st: UserState, ids: List<Int>): Map<String, List<ShopItem>> =
        Logic.shopList(ids, st.sides.filterKeys { it in ids }, recipes(st), sideMap, st.servings, st.sideSize, st.doubled)
            .groupBy { Logic.searchTerm(it.name) }

    /** True when the freezer has all the week needs of this item. */
    fun freezerCovers(st: UserState, g: ShopGroup): Boolean {
        val f = freezerFree(st, g.term) ?: return false
        val need = meatNeed(st, g.term, g.items)
        return need > 0 && f.amount() + 1e-6 >= need
    }

    fun saveFreezerItem(item: FreezerItem) = edit { s ->
        val exists = s.freezer.any { it.id == item.id }
        s.copy(freezer = if (exists) s.freezer.map { if (it.id == item.id) item else it } else s.freezer + item)
    }

    fun removeFreezerItem(id: String) = edit { s ->
        val term = s.freezer.firstOrNull { it.id == id }?.term
        s.copy(freezer = s.freezer.filterNot { it.id == id }, frozenBought = if (term == null) s.frozenBought else s.frozenBought - term)
    }

    /**
     * Meat from this week's shopping that isn't in the freezer yet, with about how much you have:
     * what's on the receipt first, then the rest of the meat this week's meals use.
     */
    fun freezeChoices(now0: UserState): List<FreezeChoice> {
        // Meals kept from last week count too: their meat may still be in the fridge.
        val st = now0.copy(kept = emptyMap(), keptStore = emptySet(), keptBuy = emptySet())
        val groups = shopGroups(st).associateBy { it.term }
        val lines = st.receipt?.lines.orEmpty().filter { FreezeMeat.isMeat(it.term, it.aisle) }.associateBy { it.term }
        val planned = groups.values.filter { FreezeMeat.isMeat(it.term, it.aisle) && !freezerCovers(st, it) }.map { it.term }
        val all = recipes(st)
        val dates = mealDates(now0)
        val today = java.time.LocalDate.now()
        val used = st.week.associateWith { itemsOf(st, listOf(it)) }
        val now = System.currentTimeMillis()
        return (lines.keys + planned).filter { it !in st.frozenBought }.map { term ->
            val (packs, byCount) = boughtMeat(st, term, groups[term], lines[term])
            // Less what this week's earlier meals already used.
            val gone = used.filterKeys { id -> dates[id]?.isBefore(today) == true }.values.sumOf { m -> m[term]?.let { meatNeed(st, term, it) } ?: 0.0 }
            val amount = if (Packs.weighed(term) || !byCount) packs - gone else packs
            FreezeChoice(
                FreezerItem(
                    java.util.UUID.randomUUID().toString(), term, term.replaceFirstChar { it.uppercase() },
                    count = if (byCount) Math.round(amount).toInt().coerceAtLeast(1) else 0,
                    lb = if (byCount) 0.0 else (Math.round(amount * 4) / 4.0).coerceAtLeast(0.25),
                    frozenAt = now, byCount = byCount,
                ),
                meals = st.week.filter { term in used.getValue(it) }.mapNotNull { id -> all[id]?.let { r -> FreezeMeal(dates[id], r.name) } }
                    .sortedBy { it.date ?: java.time.LocalDate.MAX },
                bought = st.receipt == null || term in lines,
            )
        }
    }

    /** Meat these meals use that isn't in the freezer yet (for the note on Finish week). */
    fun keptMeatToFreeze(st: UserState, ids: Set<Int>): List<String> =
        itemsOf(st, st.week.filter { it in ids && it !in st.quickFreezer })
            .filter { (term, l) -> FreezeMeat.isMeat(term, l.first().aisle) && freezerFor(st, term) == null }.keys.toList()

    /** How much of a meat you bought, and whether it's counted by the piece: whole packs, as on the receipt when there is one. */
    private fun boughtMeat(st: UserState, term: String, g: ShopGroup?, line: ReceiptLine?): Pair<Double, Boolean> {
        val cut = Packs.wholeCut(term, st.wholeCuts)
        val need = g?.let { meatNeed(st, term, it.items) } ?: 0.0
        val p = products.value[term]?.product
        val upc = line?.upc ?: p?.upc.orEmpty()
        val yours = st.packWeights[upc] ?: st.packWeights["term:$term"]
        val size = line?.size ?: p?.size
        if (Packs.weighed(term)) {
            val pack = Packs.packFor(term, line?.title ?: p?.title, size, yours)
            val perPack = if (cut == null) pack.lb
            else (st.packCounts[upc] ?: st.packCounts["term:$term"] ?: Math.round(pack.lb / Packs.pieceLb(cut)).toInt().coerceAtLeast(1)).toDouble()
            val packs = line?.quantity ?: kotlin.math.ceil(need / perPack - 1e-6).toInt().coerceAtLeast(1)
            return packs * perPack to (cut != null)
        }
        // Sausage, bacon...: the package's weight, else what the meals need, else count the packs.
        val lb = size?.let { Pantry.sizeLb(it) }?.takeIf { it > 0 }
        val packs = line?.quantity ?: lb?.let { kotlin.math.ceil(need / it - 1e-6).toInt() }?.coerceAtLeast(1) ?: 1
        return when {
            lb != null -> packs * lb to false
            need > 0 -> need to false
            else -> packs.toDouble() to true
        }
    }

    /** Puts meat from this week's shopping in the freezer, so the thaw reminders go off for the meals that use it. */
    fun freezeMeat(items: List<FreezerItem>) {
        edit { s ->
            val saved = savedForQuick(s)
            s.copy(
                freezer = items.fold(s.freezer) { l, f -> FreezeMeat.putIn(l, f, saved) },
                frozenBought = s.frozenBought + items.associate { it.term to it.amount() },
            )
        }
        message.value = "Added to your freezer: " + items.joinToString(", ") { it.name.lowercase() }
    }

    /**
     * Finish week: take what the meals used out of the freezer, then put leftover meat in:
     * every leftover piece for cuts cooked whole, or more than 1 lb for meat by weight.
     */
    private fun freezerAfterWeek(s: UserState, keptFood: Set<String> = emptySet()): List<FreezerItem> {
        val out = s.freezer.toMutableList()
        val now = System.currentTimeMillis()
        val sales = salesCache(s)
        val saved = savedForQuick(s)
        val plan = Logic.dayPlan(s)
        for (g in shopGroups(s)) {
            val i = out.indexOfFirst { it.term == g.term && it.id !in saved }
            // Frozen partway through the week: only the meals from that day on came out of it.
            val need = if (i >= 0 && g.term in s.frozenBought && out[i].frozenAt > 0) {
                // By day of the week, since Finish week is often tapped after the week is over.
                val day = Logic.dayRank(frozenDay(out[i].frozenAt).dayOfWeek.value - 1, s.weekStart)
                // Frozen right after finishing the last week early: days before that finish came a week later.
                val from = Kept.cookedFrom(s, frozenDay(out[i].frozenAt))
                itemsOf(s, s.week.filter { id -> plan.dayOf(id)?.let { Logic.dayRank(it, s.weekStart) in from until day } != true })[g.term]?.let { meatNeed(s, g.term, it) } ?: 0.0
            } else meatNeed(s, g.term, g.items)
            if (!Packs.weighed(g.term)) {
                // Sausage, bacon...: take out what the meals needed, or the whole bag when that isn't known.
                // (unless a meal kept for next week needs that bag)
                if (i >= 0 && !(g.term in keptFood && (out[i].byCount || need <= 0))) out[i] = if (out[i].byCount || need <= 0) out[i].copy(count = 0, lb = 0.0) else out[i].copy(lb = (out[i].lb - need).coerceAtLeast(0.0))
                continue
            }
            if (g.term in s.haveTerms && g.term !in s.frozenBought) continue
            val cut = Packs.wholeCut(g.term, s.wholeCuts)
            if (need <= 0) continue
            val have = if (i >= 0) out[i].amount() else 0.0
            val used = minOf(have, need)
            if (i >= 0) {
                val left = have - used
                out[i] = if (out[i].byCount) out[i].copy(count = Math.round(left).toInt()) else out[i].copy(lb = left)
            }
            val buy = need - used
            // You already said how much of this week's pack was frozen, so nothing more goes in.
            if (buy <= 1e-6 || g.term in s.frozenBought) continue
            val sale = sales.options[g.term]?.minByOrNull { it.promo }
            val m = meatPack(s, g.term, if (cut == null) buy else 0.0, products.value[g.term]?.product, sale, if (cut != null) buy else 0.0) ?: continue
            val extra = if (cut != null) m.leftoverPieces.toDouble() else m.leftoverLb
            val keep = if (cut != null) extra >= 1 else extra > 1.0
            if (!keep) continue
            val j = out.indexOfFirst { it.term == g.term && it.id !in saved }
            if (j >= 0) {
                val f = out[j]
                out[j] = if (f.byCount) f.copy(count = f.count + Math.round(extra).toInt())
                else f.copy(lb = f.lb + extra)
            } else {
                out += FreezerItem(
                    java.util.UUID.randomUUID().toString(), g.term, g.term.replaceFirstChar { it.uppercase() },
                    count = if (cut != null) Math.round(extra).toInt() else 0,
                    lb = if (cut == null) Math.round(extra * 4) / 4.0 else 0.0,
                    frozenAt = now, byCount = cut != null,
                )
            }
        }
        return out.filter { it.amount() > 0.01 }
    }

    fun setPackWeight(key: String, lb: Double?) = edit { s ->
        s.copy(packWeights = if (lb == null || lb <= 0) s.packWeights - key else s.packWeights + (key to lb))
    }

    /** Cost to make a meal for your Cooking for number, with its side once it's in your week. */
    fun mealCost(st: UserState, r: Recipe): MealCost? {
        val side = if (r.id in st.week) st.sides[r.id] else null
        val prods = products.value
        val sales = salesCache(st)
        val key = listOf(
            r.id, r.ingredients.hashCode(), side, st.servings, st.pantry, st.haveTerms, prods.size,
            sales.day, sales.options.size, st.packWeights, if (r.id in st.week) st.week else null, st.sides,
            st.freezer, st.frozenBought, st.quickFreezer, st.wholeCuts, st.packCounts, st.usedAll, st.days, st.pantryBuy, st.sideSize, st.doubled,
            st.kept, st.keptBuy,
        )
        if (costCache.size > 2000) costCache.clear()
        return costCache.getOrPut(key) {
            val items = Logic.shopList(listOf(r.id), side?.let { mapOf(r.id to it) } ?: emptyMap(), mapOf(r.id to r), sideMap, st.servings, st.sideSize, st.doubled)
            // Meat in planned meals shares packs across the week, so we need the week's totals too.
            // A kept meal has its own, already bought; the other meals share without it.
            val isKept = r.id in st.week && r.id in st.kept
            val held = if (isKept) heldItems(st) else emptyMap()
            val together = if (isKept) listOf(r.id) else st.week.filter { it !in st.kept }
            val weekItems = if (r.id in st.week) Logic.shopList(together, st.sides, recipes(st), sideMap, st.servings, st.sideSize, st.doubled)
                .groupBy { Logic.searchTerm(it.name) } else emptyMap()
            var total = 0.0
            var saved = 0.0
            var known = 0
            val lines = mutableMapOf<String, PriceLine>()
            // Sale prices found for "On sale this week" win over everything else.
            val onSale = Sales.lines(r, st.servings, sales, r.id in st.doubled).associateBy { it.term }
            // Shared with an earlier meal this week (or left over from one): already paid for.
            val shares = if (r.id in st.week) weekShares(st) else emptyMap()
            val leftover = if (r.id !in st.week) weekLeftovers(st).map { it.term }.toSet() else emptySet()
            items.groupBy { Logic.searchTerm(it.name) }.forEach { (term, list) ->
                val sale = onSale[term]?.sale
                val cut = Packs.wholeCut(term, st.wholeCuts)
                val need = meatNeed(st, term, list) // pieces for whole cuts, else lb
                var fromFreezer = false
                val meat = if (need > 0 && Packs.weighed(term)) {
                    val weekNeed = weekItems[term]?.let { meatNeed(st, term, it) }?.takeIf { it > need } ?: need
                    // Meat you bought this week and froze still costs what you paid.
                    val all = freezerFor(st, term)?.amount() ?: 0.0
                    val free = if (isKept) all else freezerFree(st, term)?.amount() ?: 0.0
                    val frozen = minOf(free, all - (st.frozenBought[term] ?: 0.0)).coerceAtLeast(0.0)
                    val buy = (weekNeed - frozen).coerceAtLeast(0.0)
                    fromFreezer = buy <= 1e-6
                    // Price what you'd still buy (or, if the freezer covers it, what it would have cost).
                    val amount = if (fromFreezer) weekNeed else buy
                    meatPack(st, term, if (cut == null) amount else 0.0, prods[term]?.product, sale, if (cut != null) amount else 0.0)?.let { m ->
                        val note = when {
                            fromFreezer -> "from the freezer"
                            else -> (if (weekNeed > need) "share of " else "") + Packs.label(m.pack) +
                                (m.cut?.let { " · ${m.perPack} ${Packs.pieceWord(it, m.perPack)}" } ?: "") +
                                (if (frozen > 0) " · rest from freezer" else "")
                        }
                        // This meal's share of the pack(s) bought for the week; from the freezer, just what it uses.
                        val held = m.packs * (if (m.cut != null) m.perPack.toDouble() else m.pack.lb)
                        Triple(if (fromFreezer && held > 0) m.cost * (need / held).coerceAtMost(1.0) else m.cost * need / weekNeed, note, m)
                    }
                } else null
                var c = meat?.first
                    ?: onSale[term]?.let { it.sale.promo * it.packages }
                    ?: Prices.cost(term + " " + list.first().name, list, prods[term]?.product)
                    ?: return@forEach
                var reuseNote = ""
                if (meat == null) {
                    val sh = shares[term]
                    val weekList = weekItems[term]
                    if (sh != null && weekList != null && sh.meals.size > 1) {
                        // Shared this week: the package(s) bought for the week, split by how much each meal uses.
                        val name = term + " " + list.first().name
                        val mealBase = Prices.cost(name, list, prods[term]?.product)
                        val weekBase = Prices.cost(name, weekList, prods[term]?.product)
                        val weekCost = if (mealBase != null && weekBase != null && mealBase > 0) c * weekBase / mealBase else c
                        c = weekCost * shareOf(list, weekList, sh.meals.size)
                        val size = sh.pack ?: Prices.packGrams(name)?.let { "${Logic.fmt(Math.round(it / 28.35).toDouble())} oz" }
                        reuseNote = "share of " + (size?.let { "$it pkg" } ?: "package")
                    } else if (term in leftover) {
                        c = 0.0
                        reuseNote = "♻️ left over this week"
                    }
                }
                known++
                // Planned meals: the Kitchen has to cover the whole week's amount, same as the Shop list
                // (2 lb of potatoes left doesn't cover this meal if another meal needs them too).
                val g = ShopGroup(term, weekItems[term] ?: list, list.first().aisle, emptyList())
                // A spice past its date is still yours (just "may be weak").
                val weakSpice = pantryItem(st, term)?.let { Pantry.isSpice(it) && isExpired(it) && term !in st.pantryBuy } == true
                val paidFor = term in st.frozenBought && term !in st.haveTerms && !fromFreezer
                // Kept from last week: bought then, so it costs nothing now.
                val keptHave = term in held
                val have = keptHave || (isHave(st, g) && !paidFor) || fromFreezer || weakSpice
                // What you have saves only what this meal uses of it (½ tsp of thyme, not the jar).
                if (have) saved += if (fromFreezer) c else Prices.usedValue(term + " " + list.first().name, list, prods[term]?.product, c)
                else total += c
                lines[term] = PriceLine(c, have, if (keptHave && !fromFreezer) "already bought" else meat?.second ?: reuseNote, if (fromFreezer) "freezer" else haveZone(st, term))
            }
            if (known == 0) null else MealCost(total, saved, lines)
        }
    }

    /** This meal's part of the week's amount (by weight when it can tell, else an even split). */
    private fun shareOf(meal: List<ShopItem>, week: List<ShopItem>, meals: Int): Double {
        fun grams(l: List<ShopItem>) = l.mapNotNull { Nutrition.grams(Ingredient(it.qty, it.unit, it.name)) }.sum()
        val m = grams(meal)
        val w = grams(week)
        if (m > 0 && w > 0) return (m / w).coerceIn(0.0, 1.0)
        val mq = meal.sumOf { it.qty }
        val wq = week.sumOf { it.qty }
        if (mq > 0 && wq > 0 && meal.all { it.unit == meal.first().unit } && week.all { it.unit == meal.first().unit }) return (mq / wq).coerceIn(0.0, 1.0)
        return 1.0 / meals
    }

    /** Pack details for a meat item on the Shop list: what's still to buy after the freezer. */
    fun shopPack(st: UserState, g: ShopGroup): MeatPack? {
        val cut = Packs.wholeCut(g.term, st.wholeCuts)
        val need = meatNeed(st, g.term, g.items)
        val buy = (need - (freezerFree(st, g.term)?.amount() ?: 0.0)).coerceAtLeast(0.0)
        if (buy <= 1e-6) return null
        val sale = salesCache(st).options[g.term]?.minByOrNull { it.promo }
        return meatPack(st, g.term, if (cut == null) buy else 0.0, products.value[g.term]?.product, sale, if (cut != null) buy else 0.0)
    }

    fun isBudget(st: UserState, r: Recipe): Boolean = mealCost(st, r)?.let { it.total <= st.budgetMax } ?: false

    fun cartLines(st: UserState = state.value): List<CartLine> {
        val m = products.value
        val sent = st.receipt?.terms.orEmpty()
        return shopGroups(st).filter { !isHave(st, it) && it.term !in sent }.mapNotNull { g -> m[g.term]?.takeIf { it.product != null } }
    }

    /** Cart lines that would also top up (or start) a Kitchen item; the pop-up on "Add to cart" lists these. */
    fun kitchenCandidates(st: UserState = state.value): List<CartLine> = cartLines(st).filter { l ->
        val p = l.product ?: return@filter false
        !Pantry.loggedLeftovers(l.term + " " + p.title) &&
            (st.pantry.any { it.term == l.term || (p.upc.isNotEmpty() && it.upc == p.upc) } ||
                Pantry.classify(l.term + " " + p.title) != null)
    }

    private fun inKitchen(s: UserState, l: CartLine): Boolean {
        val upc = l.product?.upc.orEmpty()
        return s.pantry.any { it.term == l.term || (upc.isNotEmpty() && it.upc == upc) }
    }

    /** Of these cart lines, the ones you skipped before and don't already have in the Kitchen: they start unticked. */
    fun kitchenSkipped(st: UserState, lines: List<CartLine>): Set<String> =
        lines.filter { it.term in st.skipKitchen && !inKitchen(st, it) }.map { it.term }.toSet()

    /** Remembers what you left out of the Kitchen (items it doesn't have yet) and forgets the ones you ticked. */
    fun rememberKitchenChoices(shown: List<CartLine>, off: Set<String>) = edit { s ->
        val newlySkipped = shown.filter { it.term in off && !inKitchen(s, it) }.map { it.term }
        s.copy(skipKitchen = (s.skipKitchen - shown.map { it.term }.toSet()) + newlySkipped)
    }

    /** Sends the chosen products to your King Soopers cart; [kitchenTerms] are the ones to also put in the Kitchen. */
    fun confirmAddToCart(kitchenTerms: Set<String> = emptySet()) {
        val chosen = cartLines()
        if (chosen.isEmpty()) {
            message.value = "Nothing to add yet"
            return
        }
        viewModelScope.launch {
            busy.value = true
            try {
                val token = userToken()
                if (token == null) {
                    message.value = "Sign in to King Soopers first (Settings)"
                    return@launch
                }
                val failedUpcs = api.addToCart(token, chosen.map { it.product!!.upc to it.quantity }).toSet()
                val missed = chosen.filter { it.product!!.upc in failedUpcs }
                val chosen = chosen.filter { it.product!!.upc !in failedUpcs }
                store.update { s ->
                    val newChoices = chosen.associate {
                        val p = it.product!!
                        "term:${it.term}" to Choice(p.upc, p.title, if (it.search != it.term) it.search else "")
                    }
                    // Remember the extras you buy, for Quick add.
                    val now = System.currentTimeMillis()
                    val extraTerms = shopGroups(s).filter { it.aisle == EXTRAS }.associateBy { it.term }
                    val bought = s.bought.toMutableMap()
                    // Quick add ranks by how many you've added: every row ("… #2") and every unit counts
                    // toward the one Quick add item.
                    chosen.filter { it.term in extraTerms }.groupBy { l ->
                        Logic.baseExtra(extraTerms.getValue(l.term).items.first().name).lowercase()
                    }.forEach { (_, lines) ->
                        val name = Logic.baseExtra(extraTerms.getValue(lines.first().term).items.first().name)
                        val term = Logic.searchTerm(name)
                        val old = bought[term]
                        bought[term] = Bought(old?.name ?: name, (old?.count ?: 0) + lines.sumOf { it.quantity }, now)
                    }
                    // Freeze what was sent as this week's receipt (added to it when shopping for more).
                    val aisles = shopGroups(s).associate { it.term to it.aisle }
                    val sent = chosen.map { l ->
                        val p = l.product!!
                        ReceiptLine(l.term, aisles[l.term].orEmpty(), p.upc, p.title, p.size, l.quantity, p.price, p.promo)
                    }
                    val old = s.receipt
                    val receipt = if (old == null) ShopReceipt(now, now, sent)
                    else old.copy(updatedAt = now, orderedAt = 0L, lines = old.lines.filter { o -> sent.none { it.term == o.term } } + sent)
                    s.copy(
                        kroger = s.kroger.copy(choices = s.kroger.choices + newChoices), bought = bought,
                        pantry = refilled(s.pantry, chosen.filter { it.term in kitchenTerms }),
                        receipt = receipt, shopMore = false,
                    )
                }
                message.value = if (missed.isEmpty()) "Added ${chosen.size} items to your King Soopers cart"
                else "Added ${chosen.size} items. King Soopers wouldn't take: " +
                    missed.joinToString(", ") { it.term.replaceFirstChar { c -> c.uppercase() } } + ". Try those again later."
                openCart.value = true
            } catch (e: KrogerException) {
                message.value = if (e.code >= 500) "King Soopers' cart service is having trouble right now (error ${e.code}). Nothing was added. Try again in a few minutes."
                else e.message ?: "Could not add to cart"
            } catch (e: Exception) {
                message.value = e.message ?: "Could not add to cart"
            } finally {
                busy.value = false
            }
        }
    }
}

// ---- Store-bought sides ------------------------------------------------------------

fun storeSideKey(upc: String) = "buy:$upc"

/** A King Soopers product as a side: no ingredients or steps; it's bought ready to go. */
fun storeSide(s: StoreSide) = Side(storeSideKey(s.upc), "🛒 ${s.title}", emptyList(), emptyList(), buy = s)

/** A side with a recipe that you buy instead (frozen garlic bread): nothing to cook or shop for but the product. */
fun boughtSide(sd: Side, p: StoreSide) = sd.copy(ingredients = emptyList(), steps = emptyList(), buy = p)

fun storeSideTitle(sd: Side) = sd.buy?.title ?: sd.label.removePrefix("🛒 ")

fun storeSideUpc(sd: Side) = sd.buy?.upc ?: sd.key.removePrefix("buy:")

fun isStoreSide(sd: Side) = sd.key.startsWith("buy:") || sd.buy != null
