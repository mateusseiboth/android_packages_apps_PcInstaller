package org.lineageos.pcinstaller.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.lineageos.pcinstaller.R

private val PAGE_WIDTH = 840.dp
/** Pages that lay their cards in a grid use the room a large window gives. */
val WIDE_PAGE_WIDTH = 1280.dp
private val HERO_WIDTH = 640.dp
private val SHELL_WIDTH = 1360.dp
private val RAIL_WIDTH = 272.dp

/** From this width the steps stand on the left; narrower windows get them on top. */
private val WIDE_WIDTH = 880.dp
private val COMPACT_WIDTH = 520.dp

private val STEP_TITLES = listOf(
    R.string.step_welcome, R.string.step_disk, R.string.step_options, R.string.step_review, R.string.step_install,
)

/** The number of steps: past the last one, every step is done. */
val STEP_COUNT = STEP_TITLES.size

/** The main action of a page, bottom right; Enter does it when nothing else has the key. */
class PrimaryAction(val label: String, val onClick: () -> Unit, val isEnabled: Boolean = true, val icon: ImageVector? = null)

/**
 * The window of the installer: a centered container on the window's color, with the steps on the left on a wide
 * window or on top of the page on a narrow one. [step] is the current step (STEP_COUNT: all done), null for pages
 * that have no steps.
 */
@Composable
fun InstallerShell(step: Int?, content: @Composable () -> Unit) {
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surfaceContainer) {
        BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding(), contentAlignment = Alignment.TopCenter) {
            val gutter = mapOf(true to 12.dp, false to 24.dp).getValue(maxWidth < COMPACT_WIDTH)
            val layout = when {
                step == null -> ShellLayout.PLAIN
                maxWidth >= WIDE_WIDTH -> ShellLayout.RAIL
                else -> ShellLayout.HEADER
            }
            Box(Modifier.widthIn(max = SHELL_WIDTH).fillMaxSize().padding(gutter)) { layout.draw(step ?: 0, gutter, content) }
        }
    }
}

/** How the steps sit next to the page. */
private enum class ShellLayout {
    PLAIN {
        @Composable override fun draw(step: Int, gutter: Dp, content: @Composable () -> Unit) = content()
    },
    RAIL {
        @Composable override fun draw(step: Int, gutter: Dp, content: @Composable () -> Unit) {
            Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(gutter)) {
                StepRail(step, Modifier.width(RAIL_WIDTH).fillMaxHeight())
                Box(Modifier.weight(1f).fillMaxHeight()) { content() }
            }
        }
    },
    HEADER {
        @Composable override fun draw(step: Int, gutter: Dp, content: @Composable () -> Unit) {
            Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(GAP)) {
                StepHeader(step)
                Box(Modifier.weight(1f).fillMaxWidth()) { content() }
            }
        }
    };

    @Composable abstract fun draw(step: Int, gutter: Dp, content: @Composable () -> Unit)
}

@Composable
private fun StepRail(current: Int, modifier: Modifier = Modifier) {
    Surface(modifier, shape = CARD_SHAPE, color = MaterialTheme.colorScheme.surface) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Image(
                painterResource(R.drawable.capybara_installer), null,
                Modifier.size(72.dp).padding(bottom = 4.dp),
            )
            Text(
                stringResource(R.string.app_name),
                Modifier.padding(start = 4.dp, bottom = 16.dp),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
            )
            STEP_TITLES.forEachIndexed { index, title -> StepRow(index, current, stringResource(title)) }
        }
    }
}

@Composable
private fun StepRow(index: Int, current: Int, title: String) {
    val colors = MaterialTheme.colorScheme
    val isCurrent = index == current
    val background by animateColorAsState(
        (colors.primaryContainer.takeIf { isCurrent } ?: colors.surface), motionSpec(), label = "step-row",
    )
    val description = stringResource(R.string.step_of, index + 1, STEP_COUNT) + ", " + title
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).clip(PILL_SHAPE).background(background)
            .padding(horizontal = 12.dp).semantics(mergeDescendants = true) { contentDescription = description },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        StepDot(index, current)
        Text(
            title,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold.takeIf { isCurrent } ?: FontWeight.Normal,
            color = colors.onPrimaryContainer.takeIf { isCurrent } ?: colors.onSurfaceVariant,
        )
    }
}

/** A done step is a check, the current one and the next ones show their number. */
@Composable
private fun StepDot(index: Int, current: Int) {
    val colors = MaterialTheme.colorScheme
    val isDone = index < current
    val isReached = index <= current
    val fill by animateColorAsState(
        colors.primary.takeIf { isReached } ?: colors.surfaceContainerHighest, motionSpec(), label = "step-dot",
    )
    val on = colors.onPrimary.takeIf { isReached } ?: colors.onSurfaceVariant
    Box(Modifier.size(32.dp).clip(CircleShape).background(fill), contentAlignment = Alignment.Center) {
        if (isDone) Icon(Icons.Rounded.Check, null, Modifier.size(20.dp), tint = on)
        if (!isDone) Text("${index + 1}", style = MaterialTheme.typography.labelLarge.tabular(), color = on)
    }
}

