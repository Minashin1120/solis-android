package com.solis.sns.ui

import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TabPosition
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp

/**
 * Short, responsive motion shared by navigation, tabs, and lists.
 *
 * Movement is deliberately small: enough to show where content came from,
 * without long fades, overshoot, or bounce during repeated use.
 */
object SolisMotion {
    const val TOP_LEVEL_MS = 150
    const val PUSH_MS = 220
    const val POP_MS = 180
    const val TAB_MS = 160
    const val LIST_FADE_MS = 120
    const val LIST_PLACEMENT_MS = 180

    val topLevelEnter: EnterTransition =
        fadeIn(tween(TOP_LEVEL_MS, easing = FastOutSlowInEasing)) +
            slideInHorizontally(tween(TOP_LEVEL_MS, easing = FastOutSlowInEasing)) { it / 24 } +
            scaleIn(tween(TOP_LEVEL_MS, easing = FastOutSlowInEasing), initialScale = 0.99f)

    val topLevelExit: ExitTransition =
        fadeOut(tween(110, easing = FastOutSlowInEasing)) +
            slideOutHorizontally(tween(110, easing = FastOutSlowInEasing)) { -it / 32 }

    val pushEnter: EnterTransition =
        fadeIn(tween(180, easing = FastOutSlowInEasing)) +
            slideInHorizontally(tween(PUSH_MS, easing = FastOutSlowInEasing)) { it / 6 }

    val pushExit: ExitTransition =
        fadeOut(tween(140, easing = FastOutSlowInEasing)) +
            slideOutHorizontally(tween(160, easing = FastOutSlowInEasing)) { -it / 12 }

    val popEnter: EnterTransition =
        fadeIn(tween(150, easing = FastOutSlowInEasing)) +
            slideInHorizontally(tween(POP_MS, easing = FastOutSlowInEasing)) { -it / 10 }

    val popExit: ExitTransition =
        fadeOut(tween(120, easing = FastOutSlowInEasing)) +
            slideOutHorizontally(tween(POP_MS, easing = FastOutSlowInEasing)) { it / 6 }
}

@Composable
fun SolisTabIndicator(
    tabPositions: List<TabPosition>,
    selectedTabIndex: Int,
    rounded: Boolean = false,
) {
    val current = tabPositions.getOrNull(selectedTabIndex) ?: return
    val indicatorOffset by animateDpAsState(
        targetValue = current.left,
        animationSpec = tween(SolisMotion.TAB_MS, easing = FastOutSlowInEasing),
        label = "tabIndicatorOffset",
    )
    val indicatorWidth by animateDpAsState(
        targetValue = current.width,
        animationSpec = tween(SolisMotion.TAB_MS, easing = FastOutSlowInEasing),
        label = "tabIndicatorWidth",
    )
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .wrapContentSize(Alignment.BottomStart),
    ) {
        Box(
            modifier = Modifier
                .offset(x = indicatorOffset)
                .width(indicatorWidth)
                .height(3.dp)
                .then(if (rounded) Modifier.clip(RoundedCornerShape(2.dp)) else Modifier)
                .background(MaterialTheme.colorScheme.primary),
        )
    }
}

// Fade only, no placement animation: when a new post lands and the feed
// re-ranks, animating every visible item to its new position makes the
// whole list visibly shuffle and stutter, especially right after posting.
fun LazyItemScope.solisAnimateItem(): Modifier = Modifier.animateItem(
    fadeInSpec = tween(SolisMotion.LIST_FADE_MS, easing = FastOutSlowInEasing),
    placementSpec = null,
    fadeOutSpec = tween(SolisMotion.LIST_FADE_MS, easing = FastOutSlowInEasing),
)
