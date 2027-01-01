package com.weeklymeals

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import java.time.LocalDate
import java.time.LocalDateTime

private val Ice = Color(0xFF85B7EB)
private val IceText = Color(0xFFB9DAFA)

/** A planned meal that uses some meat. [date] is null for an extra meal without a day. */
data class FreezeMeal(val date: LocalDate?, val name: String)

/** Meat from this week's shopping that could go in the freezer: [item] holds the amount you bought. */
data class FreezeChoice(
    val item: FreezerItem,
    val meals: List<FreezeMeal> = emptyList(),
    /** It's on this week's receipt (or there's no receipt to go by). */
    val bought: Boolean = true,
)

/** The rules for putting this week's meat in the freezer, kept apart from the screens so they can be tested. */
object FreezeMeat {
    /** Meat and seafood by aisle, plus frozen meat and fish (not broth or canned chicken). */
    fun isMeat(term: String, aisle: String): Boolean =
        aisle == Logic.AISLES[1] || (aisle == Logic.AISLES[4] && Packs.weighed(term))

    /** The next meal still to come that uses it. */
    fun nextMeal(c: FreezeChoice, today: LocalDate): FreezeMeal? =
        c.meals.filter { it.date != null && !it.date.isBefore(today) }.minByOrNull { it.date!! }

    /** Starts ticked, unless the next meal is today or tomorrow, or every meal with it is over. */
    fun startsTicked(c: FreezeChoice, today: LocalDate): Boolean {
        if (!c.bought) return false
        if (c.meals.none { it.date != null }) return true
        val next = nextMeal(c, today)?.date ?: return false
        return !next.isBefore(today.plusDays(2))
    }

    /** When the first thaw reminder still to come for a meal on [date] goes off. */
    fun reminderAt(date: LocalDate, times: List<ThawTime>, now: LocalDateTime): LocalDateTime? =
        times.map { date.minusDays(it.before.toLong()).atTime(it.minute / 60, it.minute % 60) }.filter { it.isAfter(now) }.minOrNull()

    /** The line under a choice: when you'll be reminded, or why not. */
    fun note(c: FreezeChoice, on: Boolean, times: List<ThawTime>, now: LocalDateTime): String {
        val today = now.toLocalDate()
        val date = nextMeal(c, today)?.date
            ?: return if (c.meals.any { it.date != null }) "That meal's day has passed" else "No meal planned on a day, so no reminder yet"
        if (date == today) return "Needed today"
        if (date == today.plusDays(1)) return "Needed tomorrow"
        if (!on) return "Thaw reminders are off in Settings"
        val at = reminderAt(date, times, now) ?: return "No reminder time left before this meal"
        return "Reminder " + whenText(at)
    }

    /** "Sun 8:00 PM" */
    fun whenText(at: LocalDateTime): String = Logic.DAY_SHORT[at.dayOfWeek.value - 1] + " " + Thaw.timeText(at.hour * 60 + at.minute)

    /**
     * Puts [item] in the freezer: added to a bag of the same meat counted the same way, keeping the
     * older date, else a new bag. A bag in [saved] is set aside for a typed-in meal, so it's left alone.
     */
    fun putIn(freezer: List<FreezerItem>, item: FreezerItem, saved: Set<String>): List<FreezerItem> {
        val i = freezer.indexOfFirst { it.term == item.term && it.byCount == item.byCount && it.id !in saved }
        if (i < 0) return freezer + item
        return freezer.mapIndexed { j, f -> if (j == i) f.copy(count = f.count + item.count, lb = f.lb + item.lb) else f }
    }
}

/** Kitchen > Freezer: opens the list of meat in this week's meals (works for in-store trips too). */
@Composable
internal fun AddWeekMeatButton(onOpen: () -> Unit) {
    OutlinedButton(
        onClick = onOpen, shape = Radius.Pill, border = BorderStroke(1.dp, Ice),
        colors = ButtonDefaults.outlinedButtonColors(contentColor = IceText),
        modifier = Modifier.fillMaxWidth().padding(top = Space.M).height(48.dp),
    ) { Text("Add meat from this week", fontWeight = FontWeight.Bold) }
}