/** The steps on top of a narrow window: where the person is, and a bar of segments. */
@Composable
private fun StepHeader(current: Int) {
    val colors = MaterialTheme.colorScheme
    val shown = current.coerceAtMost(STEP_COUNT - 1)
    Surface(Modifier.fillMaxWidth(), shape = CARD_SHAPE, color = colors.surface) {
        Column(Modifier.padding(horizontal = 20.dp, vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringResource(R.string.step_of, shown + 1, STEP_COUNT),
                    style = MaterialTheme.typography.labelLarge,
                    color = colors.primary,
                    modifier = Modifier.weight(1f),
                )
                Text(stringResource(STEP_TITLES[shown]), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                STEP_TITLES.indices.forEach { index ->
                    val fill by animateColorAsState(
                        colors.primary.takeIf { index <= current } ?: colors.outlineVariant, motionSpec(), label = "step-bar",
                    )
                    Box(Modifier.weight(1f).height(6.dp).clip(PILL_SHAPE).background(fill))
                }
            }
        }
    }
}

/** What Esc and Enter do on a page, when nothing in it took the key first. */
private fun pageKeys(onBack: (() -> Unit)?, primary: PrimaryAction?): Map<Key, (() -> Unit)?> {
    val enter = primary?.takeIf { it.isEnabled }?.onClick
    return mapOf(Key.Escape to onBack, Key.Enter to enter, Key.NumPadEnter to enter)
}

/**
 * A page of the installer: icon tile, big title and text on top, the content as cards, and an action bar pinned
 * at the bottom: Back on the left, the main action on the right. Esc goes back and Enter does the main action.
 */
@Composable
fun Page(
    icon: ImageVector,
    title: String,
    body: String?,
    maxWidth: Dp = PAGE_WIDTH,
    onBack: (() -> Unit)? = null,
    isBusy: Boolean = false,
    primary: PrimaryAction? = null,
    content: @Composable ColumnScope.() -> Unit = {},
) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    val keys = pageKeys(onBack, primary)
    Box(
        Modifier.fillMaxSize()
            .onKeyEvent { event ->
                val handler = keys[event.key].takeIf { event.type == KeyEventType.KeyDown && !isBusy }
                handler?.invoke()
                handler != null
            }
            .focusRequester(focus).focusable(),
        contentAlignment = Alignment.TopCenter,
    ) {
        Column(Modifier.widthIn(max = maxWidth).fillMaxSize()) {
            Column(
                Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(GAP),
            ) {
                Header(icon, title, body)
                content()
            }
            if (onBack != null || primary != null) ActionBar(onBack, isBusy, primary)
        }
    }
}

@Composable
private fun ActionBar(onBack: (() -> Unit)?, isBusy: Boolean, primary: PrimaryAction?) {
    Surface(Modifier.fillMaxWidth().padding(top = GAP), shape = CARD_SHAPE, color = MaterialTheme.colorScheme.surface) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            onBack?.let { BackButton(it, enabled = !isBusy) }
            Spacer(Modifier.weight(1f))
            if (isBusy) BusyIndicator()
            primary?.let { MainButton(it.label, enabled = it.isEnabled && !isBusy, icon = it.icon, onClick = it.onClick) }
        }
    }
}

@Composable
private fun Header(icon: ImageVector, title: String, body: String?) {
    Column(Modifier.padding(top = 4.dp, bottom = 4.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            IconTile(icon, Accent.PRIMARY, size = 64.dp, shape = RoundedCornerShape(20.dp))
            Text(title, Modifier.weight(1f), style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.SemiBold)
        }
        body?.let { Text(it, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
}

/** The capybara, growing in as the page appears; a small icon over its corner says when something went wrong. */
@Composable
private fun HeroArt(size: Dp, badge: ImageVector?, accent: Accent) {
    val shown = animatedFraction(1f, "hero-art")
    Box(Modifier.size(size).graphicsLayer { scaleX = 0.85f + 0.15f * shown; scaleY = scaleX; alpha = shown }) {
        Image(painterResource(R.drawable.capybara_installer), null, Modifier.fillMaxSize())
        badge?.let { Box(Modifier.align(Alignment.BottomEnd)) { IconTile(it, accent, size = size / 3, shape = CircleShape) } }
    }
}

/** A centered card for the pages that say one thing: welcome, finished, failed. */
@Composable
fun HeroPage(
    title: String,
    body: String?,
    accent: Accent = Accent.PRIMARY,
    badge: ImageVector? = null,
    onBack: (() -> Unit)? = null,
    primary: PrimaryAction? = null,
    actions: @Composable RowScope.() -> Unit = {},
    content: @Composable ColumnScope.() -> Unit = {},
) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    val keys = pageKeys(onBack, primary)
    BoxWithConstraints(
        Modifier.fillMaxSize()
            .onKeyEvent { event ->
                val handler = keys[event.key].takeIf { event.type == KeyEventType.KeyDown }
                handler?.invoke()
                handler != null
            }
            .focusRequester(focus).focusable(),
        contentAlignment = Alignment.Center,
    ) {
        val artSize = mapOf(true to 200.dp, false to 112.dp).getValue(maxHeight > 700.dp)
        Box(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), contentAlignment = Alignment.Center) {
            Surface(Modifier.widthIn(max = HERO_WIDTH).fillMaxWidth(), shape = CARD_SHAPE, color = MaterialTheme.colorScheme.surface) {
                Column(
                    Modifier.padding(horizontal = 32.dp, vertical = 32.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    HeroArt(artSize, badge, accent)
                    Text(title, style = MaterialTheme.typography.displaySmall, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
                    body?.let {
                        Text(it, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
                    }
                    content()
                    Row(
                        Modifier.padding(top = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        actions()
                        primary?.let { MainButton(it.label, enabled = it.isEnabled, icon = it.icon, onClick = it.onClick) }
                    }
                }
            }
        }
    }
}
