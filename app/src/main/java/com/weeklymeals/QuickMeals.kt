package com.weeklymeals

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/** "3 lb" or "4 pieces": how much of a freezer item there is. */
internal fun freezerAmount(f: FreezerItem): String =
    if (f.byCount) "${f.count} ${if (f.count == 1) "piece" else "pieces"}" else Logic.fmt(f.lb) + " lb"

@Composable
private fun QuickLabel(text: String) {
    Text(
        text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = Space.M, bottom = 2.dp),
    )
}

/**
 * Tapping an empty day: type a meal in (no recipe needed), or go browse recipes or King Soopers.
 * Freezer chips link that meat to the meal (thaw reminder, taken out of the freezer on Finish week).
 */
@OptIn(ExperimentalLayoutApi::class, androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
internal fun QuickAddDialog(
    vm: MealsViewModel, st: UserState, day: Int,
    onDismiss: () -> Unit, onBrowse: () -> Unit, onStore: () -> Unit,
) {
    var name by remember(day) { mutableStateOf("") }
    var frozen by remember(day) { mutableStateOf<String?>(null) }
    // Freezer items already linked to another meal this week aren't offered again.
    val taken = st.quickFreezer.filterKeys { it in st.week }.values.toSet()
    val freezer = st.freezer.filter { it.id !in taken }
    val add = {
        if (name.isNotBlank()) {
            vm.addQuickMeal(day, name, frozen)
            onDismiss()
        }
    }
    AppDialog(
        onDismiss = onDismiss,
        eyebrow = Logic.DAY_LONG[day],
        title = "Add a meal",
        // Has a text box, so it sits in the middle and leaves room for the keyboard.
        centered = true,
        actions = listOf(
            DialogAction("Add", ActionKind.Primary, enabled = name.isNotBlank(), onClick = add),
            DialogAction("Browse recipes", onClick = onBrowse),
            DialogAction("King Soopers meal", onClick = onStore),
        ),
    ) {
        OutlinedTextField(
            name, { name = it },
            label = { Text("Type a meal, no recipe needed") },
            placeholder = { Text("Ribs from the freezer") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { add() }),
            modifier = Modifier.fillMaxWidth(),
        )
        if (freezer.isNotEmpty()) {
            QuickLabel("In your freezer (tap to use one)")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(Space.S)) {
                freezer.forEach { f ->
                    val on = frozen == f.id
                    FilterChip(
                        selected = on,
                        onClick = {
                            frozen = if (on) null else f.id
                            if (!on && name.isBlank()) name = "${f.name} from the freezer"
                        },
                        label = { Text("${f.name} · ${freezerAmount(f)}") },
                    )
                }
            }
            if (frozen != null) DialogNote("Your thaw reminder will go off for it, and Finish week takes it out of the freezer.")
        }
        if (st.recentQuick.isNotEmpty()) {
            QuickLabel("Recent")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(Space.S)) {
                st.recentQuick.forEach { n ->
                    FilterChip(selected = name == n, onClick = { name = n }, label = { Text(n) })
                }
            }
        }
    }
}

/** A typed-in meal on your week: rename it, link or unlink freezer meat, pick its side, or remove it. */
@OptIn(ExperimentalLayoutApi::class, androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
internal fun QuickMealDialog(vm: MealsViewModel, st: UserState, q: Recipe, onDismiss: () -> Unit) {
    val id = q.id
    var name by remember(id) { mutableStateOf(q.name) }
    val day = Logic.dayPlan(st).asMap()[id]
    val side = st.sides[id]?.let { vm.sideMap[it] }
    val linked = st.quickFreezer[id]?.let { fid -> st.freezer.firstOrNull { it.id == fid } }
    val taken = st.quickFreezer.filterKeys { it in st.week && it != id }.values.toSet()
    val done = {
        if (name.isNotBlank() && name.trim() != q.name) vm.renameQuickMeal(id, name)
        onDismiss()
    }
    AppDialog(
        onDismiss = done,
        eyebrow = listOfNotNull(day?.let { Logic.DAY_LONG[it] }, "No recipe").joinToString(" · "),
        title = q.name,
        centered = true,
        actions = listOf(
            DialogAction("Done", ActionKind.Primary, onClick = done),
            DialogAction("Remove from week", ActionKind.Danger) { vm.removeFromWeekUndoable(id, q.name); onDismiss() },
        ),
    ) {
        OutlinedTextField(
            name, { name = it }, label = { Text("Meal") }, singleLine = true,
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { done() }),
            modifier = Modifier.fillMaxWidth(),
        )

        if (linked != null) {
            Row(Modifier.fillMaxWidth().padding(top = Space.S), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "❄ Uses ${linked.name.lowercase()}, ${freezerAmount(linked)}, from your freezer. Thaw reminder is on.",
                    style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f),
                )
                TextButton(onClick = { vm.linkQuickFreezer(id, null) }) { Text("Unlink") }
            }
        } else {
            val freezer = st.freezer.filter { it.id !in taken }
            if (freezer.isNotEmpty()) {
                QuickLabel("From the freezer? Tap to link it")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(Space.S)) {
                    freezer.forEach { f ->
                        FilterChip(selected = false, onClick = { vm.linkQuickFreezer(id, f.id) }, label = { Text("${f.name} · ${freezerAmount(f)}") })
                    }
                }
            }
        }

        QuickLabel("Side")
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                side?.label ?: "No side", style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold,
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
            )
            TextButton(onClick = { done(); vm.changeSide(id) }) {
                Text(if (side == null) "Add a side" else "Change", fontWeight = FontWeight.Bold)
            }
        }
        if (side != null) {
            SideSizeChoice(st.sideSize[id] ?: Logic.SIDE_NORMAL, { vm.setSideSize(id, it) })
            DialogNote("Only the side goes on your Shop list.")
        } else {
            DialogNote("Nothing goes on your Shop list for this meal.")
        }
    }
}