/** Tick the meat you're freezing and set how much. */
@Composable
internal fun FreezeMeatSheet(vm: MealsViewModel, st: UserState, onDismiss: () -> Unit) {
    // Worked out once when it opens, so the list doesn't shift while you're ticking.
    val now = remember { LocalDateTime.now() }
    val choices = remember { vm.freezeChoices(st) }
    var items by remember { mutableStateOf(choices.map { it.item }) }
    var ticked by remember {
        mutableStateOf(choices.filter { FreezeMeat.startsTicked(it, now.toLocalDate()) }.map { it.item.id }.toSet())
    }
    val chosen = items.filter { it.id in ticked && it.amount() > 0 }
    AppDialog(
        onDismiss = onDismiss,
        eyebrow = "Freezer",
        title = "What are you freezing?",
        actions = listOfNotNull(
            if (choices.isEmpty()) null
            else DialogAction(if (chosen.isEmpty()) "Add to freezer" else "Add ${chosen.size} to freezer", ActionKind.Primary, enabled = chosen.isNotEmpty()) {
                vm.freezeMeat(chosen)
                onDismiss()
            },
            DialogAction(if (choices.isEmpty()) "Close" else "Cancel", onClick = onDismiss),
        ),
    ) {
        if (choices.isEmpty()) {
            DialogNote("No meat in this week's meals that isn't in the freezer already. Use + in Kitchen > Freezer to add something else.")
            return@AppDialog
        }
        DialogNote("Tick what goes in, and change the amount if you're keeping some out.")
        Column(Modifier.padding(top = Space.M), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            choices.forEachIndexed { i, c ->
                val item = items[i]
                val on = item.id in ticked
                val toggle = { ticked = if (on) ticked - item.id else ticked + item.id }
                val set = { f: FreezerItem -> items = items.mapIndexed { j, x -> if (j == i) f else x } }
                Column(
                    Modifier.fillMaxWidth().clip(Radius.Card).background(MaterialTheme.colorScheme.surfaceContainerHigh)
                        .clickable(onClick = toggle).padding(end = Space.M, top = Space.S, bottom = Space.M),
                ) {
                    Row(verticalAlignment = Alignment.Top) {
                        Checkbox(checked = on, onCheckedChange = { toggle() })
                        Column(Modifier.weight(1f).padding(top = Space.M)) {
                            Text(item.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                            if (c.meals.isNotEmpty()) {
                                Text(
                                    "For " + c.meals.joinToString(", ") { m ->
                                        listOfNotNull(m.date?.let { Logic.DAY_SHORT[it.dayOfWeek.value - 1] }, m.name).joinToString(" · ")
                                    },
                                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Text(
                                FreezeMeat.note(c, st.thawOn, st.thawTimes, now),
                                style = MaterialTheme.typography.bodyMedium,
                                color = if (on) IceText else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            if (!c.bought) {
                                Text(
                                    "Not on this week's receipt", style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                    if (on) {
                        Row(Modifier.padding(start = 48.dp, top = Space.S), verticalAlignment = Alignment.CenterVertically) {
                            OutlinedButton(onClick = {
                                set(if (item.byCount) item.copy(count = (item.count - 1).coerceAtLeast(1)) else item.copy(lb = (item.lb - 0.25).coerceAtLeast(0.25)))
                            }) { Text("−") }
                            Text(
                                thawAmount(item), style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center,
                                modifier = Modifier.widthIn(min = 96.dp).padding(horizontal = Space.S),
                            )
                            OutlinedButton(onClick = {
                                set(if (item.byCount) item.copy(count = item.count + 1) else item.copy(lb = item.lb + 0.25))
                            }) { Text("+") }
                        }
                    }
                }
            }
        }
    }
}

/** Kitchen > Freezer: what the next thaw reminders are for, and when each goes off. */
@Composable
internal fun ComingUpToThaw(vm: MealsViewModel, st: UserState) {
    val ctx = LocalContext.current
    val next = remember(st) { Thaw.upcoming(ctx, vm.thawPlan(st)) }
    if (next.isEmpty()) return
    Column(
        Modifier.fillMaxWidth().padding(top = Space.M).clip(Radius.Card)
            .background(MaterialTheme.colorScheme.surfaceContainer).padding(Space.L),
        verticalArrangement = Arrangement.spacedBy(Space.S),
    ) {
        Text("Coming up to thaw", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        next.forEach { (at, day) ->
            day.items.forEach { i ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f).padding(end = Space.S)) {
                        Text("${i.name} · ${i.amount}", style = MaterialTheme.typography.bodyLarge)
                        Text("For ${i.meal}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Text(FreezeMeat.whenText(at), style = MaterialTheme.typography.bodyMedium, color = IceText)
                }
            }
        }
    }
}
