package com.exchip.offzone

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/**
 * Bottom sheet for unlocking and placing/removing the 8 16-bit pixel room items.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun NookRoomShopSheet(
    habitat: RoomHabitatState,
    onDismiss: () -> Unit,
    onActionFeedback: ((String) -> Unit)? = null,
) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val items = RoomHabitatStore.catalog
    val insufficientMsg = stringResource(R.string.room_shop_not_enough_credits)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        modifier = Modifier.statusBarsPadding(),
        containerColor = Butter,
        contentColor = Ink,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = stringResource(R.string.room_shop_title),
                        style = MaterialTheme.typography.headlineSmall,
                        color = Ink,
                    )
                    Text(
                        text = stringResource(R.string.room_shop_earn_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = InkMuted,
                    )
                }
                Surface(
                    color = AccentSoft,
                    shape = RoundedCornerShape(999.dp),
                    border = BorderStroke(1.5.dp, Pine.copy(alpha = 0.35f)),
                ) {
                    Text(
                        text = "★ ${habitat.credits}",
                        style = MaterialTheme.typography.titleMedium.copy(
                            fontWeight = FontWeight.Bold,
                            fontFeatureSettings = "tnum",
                        ),
                        color = AccentInk,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp),
                    )
                }
            }

            // 2-column grid (collapses to 1 column at high fontScale >= 1.35x to prevent label crowding)
            val cols = if (androidx.compose.ui.platform.LocalDensity.current.fontScale >= 1.35f) 1 else 2
            items.chunked(cols).forEach { rowItems ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    rowItems.forEach { spec ->
                        val unlocked = spec.id in habitat.unlockedIds
                        val placed = spec.id in habitat.placedIds
                        val canAfford = habitat.credits >= spec.cost
                        RoomShopItemCard(
                            spec = spec,
                            unlocked = unlocked,
                            placed = placed,
                            canAfford = canAfford,
                            modifier = Modifier.weight(1f),
                            onClick = {
                                val res = RoomHabitatStore.unlockOrTogglePlace(context, spec.id)
                                when (res) {
                                    UnlockResult.UNLOCKED_AND_PLACED, UnlockResult.PLACED -> haptic.confirm()
                                    UnlockResult.REMOVED -> haptic.segmentTick()
                                    UnlockResult.INSUFFICIENT_CREDITS -> {
                                        haptic.segmentTick()
                                        onActionFeedback?.invoke(insufficientMsg)
                                    }
                                }
                            },
                        )
                    }
                    if (cols == 2 && rowItems.size == 1) {
                        Spacer(Modifier.weight(1f))
                    }
                }
            }
        }
    }
}

@Composable
private fun RoomShopItemCard(
    spec: RoomItemSpec,
    unlocked: Boolean,
    placed: Boolean,
    canAfford: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val bitmap = rememberPixelBitmap(spec.drawableRes)
    val borderColor = when {
        placed -> Pine
        unlocked -> PineLine
        canAfford -> PineHairline
        else -> PineHairline
    }
    val badgeBg = when {
        placed -> AccentSoft
        unlocked -> Mint
        canAfford -> Pine
        else -> Mint
    }
    val badgeFg = when {
        placed -> AccentInk
        unlocked -> Ink
        canAfford -> OnPine
        else -> InkMuted
    }
    val badgeText = when {
        placed -> stringResource(R.string.room_shop_placed)
        unlocked -> stringResource(R.string.room_shop_owned)
        else -> "★ ${spec.cost}"
    }

    Surface(
        shape = RoundedCornerShape(18.dp),
        color = WarmIvory,
        border = BorderStroke(1.5.dp, borderColor),
        modifier = modifier
            .clip(RoundedCornerShape(18.dp))
            .clickable(role = Role.Button, onClick = onClick),
    ) {
        Column(
            modifier = Modifier.padding(10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(64.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(if (placed) AccentSoft.copy(alpha = 0.55f) else Butter),
                contentAlignment = Alignment.Center,
            ) {
                Image(
                    bitmap = bitmap,
                    contentDescription = stringResource(spec.nameRes),
                    filterQuality = FilterQuality.None,
                    contentScale = ContentScale.Fit,
                    modifier = if (spec.id == RoomItemId.RUG) {
                        Modifier.size(68.dp).padding(bottom = 2.dp)
                    } else {
                        Modifier.size(56.dp)
                    },
                )
            }
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = stringResource(spec.nameRes),
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = Ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = stringResource(spec.descRes),
                    style = MaterialTheme.typography.bodySmall,
                    color = InkMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Surface(
                color = badgeBg,
                shape = RoundedCornerShape(999.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Box(
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = badgeText,
                        style = MaterialTheme.typography.labelMedium.copy(
                            fontWeight = FontWeight.Bold,
                            fontFeatureSettings = "tnum",
                        ),
                        color = badgeFg,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}
