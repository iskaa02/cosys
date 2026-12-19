package app.cosys.ui

import androidx.annotation.DrawableRes
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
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
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Matrix
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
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
 * The expressive "badge": an icon inside a Material shape that morphs between two shapes and can spin slowly.
 * Used for the Mac link (soft burst while waiting, cookie when connected).
 */
@Composable
fun MorphBadge(
    from: RoundedPolygon,
    to: RoundedPolygon,
    atEnd: Boolean,
    spinning: Boolean,
    container: Color,
    content: Color,
    @DrawableRes icon: Int,
    modifier: Modifier = Modifier,
    size: androidx.compose.ui.unit.Dp = 88.dp,
) {
    val morph = remember(from, to) { Morph(from, to) }
    val progress = remember { Animatable(if (atEnd) 1f else 0f) }
    val spatial = MaterialTheme.motionScheme.slowSpatialSpec<Float>()
    LaunchedEffect(atEnd) { progress.animateTo(if (atEnd) 1f else 0f, spatial) }
    val spin = rememberInfiniteTransition(label = "spin")
    val angle by spin.animateFloat(0f, 360f, infiniteRepeatable(tween(14_000, easing = LinearEasing), RepeatMode.Restart), label = "angle")
    Box(modifier.size(size), contentAlignment = Alignment.Center) {
        Box(
            Modifier.size(size)
                .graphicsLayer { rotationZ = if (spinning) angle else 0f }
                .clip(MorphShape(morph, progress.value))
                .background(container),
        )
        Icon(painterResource(icon), contentDescription = null, tint = content, modifier = Modifier.size(size * 0.42f))
    }
}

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
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 32.dp),
            content = content,
        )
    }
}

@Composable
fun SectionLabel(text: String, modifier: Modifier = Modifier) {
    Text(
        text, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary,
        modifier = modifier.padding(start = 16.dp, top = 24.dp, bottom = 8.dp),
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
fun RowIcon(@DrawableRes icon: Int, container: Color = MaterialTheme.colorScheme.secondaryContainer, content: Color = MaterialTheme.colorScheme.onSecondaryContainer, shape: RoundedPolygon = MaterialShapes.Cookie4Sided) {
    Box(
        Modifier.size(40.dp).clip(remember(shape) { MorphShape(Morph(shape, shape), 0f) }).background(container),
        contentAlignment = Alignment.Center,
    ) { Icon(painterResource(icon), contentDescription = null, tint = content, modifier = Modifier.size(22.dp)) }
}

/**
 * A big tappable action tile: icon on top, label and state below. Squishes and rounds further when pressed.
 */
@Composable
fun ActionTile(
    @DrawableRes icon: Int,
    label: String,
    state: String,
    active: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scheme = MaterialTheme.colorScheme
    val corner = androidx.compose.animation.core.animateDpAsState(if (pressed) 40.dp else if (active) 32.dp else 24.dp, MaterialTheme.motionScheme.fastSpatialSpec(), label = "corner").value
    val scale = androidx.compose.animation.core.animateFloatAsState(if (pressed) 0.96f else 1f, MaterialTheme.motionScheme.fastSpatialSpec(), label = "scale").value
    val container = androidx.compose.animation.animateColorAsState(
        when { !enabled -> scheme.surfaceContainer; active -> scheme.primary; else -> scheme.surfaceContainerHigh }, label = "c",
    ).value
    val contentColor = when { !enabled -> scheme.onSurface.copy(alpha = 0.38f); active -> scheme.onPrimary; else -> scheme.onSurface }
    Surface(
        onClick = onClick, enabled = enabled, interactionSource = interaction,
        shape = RoundedCornerShape(corner), color = container, contentColor = contentColor,
        modifier = modifier.scale(scale),
    ) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Icon(painterResource(icon), contentDescription = null, modifier = Modifier.size(28.dp))
            Column {
                Text(label, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Text(state, style = MaterialTheme.typography.bodyMedium, color = contentColor.copy(alpha = if (active) 0.85f else 0.7f))
            }
        }
    }
}

@Composable
fun Card(modifier: Modifier = Modifier, color: Color = MaterialTheme.colorScheme.surfaceContainer, content: @Composable ColumnScope.() -> Unit) {
    Surface(shape = RoundedCornerShape(28.dp), color = color, modifier = modifier.fillMaxWidth()) {
        Column(Modifier.padding(20.dp), content = content)
    }
}

@Composable
fun BottomSpacer() = Box(Modifier.navigationBarsPadding())
