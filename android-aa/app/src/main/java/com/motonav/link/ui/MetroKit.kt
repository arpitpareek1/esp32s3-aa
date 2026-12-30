package com.motonav.link.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.scrollable
import androidx.compose.foundation.pager.PagerDefaults
import androidx.compose.foundation.pager.PagerState
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToInt
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.motonav.link.ui.theme.InterThin
import com.motonav.link.ui.theme.NavColors

/*
 * Metro (the Windows Phone look). Sizes, gaps and greys are measured from a Metro launcher's settings screens:
 * a small uppercase line, then huge thin titles, which here form a pivot you swipe through. Controls are square and outlined; nothing is rounded, filled with grey or shadowed.
 */

val PageMargin = 16.dp
private val Line = 2.5.dp
/** The gap between the status bar and the first line of a screen. */
val TopGap = 17.5.dp
private val Label = Color(0xFF808080)

/** Pages in an endless pivot: so many that nobody reaches an end. The real page is the pager's page modulo the number of titles. */
const val PIVOT_LOOPS = 2000

/**
 * The pivot header: the page titles in one row that slides along with the pager. The current title is bright and starts at the
 * margin; the next ones follow in grey, running off the right edge. It loops: the first title follows the last.
 */
@Composable
fun PivotTitles(titles: List<String>, state: PagerState, onSelect: (Int) -> Unit) {
    val n = titles.size
    val widths = remember { mutableStateMapOf<Int, Int>() }
    val gap = 18.dp
    val density = LocalDensity.current
    val first by remember { derivedStateOf { floor(state.currentPage + state.currentPageOffsetFraction).toInt() } }
    Box(
        Modifier.feather().fillMaxWidth().height(79.dp).clipToBounds()
            .scrollable(state, Orientation.Horizontal, reverseDirection = true, flingBehavior = PagerDefaults.flingBehavior(state)),
    ) {
        Row(
            Modifier.wrapContentWidth(Alignment.Start, unbounded = true).offset {
                fun step(i: Int) = (widths[i.mod(n)] ?: 0) + with(density) { gap.toPx() }
                val x = step(first - 1) + (state.currentPage + state.currentPageOffsetFraction - first) * step(first)
                IntOffset((with(density) { (PageMargin - 1.dp).toPx() } - x).roundToInt(), 0)
            },
            horizontalArrangement = Arrangement.spacedBy(gap),
        ) {
            // One title before the current one (it slides back in from the left), then a full round.
            for (i in first - 1 until first + n) key(i) {
                Text(titles[i.mod(n)], color = NavColors.Text, fontFamily = InterThin, fontWeight = FontWeight.ExtraLight, fontSize = 65.sp, lineHeight = 79.sp,
                    maxLines = 1, softWrap = false,
                    modifier = Modifier.onSizeChanged { widths[i.mod(n)] = it.width }
                        .graphicsLayer { alpha = 0.3f + 0.7f * (1f - abs(i - state.currentPage - state.currentPageOffsetFraction)).coerceIn(0f, 1f) }
                        .clickable(remember { MutableInteractionSource() }, null, role = Role.Tab) { onSelect(i) })
            }
        }
    }
}

/** The scrolling part of a page, under its title. */
@Composable
fun MetroPageBody(modifier: Modifier = Modifier, bottomInset: Boolean = true, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier.fillMaxSize().padding(top = 8.dp).verticalScroll(rememberScrollState()).padding(horizontal = PageMargin)) {
        Spacer(Modifier.height(9.dp))
        content()
        Spacer((if (bottomInset) Modifier.navigationBarsPadding() else Modifier).height(24.dp))
    }
}

/** A sub-page: the group name, a huge thin title that may run off the right edge, and content that scrolls beneath them. */
@Composable
fun MetroPage(group: String, title: String?, footer: (@Composable () -> Unit)? = null, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxSize().background(NavColors.Background).statusBarsPadding().padding(top = TopGap)) {
        Text(group.uppercase(), color = NavColors.Text, fontSize = 15.5.sp, lineHeight = 20.sp, fontWeight = FontWeight.Medium,
            modifier = Modifier.feather().padding(horizontal = PageMargin))
        if (title != null) {
            Text(title, color = NavColors.Text, fontFamily = InterThin, fontWeight = FontWeight.ExtraLight, fontSize = 65.sp, lineHeight = 79.sp,
                maxLines = 1, softWrap = false, overflow = TextOverflow.Clip,
                modifier = Modifier.feather().fillMaxWidth().clipToBounds().padding(start = PageMargin - 1.dp))
        }
        MetroPageBody(Modifier.weight(1f), bottomInset = footer == null, content = content)
        if (footer != null) Box(Modifier.padding(horizontal = PageMargin).padding(top = 10.dp, bottom = 16.dp).navigationBarsPadding()) { footer() }
    }
}

