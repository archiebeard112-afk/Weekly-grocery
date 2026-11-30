package com.weeklymeals

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.ShoppingCart
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.TextButton
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val ReceiptInk = Color(0xFF0F110F)
private val ReceiptMuted = Color(0xFF4F554B)
private val ReceiptSale = Color(0xFF2F6B12)
private val ReceiptRule = Color(0xFFB9BBB2)

/** "Mon, Nov 30 · 4:20 PM" */
fun receiptTime(millis: Long): String = SimpleDateFormat("EEE, MMM d · h:mm a", Locale.US).format(Date(millis))

/** Short form for the header line (the receipt is this week's, so the weekday is enough): "Mon 1:15 PM". */
fun receiptTimeShort(millis: Long): String = SimpleDateFormat("EEE h:mm a", Locale.US).format(Date(millis))

/**
 * The Shop tab after Add to cart: exactly what went to the King Soopers cart this week, by aisle,
 * frozen until Finish week (nothing is looked up again). The ⋮ menu can open the list to shop for more.
 */
@Composable
fun ShopReceiptScreen(vm: MealsViewModel, receipt: ShopReceipt, listState: LazyListState) {
    val ctx = LocalContext.current
    var menu by remember { mutableStateOf(false) }
    // Back from checkout without the confirmation page showing: ask whether the order went through.
    var ask by rememberSaveable { mutableStateOf(false) }
    val ordered = receipt.orderedAt > 0L
    val checkout = rememberLauncherForActivityResult(OpenKingSoopers()) { outcome ->
        if (outcome == KsOutcome.Ordered) { vm.markOrdered(); ask = false } else if (receipt.orderedAt == 0L) ask = true
    }
    val byAisle = receipt.lines.groupBy { it.aisle }
    val sections = Logic.AISLES.mapNotNull { a -> byAisle[a]?.let { a to it } } +
        byAisle.filterKeys { it !in Logic.AISLES }.toList()

    Column(Modifier.fillMaxSize()) {
        LazyColumn(
            state = listState,
            modifier = Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(start = Space.Page, end = Space.Page, top = Space.S, bottom = Space.L),
        ) {
            item(key = "r_header") {
                val n = receipt.count
                val sent = if (receipt.updatedAt > receipt.sentAt) "Updated ${receiptTimeShort(receipt.updatedAt)}" else "Sent ${receiptTimeShort(receipt.sentAt)}"
                PageHeader(
                    "Receipt", if (ordered) "Ordered" else "In your cart",
                    sub = if (ordered) "Ordered ${receiptTimeShort(receipt.orderedAt)} · $n item${if (n == 1) "" else "s"}"
                    else "$sent · $n item${if (n == 1) "" else "s"}",
                )
                Row(
                    Modifier.fillMaxWidth().padding(top = Space.M).clip(RoundedCornerShape(14.dp))
                        .background(MaterialTheme.colorScheme.surfaceContainer).padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Filled.Lock, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(10.dp))
                    Text(
                        buildAnnotatedString {
                            append("Locked for this week. Tap ")
                            withStyle(SpanStyle(color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.SemiBold)) { append("Finish week") }
                            append(" on the Week tab to start a new list.")
                        },
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                    )
                    // ⋮ lives here (not beside the title) so "In your cart" and the sent time get the full width.
                    Spacer(Modifier.width(8.dp))
                    Box {
                        IconButton(
                            onClick = { menu = true },
                            modifier = Modifier.size(40.dp).clip(Radius.Pill).background(MaterialTheme.colorScheme.surfaceContainerHigh),
                        ) { Icon(Icons.Filled.MoreVert, "More") }
                        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                            DropdownMenuItem(
                                text = { Text("Shop for more items") },
                                onClick = { vm.setShopMore(true); menu = false },
                            )
                            DropdownMenuItem(
                                text = { Text("Coupons") },
                                onClick = { openKingSoopersCoupons(ctx); menu = false },
                            )
                            DropdownMenuItem(
                                text = { Text("Check out on King Soopers") },
                                onClick = { checkout.launch(KsPage.Checkout); menu = false },
                            )
                            KingSoopersWhereItem { menu = false }
                            if (ordered) {
                                DropdownMenuItem(
                                    text = { Text("Mark as not ordered") },
                                    onClick = { vm.markOrdered(false); menu = false },
                                )
                            }
                            DropdownMenuItem(
                                text = { Text("Clear receipt (back to the list)") },
                                onClick = { vm.clearReceipt(); menu = false },
                            )
                        }
                    }
                }
            }
            if (ask && !ordered) {
                item(key = "r_ask") { OrderedPrompt(onYes = { vm.markOrdered(); ask = false }, onNo = { ask = false }) }
            }
            item(key = "r_paper") {
                Column(
                    Modifier.fillMaxWidth().padding(top = Space.M).clip(RoundedCornerShape(18.dp))
                        .background(Look.Paper).padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    sections.forEach { (aisle, lines) ->
                        Row(Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.Bottom) {
                            Text(
                                aisle.substringAfter(' ').ifBlank { "Other" },
                                style = MaterialTheme.typography.titleMedium.copy(fontFamily = Look.Display),
                                fontWeight = FontWeight.Bold, color = ReceiptInk, modifier = Modifier.weight(1f),
                            )
                            Text(
                                Sales.money(lines.sumOf { (it.promo ?: it.price ?: 0.0) * it.quantity }),
                                style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"), color = ReceiptMuted,
                            )
                        }
                        lines.forEach { l -> ReceiptRow(l) }
                        DashedRule()
                    }
                    if (receipt.saved >= 0.01) {
                        Row(Modifier.fillMaxWidth()) {
                            Text("You saved", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold, color = ReceiptSale, modifier = Modifier.weight(1f))
                            Text(Sales.money(receipt.saved), style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"), fontWeight = FontWeight.Bold, color = ReceiptSale)
                        }
                    }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "Total", style = MaterialTheme.typography.titleMedium.copy(fontFamily = Look.Display),
                            fontWeight = FontWeight.ExtraBold, color = ReceiptInk, modifier = Modifier.weight(1f),
                        )
                        Text(
                            Sales.money(receipt.total),
                            style = MaterialTheme.typography.headlineSmall.copy(fontFamily = Look.Display, fontFeatureSettings = "tnum"),
                            fontWeight = FontWeight.ExtraBold, color = ReceiptInk,
                        )
                    }
                }
            }
        }

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Row(
            Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.background).padding(horizontal = 16.dp, vertical = 10.dp),
        ) {
            if (ordered) {
                OutlinedButton(
                    onClick = { checkout.launch(KsPage.Checkout) },
                    modifier = Modifier.weight(1f).height(48.dp),
                ) { Text("Open King Soopers", fontWeight = FontWeight.Bold) }
            } else {
                Button(
                    onClick = { checkout.launch(KsPage.Checkout) },
                    modifier = Modifier.weight(1f).height(48.dp),
                ) {
                    Icon(Icons.Filled.ShoppingCart, null, Modifier.size(20.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Check out on King Soopers", fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

@Composable
private fun ReceiptRow(l: ReceiptLine) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
        Text(
            "${l.quantity}×", style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"),
            fontWeight = FontWeight.Bold, color = ReceiptInk, modifier = Modifier.width(30.dp),
        )
        Column(Modifier.weight(1f).padding(end = 10.dp)) {
            Text(l.title, style = MaterialTheme.typography.bodyMedium, color = ReceiptInk)
            val meta = listOfNotNull(l.size.ifBlank { null }, if (l.quantity > 1) (l.promo ?: l.price)?.let { Sales.money(it) + " each" } else null)
            if (meta.isNotEmpty()) {
                Text(meta.joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = ReceiptMuted)
            }
        }
        Column(horizontalAlignment = Alignment.End) {
            val each = l.promo ?: l.price
            Text(
                if (each == null) "—" else Sales.money(each * l.quantity),
                style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"),
                fontWeight = FontWeight.SemiBold, color = ReceiptInk,
            )
            if (l.promo != null) {
                Text("SALE", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold, color = ReceiptSale)
            }
        }
    }
}

@Composable
private fun DashedRule() {
    Box(
        Modifier.fillMaxWidth().padding(top = 6.dp).height(1.dp).drawBehind {
            drawLine(
                ReceiptRule, Offset(0f, 0f), Offset(size.width, 0f), strokeWidth = 2f,
                pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 8f)),
            )
        },
    )
}

/** "Did you place the order?" after closing King Soopers checkout. */
@Composable
private fun OrderedPrompt(onYes: () -> Unit, onNo: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().padding(top = Space.M).clip(RoundedCornerShape(16.dp))
            .background(MaterialTheme.colorScheme.surfaceContainer).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(verticalAlignment = Alignment.Top) {
            Icon(Icons.Filled.Check, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(22.dp))
            Spacer(Modifier.width(10.dp))
            Column {
                Text("Did you place the order?", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                Text(
                    "Mark it so this receipt shows it's ordered.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = onYes, modifier = Modifier.weight(1f).height(44.dp)) { Text("Yes, ordered", fontWeight = FontWeight.Bold) }
            OutlinedButton(onClick = onNo, modifier = Modifier.weight(1f).height(44.dp)) { Text("Not yet") }
        }
    }
}

/** Opens King Soopers' digital coupons inside the app; clipped ones come off at checkout. */
fun openKingSoopersCoupons(ctx: android.content.Context) {
    ctx.startActivity(
        android.content.Intent(ctx, KingSoopersActivity::class.java)
            .putExtra(KingSoopersActivity.EXTRA_PAGE, KsPage.Coupons.name),
    )
}

/** Shop list: a round ticket button beside ⋮ in the "Add an item" row. */
@Composable
fun CouponsButton() {
    val ctx = LocalContext.current
    IconButton(
        onClick = { openKingSoopersCoupons(ctx) },
        modifier = Modifier.size(40.dp).clip(Radius.Pill).background(MaterialTheme.colorScheme.surfaceContainer),
    ) {
        Icon(
            androidx.compose.ui.res.painterResource(R.drawable.ic_coupon), "Coupons",
            tint = Look.Lime, modifier = Modifier.size(22.dp),
        )
    }
}

/** A menu row that switches King Soopers checkout and coupons between the app's own view and Chrome. */
@Composable
fun KingSoopersWhereItem(onDone: () -> Unit) {
    val ctx = LocalContext.current
    val chrome = KingSoopers.useChrome(ctx)
    DropdownMenuItem(
        text = { Text(if (chrome) "Open King Soopers in the app" else "Open King Soopers in Chrome") },
        onClick = { KingSoopers.setChrome(ctx, !chrome); onDone() },
    )
}
