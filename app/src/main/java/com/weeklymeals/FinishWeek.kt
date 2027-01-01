package com.weeklymeals

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp

/** One line of the Finish week list: a planned meal ([id]) or a store meal ([storeId]). */
private data class FinishRow(val name: String, val day: Int?, val id: Int? = null, val storeId: String? = null)

/** "Finish this week?": tick the meals you didn't eat to keep them for next week. */
@Composable
internal fun FinishWeekDialog(vm: MealsViewModel, st: UserState, onDismiss: () -> Unit) {
    val all = vm.recipes(st)
    val plan = Logic.dayPlan(st)
    val rows = (
        st.week.mapNotNull { id -> all[id]?.let { FinishRow(it.name, st.dessertDays[id] ?: plan.dayOf(id), id = id) } } +
            st.storeMeals.map { FinishRow(it.title, it.day, storeId = it.id) }
        ).sortedBy { r -> r.day?.let { Logic.dayRank(it, st.weekStart) } ?: 99 }
    var keep by remember { mutableStateOf(emptySet<Int>()) }
    var keepStore by remember { mutableStateOf(emptySet<String>()) }
    var bought by remember { mutableStateOf(true) }
    val kept = rows.filter { it.id in keep || it.storeId in keepStore }
    val names = kept.joinToString(", ") { it.name }
    AppDialog(
        onDismiss = onDismiss,
        title = "Finish this week?",
        actions = listOf(
            DialogAction(
                if (kept.isEmpty()) "Finish week" else "Finish week, keep ${kept.size} meal" + if (kept.size == 1) "" else "s",
                ActionKind.Primary,
            ) { vm.finishWeek(keep, keepStore, bought); onDismiss() },
            DialogAction("Keep planning", onClick = onDismiss),
        ),
    ) {
        Text(
            "Your meals go to History, and the week and shopping list are cleared." +
                (if (st.pantry.isNotEmpty()) " The Kitchen is updated for what you ate." else "") +
                if (rows.isNotEmpty()) " Tick any you didn't eat to keep them for next week." else "",
        )
        if (rows.isNotEmpty()) Column(
            Modifier.fillMaxWidth().padding(top = Space.M).clip(Radius.Card).background(MaterialTheme.colorScheme.surfaceContainerHigh),
        ) {
            rows.forEachIndexed { i, r ->
                val on = r in kept
                if (i > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        .background(if (on) LeftoverBg else MaterialTheme.colorScheme.surfaceContainerHigh)
                        .toggleable(on, role = Role.Checkbox) { now ->
                            r.id?.let { keep = if (now) keep + it else keep - it }
                            r.storeId?.let { keepStore = if (now) keepStore + it else keepStore - it }
                        }
                        .padding(horizontal = 14.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(checked = on, onCheckedChange = null)
                    Column(Modifier.weight(1f).padding(horizontal = Space.M)) {
                        Text(r.name, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (on) Text("Moves to next week", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                    }
                    Text(
                        r.day?.let { Logic.DAY_SHORT.getOrNull(it) } ?: "Extra",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        if (kept.isNotEmpty()) {
            Row(
                Modifier.fillMaxWidth().padding(top = Space.M).toggleable(bought, role = Role.Switch) { bought = it },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f).padding(end = Space.M)) {
                    Text("I already have the ingredients", fontWeight = FontWeight.SemiBold)
                    Text(
                        if (bought) "Leaves $names off next week's Shop list" else "Puts $names on next week's Shop list",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(checked = bought, onCheckedChange = null)
            }
            // Raw meat won't last in the fridge; the Kitchen's freezer list has it ready to add.
            val meat = if (bought) vm.keptMeatToFreeze(st, keep) else emptyList()
            if (meat.isNotEmpty()) {
                Text(
                    buildAnnotatedString {
                        withStyle(SpanStyle(color = Look.Warn, fontWeight = FontWeight.Bold)) {
                            append(meat.joinToString(", ").replaceFirstChar { it.uppercase() } + ": ")
                        }
                        append("freeze it if it's still in the fridge. Then tap Add meat from this week in Kitchen > Freezer to get the thaw reminder.")
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.fillMaxWidth().padding(top = Space.M).clip(RoundedCornerShape(14.dp)).background(Look.WarnBg)
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                )
            }
        }
    }
}
