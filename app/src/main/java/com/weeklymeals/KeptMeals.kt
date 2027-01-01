package com.weeklymeals

import java.time.LocalDate

/**
 * Meals you didn't get to, kept for the next week on Finish week. [UserState.kept] holds the ones whose
 * ingredients you already have: those stay off the Shop list unless you tap "Need it" ([UserState.keptBuy]).
 */
object Kept {
    /** Kept meals still on the week, with the ingredients already bought. */
    fun ids(st: UserState): List<Int> = st.week.filter { it in st.kept }

    /** Everything the kept meals use, with the side they were kept with: what you already have at home. */
    fun all(st: UserState, recipes: Map<Int, Recipe>, sides: Map<String, Side>): List<ShopItem> {
        val ids = ids(st)
        if (ids.isEmpty()) return emptyList()
        val same = st.sides.filter { (id, key) -> id in ids && st.kept[id] == key }
        return Logic.shopList(ids, same, recipes, sides, st.servings, st.sideSize, st.doubled)
    }

    /** The part of [all] that's still set aside (not marked "Need it"). */
    fun held(st: UserState, recipes: Map<Int, Recipe>, sides: Map<String, Side>): List<ShopItem> =
        all(st, recipes, sides).filter { Logic.searchTerm(it.name) !in st.keptBuy }

    /** What the week's recipes still need from the store: the other meals, a kept meal's "Need it" items, and a side picked after it was kept. */
    fun toBuy(st: UserState, recipes: Map<Int, Recipe>, sides: Map<String, Side>): List<ShopItem> {
        val ids = ids(st)
        if (ids.isEmpty()) return Logic.shopList(st.week, st.sides, recipes, sides, st.servings, st.sideSize, st.doubled)
        val others = Logic.shopList(st.week - ids.toSet(), st.sides, recipes, sides, st.servings, st.sideSize, st.doubled)
        val again = all(st, recipes, sides).filter { Logic.searchTerm(it.name) in st.keptBuy }
        // Only the new side: the meal itself is counted above.
        val newSides = st.sides.filter { (id, key) -> id in ids && st.kept[id] != key }
        val bare = newSides.keys.mapNotNull { id -> recipes[id]?.let { id to it.copy(ingredients = emptyList()) } }.toMap()
        val extra = Logic.shopList(newSides.keys.toList(), newSides, bare, sides, st.servings, st.sideSize)
        return (others + again + extra).groupBy { it.key }.values.map { l -> l.first().copy(qty = l.sumOf { it.qty }) }
    }

    /** True when this kept meal's side is the one it was kept with (so it's bought too). */
    fun sideBought(st: UserState, id: Int): Boolean = id in st.kept && st.sides[id] == st.kept[id]

    /**
     * The date a planned day falls on. Once you've finished a week partway through it, the days already
     * behind you mean next week; so does a kept meal's own day when you finish that same day.
     */
    fun dateOf(day: Int, weekStart: Int, today: LocalDate, finished: LocalDate?, kept: Boolean = false): LocalDate {
        val first = today.minusDays(Logic.dayRank(today.dayOfWeek.value - 1, weekStart).toLong())
        val date = first.plusDays(Logic.dayRank(day, weekStart).toLong())
        if (finished == null || finished.isBefore(first) || finished.isAfter(today)) return date
        val next = date.isBefore(finished) || (kept && date == finished && finished != first)
        return if (next) date.plusDays(7) else date
    }

    fun dateOf(st: UserState, day: Int, id: Int?): LocalDate =
        dateOf(day, st.weekStart, LocalDate.now(), finishedOn(st), id != null && id in st.kept)

    fun finishedOn(st: UserState): LocalDate? =
        if (st.finishedAt <= 0L) null
        else java.time.Instant.ofEpochMilli(st.finishedAt).atZone(java.time.ZoneId.systemDefault()).toLocalDate()

