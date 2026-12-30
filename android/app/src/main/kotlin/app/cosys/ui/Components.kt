package app.cosys.ui

import androidx.annotation.DrawableRes
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.ContainedLoadingIndicator
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.rememberSliderState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.toPath
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Matrix
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.graphics.shapes.Morph
import androidx.graphics.shapes.RoundedPolygon

/** A shape that draws [morph] at [progress], scaled to the bounds. */
class MorphShape(private val morph: Morph, private val progress: Float) : Shape {
    private val path = Path()
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        morph.toPath(progress, path)
        path.transform(Matrix().apply { scale(size.width, size.height) })
        return Outline.Generic(path)
    }
}

/**
 * An icon inside a Material shape. A new [shape] is morphed into, and it can turn slowly.
 * With [onTap] it's a toy: it squeezes under the finger.
 */
@Composable
fun ShapeBadge(
    shape: RoundedPolygon,
    container: Color,
    content: Color,
    @DrawableRes icon: Int,
    modifier: Modifier = Modifier,
    size: Dp = 88.dp,
    spinning: Boolean = false,
    onTap: (() -> Unit)? = null,
) {
    // The shape it's coming from, and the one it's going to.
    var ends by remember { mutableStateOf(shape to shape) }
    val progress = remember { Animatable(1f) }
    val spatial = MaterialTheme.motionScheme.slowSpatialSpec<Float>()
    LaunchedEffect(shape) {
        if (ends.second === shape) return@LaunchedEffect
        ends = ends.second to shape
        progress.snapTo(0f)
        progress.animateTo(1f, spatial)
    }
    val morph = remember(ends) { Morph(ends.first, ends.second) }
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val squeeze by animateFloatAsState(if (pressed) 0.86f else 1f, MaterialTheme.motionScheme.fastSpatialSpec(), label = "squeeze")
    val color by animateColorAsState(container, MaterialTheme.motionScheme.defaultEffectsSpec(), label = "badge")
    // Read only while drawing, so that turning doesn't recompose anything.
    val angle = if (spinning) rememberInfiniteTransition(label = "spin")
        .animateFloat(0f, 360f, infiniteRepeatable(tween(16_000, easing = LinearEasing)), label = "angle") else null
    val tap = if (onTap == null) Modifier else Modifier.clickable(interaction, indication = null, onClick = onTap).clearAndSetSemantics {}
    Box(modifier.size(size).then(tap).graphicsLayer { scaleX = squeeze; scaleY = squeeze }, contentAlignment = Alignment.Center) {
        Box(
            Modifier.size(size)
                .graphicsLayer { rotationZ = angle?.value ?: 0f }
                .clip(MorphShape(morph, progress.value))
                .drawBehind { drawRect(color) },
        )
        Icon(painterResource(icon), contentDescription = null, tint = content, modifier = Modifier.size(size * 0.42f))
    }
}

/** Room the floating bar takes at the bottom of the pages it's on. */
val LocalBarSpace = compositionLocalOf { 0.dp }

/** Lists stay readable on a tablet or an unfolded phone. */
private val PageWidth = 640.dp

/** Page with a large flexible app bar that collapses as the list scrolls. */
@Composable
fun Page(
    title: String,
    subtitle: String? = null,
    onBack: (() -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {},
    content: LazyListScope.() -> Unit,
) {
    val behavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface).nestedScroll(behavior.nestedScrollConnection)) {
        LargeFlexibleTopAppBar(
            title = { Text(title, maxLines = 1) },
            subtitle = subtitle?.let { { Text(it, maxLines = 1) } },
            navigationIcon = {
                if (onBack != null) FilledTonalIconButton(
                    onClick = onBack, shapes = IconButtonDefaults.shapes(),
                    colors = IconButtonDefaults.filledTonalIconButtonColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
                    modifier = Modifier.padding(start = 8.dp),
                ) { Icon(painterResource(app.cosys.R.drawable.ic_arrow_back), contentDescription = "Back") }
            },
            actions = actions,
            colors = TopAppBarDefaults.topAppBarColors(
                containerColor = MaterialTheme.colorScheme.surface,
                scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainer,
            ),
            scrollBehavior = behavior,
        )
        PageList(content = content)
    }
}

