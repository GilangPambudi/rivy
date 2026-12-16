package com.ivy.home

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.ivy.design.l0_system.UI
import com.ivy.design.l0_system.style
import com.ivy.legacy.banknotif.BankNotif
import com.ivy.legacy.banknotif.BankNotifStyle
import com.ivy.legacy.banknotif.BankNotifsState
import com.ivy.legacy.utils.format
import com.ivy.ui.R
import com.ivy.wallet.ui.theme.Gradient
import com.ivy.wallet.ui.theme.GradientIvy
import com.ivy.wallet.ui.theme.Green
import com.ivy.wallet.ui.theme.White
import com.ivy.wallet.ui.theme.components.IvyButton
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

internal fun LazyListScope.bankNotifSection(
    state: BankNotifsState,
    currency: String,
    onEvent: (HomeEvent) -> Unit,
) {
    val detected = state.visibleItems
    if (detected.isEmpty()) return
    when (state.style) {
        BankNotifStyle.STRIP -> item(key = "bank_notif_strip") {
            Spacer(Modifier.height(16.dp))
            BankNotifStrip(
                count = detected.size,
                total = detected.sumOf { if (it.income || it.transfer) 0.0 else it.amount },
                currency = currency,
                onClick = { onEvent(HomeEvent.OpenBankNotifs) },
            )
        }

        BankNotifStyle.CARD -> {
            item(key = "bank_notif_header") {
                Spacer(Modifier.height(16.dp))
                Text(
                    modifier = Modifier.padding(horizontal = 32.dp),
                    text = "${stringResource(R.string.bank_notif_detected)} · ${detected.size}",
                    style = UI.typo.b2.style(fontWeight = FontWeight.Bold),
                )
            }
            items(detected.take(HOME_CARD_LIMIT), key = { "bank_notif_${it.id}" }) { item ->
                BankNotifCard(
                    item = item,
                    currency = currency,
                    onAdd = { onEvent(HomeEvent.AddBankNotif(item.id)) },
                    onSkip = { onEvent(HomeEvent.SkipBankNotif(item.id)) },
                )
            }
            if (detected.size > HOME_CARD_LIMIT) {
                item(key = "bank_notif_more") {
                    Text(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onEvent(HomeEvent.OpenBankNotifs) }
                            .padding(vertical = 12.dp),
                        text = stringResource(R.string.bank_notif_more, detected.size - HOME_CARD_LIMIT),
                        style = UI.typo.b2.style(
                            color = UI.colors.primary,
                            fontWeight = FontWeight.Bold,
                            textAlign = TextAlign.Center,
                        ),
                    )
                }
            }
        }
    }
}

@Composable
private fun BankNotifStrip(
    count: Int,
    total: Double,
    currency: String,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .clip(UI.shapes.r4)
            .background(UI.colors.primary.copy(alpha = 0.14f))
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(28.dp)
                .clip(CircleShape)
                .background(UI.colors.primary),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = count.toString(),
                style = UI.typo.c.style(color = White, fontWeight = FontWeight.ExtraBold),
            )
        }

        Spacer(Modifier.width(12.dp))

        Column(Modifier.weight(1f)) {
            Text(
                text = stringResource(R.string.bank_notif_strip, count),
                style = UI.typo.b2.style(color = UI.colors.primary, fontWeight = FontWeight.Bold),
            )
            if (total > 0.0) {
                Text(
                    text = stringResource(R.string.bank_notif_unrecorded, "-${total.format(currency)} $currency"),
                    style = UI.typo.c.style(color = UI.colors.primary, fontWeight = FontWeight.SemiBold),
                )
            }
        }

        Spacer(Modifier.width(8.dp))

        Text(
            text = "›",
            style = UI.typo.h2.style(color = UI.colors.primary, fontWeight = FontWeight.Bold),
        )
    }
}

@Composable
internal fun BankNotifCard(
    item: BankNotif,
    currency: String,
    onAdd: () -> Unit,
    onSkip: () -> Unit,
) {
    val dash = UI.colors.primary.copy(alpha = 0.45f)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .padding(top = 12.dp)
            .clip(UI.shapes.r4)
            .background(UI.colors.medium)
            .drawBehind {
                drawRoundRect(
                    color = dash,
                    cornerRadius = CornerRadius(24.dp.toPx()),
                    style = Stroke(
                        width = 1.5.dp.toPx(),
                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 8f)),
                    ),
                )
            }
            .clickable(onClick = onAdd)
            .padding(horizontal = 20.dp, vertical = 16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .background(UI.colors.primary.copy(alpha = 0.14f)),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = item.app.take(2).uppercase(),
                    style = UI.typo.c.style(color = UI.colors.primary, fontWeight = FontWeight.ExtraBold),
                )
            }

            Spacer(Modifier.width(12.dp))

            Column(Modifier.weight(1f)) {
                Text(
                    text = item.label ?: item.app,
                    style = UI.typo.b2.style(fontWeight = FontWeight.ExtraBold),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = "${item.app} · ${Instant.ofEpochMilli(item.time).bankNotifTime()}",
                    style = UI.typo.c.style(color = UI.colors.gray, fontWeight = FontWeight.SemiBold),
                    maxLines = 1,
                )
            }

            Spacer(Modifier.width(8.dp))

            Text(
                text = "${if (item.transfer) "" else if (item.income) "+" else "-"}" +
                    "${item.amount.format(currency)} $currency",
                style = UI.typo.nB2.style(
                    color = when {
                        item.transfer -> UI.colors.pureInverse
                        item.income -> Green
                        else -> UI.colors.red
                    },
                    fontWeight = FontWeight.ExtraBold,
                ),
            )
        }

        Spacer(Modifier.height(12.dp))

        Row {
            IvyButton(
                modifier = Modifier.weight(1f),
                text = stringResource(R.string.skip),
                wrapContentMode = false,
                backgroundGradient = Gradient.solid(UI.colors.pure),
                textStyle = UI.typo.b2.style(color = UI.colors.pureInverse, fontWeight = FontWeight.Bold),
                onClick = onSkip,
            )

            Spacer(Modifier.width(8.dp))

            IvyButton(
                modifier = Modifier.weight(1f),
                text = stringResource(R.string.add),
                wrapContentMode = false,
                backgroundGradient = GradientIvy,
                onClick = onAdd,
            )
        }
    }
}

internal fun BankNotif.day(): LocalDate =
    Instant.ofEpochMilli(time).atZone(ZoneId.systemDefault()).toLocalDate()

private fun Instant.bankNotifTime(): String {
    val time = atZone(ZoneId.systemDefault())
    val pattern = if (time.toLocalDate() == LocalDate.now()) "HH.mm" else "d MMM, HH.mm"
    return DateTimeFormatter.ofPattern(pattern).format(time)
}

private const val HOME_CARD_LIMIT = 2