/** White running text on a page. */
@Composable
fun MetroBody(text: String, color: Color = NavColors.Text) {
    Text(text, color = color, fontSize = 15.5.sp, lineHeight = 23.sp, modifier = Modifier.feather().padding(bottom = 11.dp))
}

/** The grey name above a control. */
@Composable
fun MetroLabel(text: String) {
    Text(text, color = Label, fontSize = 13.5.sp, lineHeight = 17.sp, modifier = Modifier.feather())
}

/** Grey help text beneath a control. */
@Composable
fun MetroHint(text: String) {
    Text(text, color = Label, fontSize = 13.5.sp, lineHeight = 20.sp, modifier = Modifier.feather().padding(bottom = 13.dp))
}

/** Something to read, not change: a grey name with its value beneath. */
@Composable
fun MetroValue(label: String, value: String, color: Color = NavColors.Text) {
    MetroLabel(label)
    Text(value, color = color, fontSize = 20.5.sp, lineHeight = 26.sp, modifier = Modifier.feather().padding(top = 4.dp, bottom = 13.dp))
}

/** A smaller name with a grey line, for lists inside a page. */
@Composable
fun MetroSubItem(title: String, hint: String) {
    Text(title, color = NavColors.Text, fontSize = 21.5.sp, lineHeight = 26.sp, modifier = Modifier.feather())
    Text(hint, color = Label, fontSize = 13.5.sp, lineHeight = 20.sp, modifier = Modifier.feather().padding(top = 2.dp, bottom = 12.dp))
}

/** An outlined button, as wide as its text. */
@Composable
fun MetroButton(text: String, modifier: Modifier = Modifier, enabled: Boolean = true, onClick: () -> Unit) {
    Box(
        modifier.feather().padding(bottom = 10.dp).alpha(if (enabled) 1f else 0.4f).height(33.dp).border(Line, NavColors.Text)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick).padding(horizontal = 13.dp),
        contentAlignment = Alignment.Center,
    ) { Text(text, color = NavColors.Text, fontSize = 17.5.sp, lineHeight = 22.sp, fontWeight = FontWeight.Medium, maxLines = 1) }
}