@Composable
fun PageList(top: Dp = 8.dp, content: LazyListScope.() -> Unit) {
    val bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding() + LocalBarSpace.current + 24.dp
    BoxWithConstraints(Modifier.fillMaxSize().imePadding()) {
        val side = ((maxWidth - PageWidth) / 2).coerceAtLeast(16.dp)
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = side, end = side, top = top, bottom = bottom), content = content)
    }
}

@Composable
fun SectionLabel(text: String, modifier: Modifier = Modifier) {
    Text(
        text, style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onSurface,
        modifier = modifier.semantics { heading() }.padding(start = 8.dp, top = 32.dp, bottom = 12.dp),
    )
}

/** A column of segmented list rows: one rounded group with small gaps, as in M3 Expressive settings. */
@Composable
fun Group(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap), content = content)
}

@Composable
fun GroupRow(
    index: Int,
    count: Int,
    title: String,
    supporting: String? = null,
    onClick: (() -> Unit)? = null,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
) {
    val colors = ListItemDefaults.segmentedColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)
    val shapes = ListItemDefaults.segmentedShapes(index = index, count = count)
    val sup: (@Composable () -> Unit)? = supporting?.let { { Text(it) } }
    if (onClick == null) {
        SegmentedListItem(shapes = shapes, colors = colors, leadingContent = leading, trailingContent = trailing, supportingContent = sup) { Text(title) }
    } else {
        SegmentedListItem(onClick = onClick, shapes = shapes, colors = colors, leadingContent = leading, trailingContent = trailing, supportingContent = sup) { Text(title) }
    }
}

/** Small tonal icon in a Material shape, for list rows. */
@Composable
fun RowIcon(
    @DrawableRes icon: Int, container: Color = MaterialTheme.colorScheme.secondaryContainer, content: Color = MaterialTheme.colorScheme.onSecondaryContainer,
    shape: RoundedPolygon = MaterialShapes.Cookie4Sided, description: String? = null, size: Dp = 44.dp,
) {
    Box(
        Modifier.size(size).clip(remember(shape) { MorphShape(Morph(shape, shape), 0f) }).background(container),
        contentAlignment = Alignment.Center,
    ) { Icon(painterResource(icon), contentDescription = description, tint = content, modifier = Modifier.size(size * 0.55f)) }
}

/** Two tiles side by side: the pressed one swells and pushes the other away, as in an expressive button group. */
@Composable
fun TilePair(modifier: Modifier = Modifier, content: @Composable TilePairScope.() -> Unit) {
    Row(modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(8.dp)) { TilePairScope(this).content() }
}

class TilePairScope(private val row: RowScope) {
    @Composable
    fun Modifier.swell(interaction: InteractionSource): Modifier {
        val pressed by interaction.collectIsPressedAsState()
        val weight by animateFloatAsState(if (pressed) 1.14f else 1f, MaterialTheme.motionScheme.fastSpatialSpec(), label = "swell")
        return with(row) { this@swell.weight(weight).fillMaxHeight() }
    }
    fun Modifier.share(): Modifier = with(row) { this@share.weight(1f).fillMaxHeight() }
}

/**
 * A big tappable tile: a shape with the icon on top, label and state below. Turned on, its corners open up, its icon's shape
 * changes and it takes the primary color.
 */
