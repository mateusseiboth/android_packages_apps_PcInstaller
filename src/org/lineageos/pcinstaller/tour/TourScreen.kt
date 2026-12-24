package org.lineageos.pcinstaller.tour

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import org.lineageos.pcinstaller.R
import org.lineageos.pcinstaller.ui.BackButton
import org.lineageos.pcinstaller.ui.LocalReducedMotion
import org.lineageos.pcinstaller.ui.MainButton
import org.lineageos.pcinstaller.ui.PILL_SHAPE
import org.lineageos.pcinstaller.ui.motionSpec
import org.lineageos.pcinstaller.ui.rememberReducedMotion

private val LAST_PAGE = TOUR_PAGES.lastIndex

/** Below this width the illustration steps aside and the text takes the whole window. */
private val ART_MIN_WIDTH = 720.dp
private val HERO_SHAPE = RoundedCornerShape(28.dp)

/**
 * The tour window: the pages side by side (swipe, arrow keys, Page Up and Page Down, the dots or the buttons move
 * between them; Home and End jump to the first and the last; Esc closes), Back and Next at the bottom.
 */
@Composable
fun TourApp(actions: TourActions) {
    CompositionLocalProvider(LocalReducedMotion provides rememberReducedMotion()) {
        val pager = rememberPagerState { TOUR_PAGES.size }
        val scope = rememberCoroutineScope()
        val spec = motionSpec<Float>()
        val goTo: (Int) -> Unit = { page -> scope.launch { pager.animateScrollToPage(page.coerceIn(0, LAST_PAGE), animationSpec = spec) } }
        val focus = remember { FocusRequester() }
        LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
        Surface(
            Modifier.fillMaxSize()
                .onPreviewKeyEvent { event ->
                    val handler = tourKeys(pager.targetPage, goTo, actions.onClose)[event.key].takeIf { event.type == KeyEventType.KeyDown }
                    handler?.invoke()
                    handler != null
                }
                .focusRequester(focus).focusable(),
            color = MaterialTheme.colorScheme.surface,
        ) {
            Column(Modifier.fillMaxSize().safeDrawingPadding()) {
                HorizontalPager(pager, Modifier.weight(1f).fillMaxWidth(), beyondViewportPageCount = 1) { index ->
                    TourPageView(index, actions, onSkip = { goTo(LAST_PAGE) })
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
                TourFooter(pager, goTo)
            }
        }
    }
}

/** What the keys do on the page [current]. */
private fun tourKeys(current: Int, goTo: (Int) -> Unit, onClose: () -> Unit): Map<Key, () -> Unit> = mapOf(
    Key.DirectionRight to { goTo(current + 1) },
    Key.PageDown to { goTo(current + 1) },
    Key.DirectionLeft to { goTo(current - 1) },
    Key.PageUp to { goTo(current - 1) },
    Key.MoveHome to { goTo(0) },
    Key.MoveEnd to { goTo(LAST_PAGE) },
    Key.Escape to onClose,
)

@Composable
private fun TourPageView(index: Int, actions: TourActions, onSkip: () -> Unit) {
    val page = TOUR_PAGES[index]
    BoxWithConstraints(Modifier.fillMaxSize().padding(start = 24.dp, top = 24.dp, end = 32.dp, bottom = 8.dp)) {
        val showsArt = maxWidth >= ART_MIN_WIDTH
        Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(28.dp)) {
            if (showsArt) Hero(page, index, Modifier.weight(0.41f).fillMaxHeight())
            PageText(page, index, actions, onSkip, Modifier.weight(0.59f).fillMaxHeight())
        }
    }
}

/** The illustration on its tinted panel, with the page number on its corner. */
@Composable
private fun Hero(page: TourPage, index: Int, modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    Box(modifier.clip(HERO_SHAPE).background(colors.primaryContainer), contentAlignment = Alignment.Center) {
        TourArt(page.art, Modifier.fillMaxWidth(0.86f).fillMaxHeight(0.86f).heightIn(max = 380.dp))
        Text(
            stringResource(R.string.tour_page_of, index + 1, TOUR_PAGES.size),
            Modifier.align(Alignment.TopStart).padding(start = 18.dp, top = 16.dp)
                .clip(PILL_SHAPE).background(colors.surface.copy(alpha = 0.55f)).padding(horizontal = 10.dp, vertical = 4.dp),
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
            color = colors.onPrimaryContainer,
        )
    }
}

/** The page's words, centered in the height, with Skip on the top right of every page but the last. */
@Composable
private fun PageText(page: TourPage, index: Int, actions: TourActions, onSkip: () -> Unit, modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    BoxWithConstraints(modifier) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).heightIn(min = maxHeight)
                .padding(top = 8.dp, bottom = 8.dp, end = 4.dp),
            verticalArrangement = Arrangement.Center,
        ) {
            Text(
                stringResource(page.eyebrow).uppercase(),
                style = MaterialTheme.typography.labelLarge.copy(letterSpacing = 0.8.sp),
                fontWeight = FontWeight.SemiBold,
                color = colors.tertiary,
            )
            Spacer(Modifier.height(8.dp))
            Text(stringResource(page.title), style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Medium)
            Spacer(Modifier.height(12.dp))
            Text(richText(page.lead), style = leadStyle(), color = colors.onSurfaceVariant)
            Spacer(Modifier.height(20.dp))
            page.body.Content(actions)
        }
        if (index != LAST_PAGE) {
            TextButton(onClick = onSkip, modifier = Modifier.align(Alignment.TopEnd)) { Text(stringResource(R.string.tour_skip)) }
        }
    }
}

/** Back on the left, the dots in the middle, Next on the right; Back hides on the first page, Next on the last. */
@Composable
private fun TourFooter(pager: PagerState, goTo: (Int) -> Unit) {
    val current = pager.targetPage
    val isFirst = current == 0
    val isLast = current == LAST_PAGE
    Box(Modifier.fillMaxWidth().height(72.dp).padding(horizontal = 24.dp)) {
        Box(Modifier.align(Alignment.CenterStart).alpha(0f.takeIf { isFirst } ?: 1f)) {
            BackButton(onBack = { goTo(current - 1) }, enabled = !isFirst)
        }
        Dots(current, goTo, Modifier.align(Alignment.Center))
        Box(Modifier.align(Alignment.CenterEnd).alpha(0f.takeIf { isLast } ?: 1f)) {
            MainButton(
                stringResource(R.string.tour_start.takeIf { isFirst } ?: R.string.tour_next),
                enabled = !isLast,
                icon = Icons.AutoMirrored.Rounded.ArrowForward,
                onClick = { goTo(current + 1) },
            )
        }
    }
}

@Composable
private fun Dots(current: Int, goTo: (Int) -> Unit, modifier: Modifier) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        TOUR_PAGES.indices.forEach { index -> Dot(index, index == current) { goTo(index) } }
    }
}

@Composable
private fun Dot(index: Int, isCurrent: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val width by animateDpAsState((26.dp.takeIf { isCurrent } ?: 9.dp), motionSpec(), label = "dot-width")
    val fill by animateColorAsState((colors.primary.takeIf { isCurrent } ?: colors.outlineVariant), motionSpec(), label = "dot-fill")
    val description = stringResource(R.string.tour_page_of, index + 1, TOUR_PAGES.size)
    // The dot is small; the area that takes the click is not.
    Box(
        Modifier.clip(PILL_SHAPE).clickable(onClick = onClick).padding(horizontal = 4.dp, vertical = 14.dp)
            .semantics { contentDescription = description },
    ) {
        Box(Modifier.size(width, 9.dp).clip(PILL_SHAPE).background(fill))
    }
}
