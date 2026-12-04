package com.weeklymeals

import androidx.compose.material.icons.filled.Check

import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder

import androidx.compose.material3.Icon

import androidx.compose.material3.IconButton

import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.ui.unit.sp
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

/**
 * "Pick a side": recommended sides first, More sides for everything else, and one search
 * that finds your sides, online side recipes and King Soopers products.
 */
@Composable
internal fun SidePicker(vm: MealsViewModel, st: UserState, r: Recipe, onOnlineSide: (String) -> Unit) {
    val id = r.id
    var query by remember(id) { mutableStateOf("") }
    var showMore by remember(id) { mutableStateOf(false) }
    // A side you held down on: choose to remove it from this dish, hide it, or delete it.
    var held by remember(id) { mutableStateOf<Side?>(null) }
    // Edit mode: each side shows a ✕ to remove, hide or delete it.
    var editing by remember(id) { mutableStateOf(false) }
    // A side opened for a closer look before adding it.
    var preview by remember(id) { mutableStateOf<Side?>(null) }
    val products by vm.suggestions.collectAsState()
    val web by vm.sideWeb.collectAsState()
    LaunchedEffect(query) {
        delay(450)
        vm.searchSuggestions(query)
        vm.searchSideWeb(query)
    }
    val close = { vm.sidePicker.value = null; vm.suggestions.value = emptyList() }
    // Normal or double the main dish, saved along with the side you pick.
    var double by remember(id) { mutableStateOf(id in st.doubled) }
    val pick: (String?) -> Unit = { key -> vm.chooseSide(id, key); vm.setDouble(id, double); close() }
    val q = query.trim().lowercase()

    // One row per side: tap to preview, ✓ to add right away; in Edit mode, ✕ to remove.
    @Composable
    fun item(sd: Side) = SideRow(
        if (sd.key in st.sideBuy) "${sd.label} · 🛒 bought" else sd.label, editing = editing,
        onHold = { held = sd },
        onQuick = { pick(sd.key) },
        onEdit = { held = sd },
    ) { if (editing) held = sd else preview = sd }

    preview?.let { sd ->
        val fav = vm.isFavSide(st, sd.key)
        SidePreview(
            vm, st, sd, onUse = { size -> vm.chooseSide(id, sd.key, size); vm.setDouble(id, double); close() }, onBack = { preview = null },
            // Sides you added are always in Favorites; built-in ones get a ♥.
            fav = if (vm.isBuiltInSide(sd.key)) fav else null,
            onFav = { if (fav) vm.removeFavSide(sd.key) else vm.addFavSide(sd.key) },
        )
        return
    }

    AppDialog(
        onDismiss = close,
        eyebrow = "Side for ${r.name}",
        title = "Pick a side",
        // Has a search box, so it sits in the middle and leaves room for the keyboard.
        centered = true,
        titleEnd = { TextButton(onClick = { editing = !editing }) { Text(if (editing) "Done" else "Edit", fontWeight = androidx.compose.ui.text.font.FontWeight.Bold) } },
        actions = listOf(DialogAction("Cancel", onClick = close)),
    ) {
            Column {
                if (!Logic.isQuick(r)) MakeChoice(double, { double = it }, Modifier.padding(bottom = 8.dp), "How much to make:")
                CompactSearch(query, { query = it }, placeholder = "Find a side", icon = Icons.Filled.Search)

                if (q.length >= 2) {
                    // 1) Your sides
                    val mine = vm.allSides(st).filter { it.label.lowercase().contains(q) } +
                        vm.sideOptions(st, r).filter { isStoreSide(it) && it.label.lowercase().contains(q) }
                    GroupLabel("Your sides")
                    if (mine.isEmpty()) Note("None match")
                    mine.distinctBy { it.key }.forEach { item(it) }

                    // 2) Online side recipes
                    val source = RecipeSources.effective(st)
                    if (source != RecipeSources.OFF && q.length >= 3) {
                        GroupLabel("Online · " + RecipeSources.label(source))
                        when {
                            source == RecipeSources.SPOONACULAR && st.spoonKey.isBlank() -> Note("Add your Spoonacular key in Settings")
                            web.loading || web.query != q || web.source != source -> Row(
                                Modifier.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically,
                            ) {
                                CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                                Spacer(Modifier.width(8.dp))
                                Text("Searching…", style = MaterialTheme.typography.bodySmall)
                            }
                            web.error != null -> Note(web.error ?: "")
                            web.results.isEmpty() -> Note("No online recipes found")
                            else -> RecipeSources.sort(web.results, st.webSort).forEach { w ->
                                Column(
                                    Modifier.fillMaxWidth().clickable { close(); onOnlineSide(w.id) }.padding(vertical = 8.dp),
                                ) {
                                    Text(
                                        "${Importer.emojiFor(w.title)} ${w.title}",
                                        style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                    )
                                    w.rating?.let { RatingLine(it, w.ratingCount, w.countLabel, 12.dp) }
                                }
                                HorizontalDivider()
                            }
                        }
                    }

                    // 3) King Soopers products
                    GroupLabel("King Soopers")
                    when {
                        st.kroger.store.id.isEmpty() -> Note("Pick your store in Settings to see products")
                        products.isEmpty() -> Note("No products yet")
                        else -> products.forEach { p ->
                            Column(
                                Modifier.fillMaxWidth()
                                    .clickable { vm.addToWeekWithProduct(id, p); close() }
                                    .padding(vertical = 8.dp),
                            ) {
                                Text("🛒 ${p.title}", style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(
                                    listOfNotNull(
                                        p.size.ifBlank { null }, (p.promo ?: p.price)?.let { Sales.money(it) },
                                        if (p.promo != null) "on sale" else null,
                                    ).joinToString(" · "),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            HorizontalDivider()
                        }
                    }
                } else {
                    // Recommended for this dish, then More sides.
                    Spacer(Modifier.height(6.dp))
                    val recommended = vm.sideOptions(st, r)
                    if (recommended.isNotEmpty()) GroupLabel("Recommended")
                    Note(if (editing) "Tap ✕ to remove, hide or delete a side" else "Tap a side to see it first, or ✓ to add it")
                    recommended.forEach { item(it) }
                    if (!editing) SideRow("No side", muted = true) { pick(null) }
                    if (!showMore) {
                        TextButton(onClick = { showMore = true }) { Text("More sides") }
                    } else {
                        GroupLabel("More sides")
                        val shownKeys = recommended.map { it.key }.toSet()
                        vm.allSides(st).filter { it.key !in shownKeys }.forEach { item(it) }
                    }
                }
            }
    }

    held?.let { sd ->
        val name = sd.label.substringAfter(" ")
        val recommended = vm.sideOptions(st, r).any { it.key == sd.key }
        val builtIn = vm.isBuiltInSide(sd.key)
        AppDialog(
            onDismiss = { held = null },
            title = sd.label,
            actions = listOfNotNull(
                if (recommended) DialogAction("Remove from ${r.name}") { vm.removeSideFromDish(id, sd.key); held = null } else null,
                if (builtIn) DialogAction("Hide everywhere", ActionKind.Danger) { vm.hideSide(sd.key); held = null }
                else DialogAction("Delete", ActionKind.Danger) { vm.deleteSide(sd.key); held = null },
                DialogAction("Cancel") { held = null },
            ),
        ) {
            if (recommended) Note("Remove from ${r.name} takes it off this dish's Recommended list. It stays under More sides.")
            if (builtIn) Note("Hide everywhere hides $name for every dish. Bring it back in Settings → Hidden recipes & sides.")
            else Note("Delete removes $name for good.")
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun SideRow(
    label: String, muted: Boolean = false, editing: Boolean = false,
    onHold: (() -> Unit)? = null, onQuick: (() -> Unit)? = null, onEdit: (() -> Unit)? = null,
    onClick: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().combinedClickable(onClick = onClick, onLongClick = onHold).padding(start = 0.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            label,
            style = MaterialTheme.typography.bodyLarge,
            color = if (muted) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
            maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).padding(vertical = 11.dp),
        )
        when {
            editing && onEdit != null -> IconButton(onClick = onEdit, modifier = Modifier.size(36.dp)) {
                Icon(Icons.Filled.Close, "Remove", tint = MaterialTheme.colorScheme.error)
            }
            onQuick != null -> IconButton(onClick = onQuick, modifier = Modifier.size(36.dp)) {
                Icon(Icons.Filled.Check, "Add this side", tint = MaterialTheme.colorScheme.primary)
            }
        }
    }
    HorizontalDivider()
}

/** Half / Normal / Double: how much of a side to make (Logic.SIDE_HALF / NORMAL / DOUBLE). */
@Composable
internal fun SideSizeChoice(size: Int, onPick: (Int) -> Unit, modifier: Modifier = Modifier) {
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        listOf(Logic.SIDE_HALF to "Half", Logic.SIDE_NORMAL to "Normal", Logic.SIDE_DOUBLE to "Double").forEach { (key, label) ->
            FilterChip(selected = size == key, onClick = { onPick(key) }, label = { Text(label) })
        }
    }
}

/** Make: Normal / Double for a planned meal's main dish (see UserState.doubled). */
@Composable
internal fun MakeChoice(double: Boolean, onPick: (Boolean) -> Unit, modifier: Modifier = Modifier, label: String = "Make:") {
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(end = 4.dp))
        FilterChip(selected = !double, onClick = { onPick(false) }, label = { Text("Normal") })
        FilterChip(selected = double, onClick = { onPick(true) }, label = { Text("Double") })
    }
}

/** How many a side at [size] serves, e.g. "1.5" for half with 3 servings. */
internal fun sideServesText(serv: Int, size: Int?): String = Logic.fmt(Logic.sideServ(serv, size) / 2.0)

/**
 * A side's ingredients (for your servings), steps, calories and reviews before you add it.
 * [onUse] null = just looking (from Favorites); otherwise it gets the Half / Normal / Double you picked.
 * [fav] non-null shows a ♥ to keep it in Favorites.
 */
@Composable
internal fun SidePreview(
    vm: MealsViewModel, st: UserState, shown: Side, onUse: ((Int) -> Unit)?, onBack: () -> Unit,
    fav: Boolean? = null, onFav: () -> Unit = {},
) {
    // Always the full recipe, even for a side you buy instead of making.
    val sd = vm.sideRecipe(st, shown.key) ?: shown
    val bought = st.sideBuy[sd.key]
    var size by remember(sd.key) { mutableIntStateOf(Logic.SIDE_NORMAL) }
    var editing by remember(sd.key) { mutableStateOf(false) }
    var buying by remember(sd.key) { mutableStateOf(false) }
    if (editing) {
        val builtIn = vm.isBuiltInSide(sd.key)
        RecipeEditor(
            heading = "Edit side", start = draftOf(sd), showServes = false,
            note = "Amounts are for 4 servings.",
            onReset = if (builtIn && vm.isSideEdited(st, sd.key)) ({ vm.resetSide(sd.key) }) else null,
            onSave = { d -> vm.saveSideEdit(sd.key, d.name, d.emoji, d.ingredients, d.steps) },
            onClose = { editing = false },
        )
        return
    }
    if (buying) {
        BuyInsteadPicker(vm, st, sd.key, plainLabel(sd.label)) { buying = false }
        return
    }
    AppDialog(
        onDismiss = onBack,
        eyebrow = "Side",
        title = plainLabel(sd.label),
        titleEnd = {
            if (!sd.key.startsWith("buy:")) IconButton(onClick = { editing = true }) {
                Icon(Icons.Filled.Edit, "Edit side", tint = MaterialTheme.colorScheme.primary)
            }
            if (fav != null) IconButton(onClick = onFav) {
                Icon(
                    if (fav) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder,
                    if (fav) "Remove from favorites" else "Add to favorites",
                    tint = MaterialTheme.colorScheme.primary,
                )
            }
        },
        actions = listOfNotNull(
            if (onUse != null) DialogAction("Use as side", ActionKind.Primary) { onUse(size) } else null,
            DialogAction(if (onUse != null) "Back" else "Close", onClick = onBack),
        ),
    ) {
            Column {
                Nutrition.side(sd)?.let {
                    Text(
                        "≈ %,d cal per serving".format(it),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                sd.rating?.let { RatingLine(it, sd.ratingCount, sd.countLabel, 14.dp) }
                if (sd.key.startsWith("buy:")) {
                    Note("Store-bought from King Soopers. Nothing to cook.")
                } else {
                    if (bought != null) {
                        BoughtNote(bought.title) { vm.makeSideInstead(sd.key) }
                        Note("Your list gets this product instead of the ingredients below.")
                    } else {
                        TextButton(onClick = { buying = true }, contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 0.dp)) {
                            Text("🛒 Buy at King Soopers instead")
                        }
                        if (onUse != null) SideSizeChoice(size, { size = it }, Modifier.padding(top = 8.dp))
                    }
                    GroupLabel("Ingredients (for ${sideServesText(st.servings, size)})")
                    sd.ingredients.forEach {
                        Text("• " + Logic.ingText(it, Logic.sideServ(st.servings, size), Logic.SIDE_BASE), style = MaterialTheme.typography.bodyMedium)
                    }
                    if (sd.steps.isNotEmpty()) {
                        GroupLabel("Steps")
                        sd.steps.forEachIndexed { i, step ->
                            Text("${i + 1}. $step", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(vertical = 2.dp))
                        }
                    }
                    ReviewsSection(sd.key, sd.rating, sd.ratingCount, sd.countLabel, sd.reviews)
                }
            }
    }
}

@Composable
private fun GroupLabel(text: String) {
    Text(
        text.uppercase(),
        style = MaterialTheme.typography.labelMedium, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold,
        letterSpacing = 1.sp,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 16.dp, bottom = 4.dp),
    )
}

@Composable
private fun Note(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(vertical = 6.dp),
    )
}