@Composable
fun ActionTile(
    @DrawableRes icon: Int,
    label: String,
    state: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    active: Boolean = false,
    enabled: Boolean = true,
    busy: Boolean = false,
    toggle: Boolean = false,
    container: Color = MaterialTheme.colorScheme.surfaceContainerHigh,
    content: Color = MaterialTheme.colorScheme.onSurface,
    shape: RoundedPolygon = MaterialShapes.Circle,
    interaction: MutableInteractionSource = remember { MutableInteractionSource() },
) {
    val pressed by interaction.collectIsPressedAsState()
    val scheme = MaterialTheme.colorScheme
    val haptics = LocalHapticFeedback.current
    val corner by animateDpAsState(if (pressed) 18.dp else if (active) 44.dp else 28.dp, MaterialTheme.motionScheme.fastSpatialSpec(), label = "corner")
    val fill by animateColorAsState(when { !enabled -> scheme.surfaceContainer; active -> scheme.primary; else -> container }, MaterialTheme.motionScheme.defaultEffectsSpec(), label = "fill")
    val ink = when { !enabled -> scheme.onSurface.copy(alpha = 0.38f); active -> scheme.onPrimary; else -> content }
    Surface(
        onClick = {
            haptics.performHapticFeedback(if (!toggle) HapticFeedbackType.ContextClick else if (active) HapticFeedbackType.ToggleOff else HapticFeedbackType.ToggleOn)
            onClick()
        },
        enabled = enabled, interactionSource = interaction,
        shape = RoundedCornerShape(corner.coerceAtLeast(0.dp)), color = fill, contentColor = ink,
        modifier = modifier.semantics { if (toggle) { role = Role.Switch; toggleableState = ToggleableState(active) } },
    ) {
        Column(Modifier.padding(18.dp)) {
            Box(Modifier.size(52.dp), contentAlignment = Alignment.Center) {
                if (busy) ContainedLoadingIndicator(Modifier.size(52.dp), containerColor = ink.copy(alpha = 0.14f), indicatorColor = ink)
                else ShapeBadge(
                    if (active) MaterialShapes.Cookie9Sided else shape, size = 52.dp,
                    container = if (active) scheme.primaryContainer else ink.copy(alpha = if (enabled) 0.12f else 0.06f),
                    content = if (active) scheme.onPrimaryContainer else ink, icon = icon,
                )
            }
            Spacer(Modifier.height(18.dp).weight(1f, fill = false))
            Text(label, style = MaterialTheme.typography.titleMedium, maxLines = 2)
            Text(state, style = MaterialTheme.typography.bodyMedium, color = ink.copy(alpha = if (enabled) 0.8f else 0.38f), maxLines = 3, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
fun Card(
    modifier: Modifier = Modifier, color: Color = MaterialTheme.colorScheme.surfaceContainer, corner: Dp = 32.dp,
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(shape = RoundedCornerShape(corner), color = color, modifier = modifier.fillMaxWidth()) {
        Column(Modifier.padding(20.dp), content = content)
    }
}

/** One of a few, as joined buttons: the chosen one rounds off. */
@Composable
fun Choice(options: List<String>, selected: Int, onSelect: (Int) -> Unit, modifier: Modifier = Modifier) {
    val haptics = LocalHapticFeedback.current
    Row(modifier.fillMaxWidth().selectableGroup(), horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween)) {
        options.forEachIndexed { i, label ->
            ToggleButton(
                checked = i == selected,
                onCheckedChange = { if (i != selected) { haptics.performHapticFeedback(HapticFeedbackType.SegmentTick); onSelect(i) } },
                shapes = when (i) {
                    0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                    options.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                    else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                },
                modifier = Modifier.weight(1f).heightIn(min = 48.dp).semantics { role = Role.RadioButton },
            ) { Text(label, maxLines = 1) }
        }
    }
}

/** A thick 0-1 slider with its icon inside the track. */
@Composable
fun ThickSlider(
    value: Float, onChange: (Float) -> Unit, onDone: () -> Unit, label: String, @DrawableRes icon: Int,
    modifier: Modifier = Modifier, height: Dp = 56.dp, enabled: Boolean = true,
) {
    val state = rememberSliderState(value)
    LaunchedEffect(value) { state.value = value }
    val interaction = remember { MutableInteractionSource() }
    val scheme = MaterialTheme.colorScheme
    val colors = SliderDefaults.colors(inactiveTrackColor = scheme.secondaryContainer)
    Box(modifier, contentAlignment = Alignment.CenterStart) {
        Slider(
            state = state, onValueChange = { state.value = it; onChange(it) }, onValueChangeFinished = onDone, enabled = enabled,
            colors = colors, interactionSource = interaction, modifier = Modifier.semantics { contentDescription = label },
            thumb = { SliderDefaults.Thumb(interaction, colors = colors, enabled = enabled, thumbSize = DpSize(4.dp, height + 12.dp)) },
            track = { SliderDefaults.Track(it, trackCornerSize = height * 0.32f, modifier = Modifier.height(height), enabled = enabled, colors = colors, drawStopIndicator = null) },
        )
        // On the filled part once that reaches past it.
        val covered = state.value > 0.2f
        val tint by animateColorAsState(if (covered) scheme.onPrimary else scheme.onSecondaryContainer, label = "icon")
        // Under 20% the thumb would run into it.
        val fade by animateFloatAsState(if (state.value in 0.02f..0.2f) 0f else 1f, label = "fade")
        Icon(painterResource(icon), contentDescription = null, tint = tint, modifier = Modifier.padding(start = 18.dp).size(24.dp).graphicsLayer { alpha = fade })
    }
}