    /**
     * For meat frozen on [frozen]: the first day (as a rank in your week) whose meals could have been cooked
     * before it went in. 0 normally; the finish day when it was frozen in the same week you finished early.
     */
    fun cookedFrom(st: UserState, frozen: LocalDate): Int {
        val done = finishedOn(st) ?: return 0
        val rank = Logic.dayRank(done.dayOfWeek.value - 1, st.weekStart)
        val first = done.minusDays(rank.toLong())
        return if (!frozen.isBefore(done) && frozen.isBefore(first.plusDays(7))) rank else 0
    }

    /** The week as the meals you ate: what Finish week puts in History and takes out of the Kitchen and freezer. */
    fun eaten(st: UserState, keep: Set<Int>, keepStore: Set<String>): UserState = st.copy(
        // Every meal stays on the day it was on, even with the kept ones gone.
        days = Logic.dayPlan(st).asMap() - keep,
        week = st.week.filterNot { it in keep },
        dessertDays = st.dessertDays - keep,
        quick = st.quick.filterNot { it.id in keep },
        quickFreezer = st.quickFreezer - keep,
        storeMeals = st.storeMeals.filterNot { it.id in keepStore },
        // Everything eaten came out of the Kitchen, whoever bought it and when.
        kept = emptyMap(), keptStore = emptySet(), keptBuy = emptySet(),
    )

    /** Puts the meals you kept on the cleared week [after], on the same days and with the same sides and sizes. */
    fun carryOver(before: UserState, after: UserState, keep: Set<Int>, keepStore: Set<String>, bought: Boolean): UserState {
        val week = before.week.filter { it in keep }
        val ids = week.toSet()
        return after.copy(
            week = week,
            days = Logic.dayPlan(before).asMap().filterKeys { it in ids },
            dessertDays = before.dessertDays.filterKeys { it in ids },
            sides = before.sides.filterKeys { it in ids },
            sideSize = before.sideSize.filterKeys { it in ids },
            doubled = before.doubled.filter { it in ids }.toSet(),
            quick = before.quick.filter { it.id in ids },
            quickFreezer = before.quickFreezer.filterKeys { it in ids },
            storeMeals = before.storeMeals.filter { it.id in keepStore },
            kept = if (bought) week.associateWith { before.sides[it].orEmpty() } else emptyMap(),
            keptStore = if (bought) before.storeMeals.map { it.id }.filter { it in keepStore }.toSet() else emptySet(),
            keptBuy = emptySet(),
        )
    }
}

private var heldMemo: Pair<List<Any?>, Map<String, List<ShopItem>>>? = null

/** What's set aside for kept meals, by shopping term. Other meals can't count on it. */
fun MealsViewModel.heldItems(st: UserState): Map<String, List<ShopItem>> {
    if (st.kept.isEmpty()) return emptyMap()
    val key = listOf(st.kept, st.keptBuy, st.week, st.sides, st.servings, st.sideSize, st.doubled, st.custom, st.wholeCuts, st.sideEdits)
    heldMemo?.let { (k, v) -> if (k == key) return v }
    val out = Kept.held(st, recipes(st), sideMap).groupBy { Logic.searchTerm(it.name) }
    heldMemo = key to out
    return out
}

/** Shop's "Kept from last week" rows: shopping terms you already bought, store-bought sides and meals included. */
fun MealsViewModel.keptTerms(st: UserState): List<String> {
    val sides = sideMap
    val bought = Kept.ids(st).filter { Kept.sideBought(st, it) }.mapNotNull { id -> st.sides[id]?.let { sides[it] } }
        .filter { isStoreSide(it) }.map { Logic.searchTerm(storeSideTitle(it)) }
    val store = st.storeMeals.filter { it.id in st.keptStore }.map { Logic.searchTerm(it.title) }
    return (heldItems(st).keys + bought + store).distinct().filter { it !in st.keptBuy && !Pantry.alwaysHave(it) }
}

/** The names of the kept meals, as shown on Shop. */
fun MealsViewModel.keptNames(st: UserState): List<String> {
    val all = recipes(st)
    return Kept.ids(st).mapNotNull { all[it]?.name } + st.storeMeals.filter { it.id in st.keptStore }.map { it.title }
}