/** The outlined box that shows a chosen value; [swatch] puts a coloured square before it. */
@Composable
fun MetroField(label: String, value: String, swatch: Color? = null, onClick: () -> Unit) {
    MetroLabel(label)
    Row(
        Modifier.feather().padding(top = 5.5.dp, bottom = 11.dp).fillMaxWidth().height(33.dp).border(Line, NavColors.Text)
            .clickable(role = Role.Button, onClick = onClick).padding(horizontal = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (swatch != null) { Box(Modifier.size(18.dp).background(swatch)); Spacer(Modifier.width(4.dp)) }
        Text(value, color = NavColors.Text, fontSize = 17.5.sp, lineHeight = 22.sp, maxLines = 1)
    }
}

/** A picker: the outlined box opens in place into a white list with an accent border. */
@Composable
fun <T> MetroPicker(label: String, options: List<T>, selected: T, text: (T) -> String, onSelect: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    BackHandler(enabled = open) { open = false }
    if (!open) {
        MetroField(label, text(selected)) { open = true }
        return
    }
    MetroLabel(label)
    Column(Modifier.feather().padding(top = 5.5.dp, bottom = 11.dp).fillMaxWidth().background(Color.White).border(Line, NavColors.Accent).padding(vertical = Line)) {
        options.forEach { o ->
            Box(Modifier.fillMaxWidth().height(32.dp).clickable { open = false; onSelect(o) }.padding(horizontal = 9.dp), contentAlignment = Alignment.CenterStart) {
                Text(text(o), color = if (o == selected) NavColors.Accent else Color.Black, fontSize = 17.5.sp, lineHeight = 22.sp, maxLines = 1)
            }
        }
    }
}

/** A switch setting: grey name, large "On" or "Off", and the square switch at the right. The whole row can be tapped. */
@Composable
fun MetroToggle(label: String, checked: Boolean, hint: String? = null, onChange: (Boolean) -> Unit) {
    Column(Modifier.fillMaxWidth().toggleable(checked, role = Role.Switch, onValueChange = onChange)) {
        MetroLabel(label)
        Row(Modifier.feather().fillMaxWidth().height(40.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(if (checked) "On" else "Off", color = NavColors.Text, fontSize = 20.5.sp, lineHeight = 26.sp, modifier = Modifier.weight(1f))
            SwitchMark(checked)
        }
    }
    if (hint != null) MetroHint(hint) else Spacer(Modifier.height(16.dp))
}

/** An outlined track with an inset accent fill, open at the end where the tall thumb stands. */
@Composable
private fun SwitchMark(on: Boolean) {
    val ink = NavColors.Text
    val accent = NavColors.Accent
    val back = NavColors.Background
    Box(Modifier.padding(end = 1.dp).width(54.dp).height(23.dp).drawBehind {
        val thumb = 11.5.dp.toPx()
        val gap = 2.dp.toPx()
        val line = 2.dp.toPx()
        val top = 1.5.dp.toPx()
        drawRect(ink, Offset(0f, top), Size(size.width, size.height - 2 * top))
        drawRect(back, Offset(line, top + line), Size(size.width - 2 * line, size.height - 2 * (top + line)))
        if (on) {
            val inset = 4.5.dp.toPx()
            drawRect(accent, Offset(inset, top + inset), Size(size.width - inset - thumb - gap, size.height - 2 * (top + inset)))
        }
        val x = if (on) size.width - thumb else 0f
        drawRect(back, Offset(x - gap, 0f), Size(thumb + 2 * gap, size.height))
        drawRect(ink, Offset(x, 0f), Size(thumb, size.height))
    })
}

/** A thick flat bar, accent up to a small upright thumb. [label] carries the value, like "Tile opacity: 40%". */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MetroSlider(label: String, value: Float, range: ClosedFloatingPointRange<Float>, steps: Int, onChange: (Float) -> Unit, onFinished: () -> Unit) {
    MetroLabel(label)
    val ink = NavColors.Text
    val accent = NavColors.Accent
    val rest = NavColors.SurfaceHigh
    Slider(
        value = value, onValueChange = onChange, valueRange = range, steps = steps, onValueChangeFinished = onFinished,
        modifier = Modifier.feather().semantics { contentDescription = label },
        thumb = { Box(Modifier.width(9.5.dp).height(19.dp).background(ink)) },
        track = { s ->
            val part = (s.value - range.start) / (range.endInclusive - range.start)
            Box(Modifier.fillMaxWidth().height(9.dp).drawBehind {
                drawRect(rest)
                drawRect(accent, size = Size(size.width * part, size.height))
            })
        },
    )
}

/** The accent colours, in the order they are shown. */
val MetroAccents: List<Pair<String, Int>> = listOf(
    "lime" to 0xFFA4C400, "green" to 0xFF60A917, "olive green" to 0xFF6AA210, "emerald" to 0xFF008A00,
    "mint" to 0xFF2FBF9F, "teal" to 0xFF00ABA9, "sky" to 0xFF4FB4F0, "cyan" to 0xFF1BA1E2,
    "blue" to 0xFF1080DD, "cobalt" to 0xFF0050EF, "royal" to 0xFF203BA8, "navy" to 0xFF22357A,
    "lavender" to 0xFFB07EDC, "violet" to 0xFFAA00FF, "plum" to 0xFF9C4F96, "indigo" to 0xFF6A00FF,
    "pink" to 0xFFF472D0, "rose" to 0xFFF76F8E, "coral" to 0xFFFF6A4D, "red" to 0xFFE51400,
    "magenta" to 0xFFD80073, "crimson" to 0xFFA20025, "yellow" to 0xFFE3C800, "amber" to 0xFFF0A30A,
    "gold" to 0xFFD4A017, "orange" to 0xFFFA6800, "rust" to 0xFFB0522D, "brown" to 0xFF825A2C,
    "silver" to 0xFFB4BAC2, "olive" to 0xFF6D8764, "taupe" to 0xFF87794E, "steel" to 0xFF647687,
).map { it.first to it.second.toInt() }

fun accentName(argb: Int): String = MetroAccents.firstOrNull { it.second == argb }?.first ?: "custom"

/** The accent page: four squares a row. */
@Composable
fun AccentGrid(selected: Int, onSelect: (Int) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(7.5.dp)) {
        MetroAccents.chunked(4).forEach { row ->
            Row(Modifier.feather(), horizontalArrangement = Arrangement.spacedBy(7.5.dp)) {
                row.forEach { (name, c) ->
                    Box(
                        Modifier.weight(1f).aspectRatio(1f).background(Color(c))
                            .then(if (c == selected) Modifier.border(3.dp, NavColors.Text) else Modifier)
                            .clickable { onSelect(c) }.semantics { contentDescription = name },
                    )
                }
            }
        }
    }
}

/** The dots-free Metro progress line: a thin accent bar over the dark track. */
@Composable
fun MetroProgress(part: Float) {
    Box(Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 14.dp).height(4.dp).background(NavColors.SurfaceHigh)) {
        Box(Modifier.fillMaxWidth(part).fillMaxHeight().background(NavColors.Accent))
    }
}
