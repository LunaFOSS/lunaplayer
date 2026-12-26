package com.lunaplayer.app.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.lunaplayer.app.playback.AdvancedAudioSettings
import com.lunaplayer.app.playback.DspAudioProcessor
import java.util.Locale
import kotlin.math.*

internal val LocalInlineSoundSliders = staticCompositionLocalOf { false }
private val LocalSoundSectionDepth = compositionLocalOf { 0 }

@Composable
internal fun SoundSlider(
    title: String, subtitle: String, value: Float, range: ClosedFloatingPointRange<Float>,
    valueLabel: (Float) -> String, startLabel: String, endLabel: String,
    enabled: Boolean, onChange: (Float) -> Unit, steps: Int = 0, commitOnRelease: Boolean = false,
    logarithmic: Boolean = false, help: SoundHelp? = null,
) {
    var localValue by remember { mutableFloatStateOf(value.coerceIn(range)) }
    var changing by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf(false) }
    LaunchedEffect(value, enabled) {
        // The active gesture owns its preview. Playback owns requested values until their
        // command token is acknowledged, so unrelated state updates cannot move the thumb.
        if (!changing || !enabled) localValue = value.coerceIn(range)
        if (!enabled) changing = false
    }
    val useLog = logarithmic && range.start > 0f
    fun encode(number: Float) = if (useLog) ln(number) else number
    fun decode(number: Float) = if (useLog) exp(number) else number
    val valueButton: @Composable () -> Unit = {
        TextButton({ editing = true }, enabled = enabled,
            modifier = Modifier.semantics { contentDescription = "Set $title value" }) {
            Text(valueLabel(localValue))
        }
    }
    val slider: @Composable () -> Unit = {
        Slider(value = encode(localValue), onValueChange = {
            changing = true
            localValue = decode(it).coerceIn(range)
            if (!commitOnRelease) onChange(localValue)
        }, onValueChangeFinished = {
            if (changing && commitOnRelease) onChange(localValue)
            changing = false
        }, valueRange = encode(range.start)..encode(range.endInclusive), enabled = enabled, steps = steps,
            modifier = Modifier.fillMaxWidth().semantics {
                contentDescription = title; stateDescription = valueLabel(localValue)
            })
    }
    if (LocalInlineSoundSliders.current && subtitle.isEmpty() && startLabel.isEmpty() && endLabel.isEmpty()) {
        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(title, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(.43f))
            Box(Modifier.width(48.dp)) { SoundHelpButton(title, help) }
            Box(Modifier.weight(.57f)) { slider() }
            // The track must stay still as a dragged value gains another digit or a sign.
            Box(Modifier.width(108.dp * LocalDensity.current.fontScale.coerceAtLeast(1f)),
                contentAlignment = Alignment.CenterEnd) { valueButton() }
        }
    } else {
        Column(Modifier.fillMaxWidth().padding(top = 8.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(title, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                SoundHelpButton(title, help)
                valueButton()
            }
            if (subtitle.isNotEmpty()) Text(subtitle, style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            slider()
            if (startLabel.isNotEmpty() || endLabel.isNotEmpty()) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(startLabel, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(endLabel, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
    if (editing) SoundNumberDialog(title, localValue, range, onDismiss = { editing = false }) {
        localValue = it; onChange(it); editing = false
    }
}

@Composable
internal fun SoundNumber(title: String, value: Float, range: ClosedFloatingPointRange<Float>, enabled: Boolean,
    onChange: (Float) -> Unit, label: (Float) -> String = { number(it) }, logarithmic: Boolean = false, help: SoundHelp? = null) =
    SoundSlider(title, "", value, range, label, "", "", enabled, onChange,
        commitOnRelease = true, logarithmic = logarithmic, help = help)

@Composable
internal fun SoundNumberDialog(title: String, value: Float, range: ClosedFloatingPointRange<Float>,
    onDismiss: () -> Unit, onConfirm: (Float) -> Unit) {
    var text by remember { mutableStateOf(number(value, 4)) }
    val parsed = text.trim().replace(',', '.').toFloatOrNull()?.takeIf { it.isFinite() && it in range }
    AlertDialog(onDismissRequest = onDismiss, title = { Text(title) }, text = {
        OutlinedTextField(text, { text = it.take(32) }, singleLine = true, label = { Text("Value") },
            // Decimal requests an unsigned Android number keyboard. Signed controls need
            // a keyboard with a minus key as well as a decimal separator.
            keyboardOptions = KeyboardOptions(keyboardType = if (range.start < 0f) KeyboardType.Ascii else KeyboardType.Decimal,
                autoCorrectEnabled = false),
            supportingText = { Text("${number(range.start)} – ${number(range.endInclusive)}") }, isError = parsed == null,
            modifier = Modifier.semantics { contentDescription = "$title exact value" })
    }, confirmButton = { TextButton({ parsed?.let(onConfirm) }, enabled = parsed != null) { Text("Set") } },
        dismissButton = { TextButton(onDismiss) { Text("Cancel") } })
}

@Composable
internal fun SoundSwitch(title: String, checked: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit,
    detail: String? = null, help: SoundHelp? = null, description: String = title, compact: Boolean = false) {
    Row(Modifier.fillMaxWidth().heightIn(min = if (compact) 48.dp else 56.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = if (compact) 0.dp else 12.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            if (detail != null) Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        SoundHelpButton(title, help)
        Switch(checked, onChange, enabled = enabled, modifier = Modifier.semantics { contentDescription = description })
    }
}

@Composable
internal fun <T> SoundChoice(title: String, value: T, choices: List<Pair<T, String>>, enabled: Boolean,
    help: SoundHelp? = null, onChange: (T) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f).padding(end = 8.dp))
        SoundHelpButton(title, help)
        Box {
            TextButton({ expanded = true }, enabled = enabled, modifier = Modifier.semantics { contentDescription = "Choose $title" }) {
                Text(choices.firstOrNull { it.first == value }?.second ?: value.toString())
                Icon(Icons.Rounded.ExpandMore, null, Modifier.size(18.dp))
            }
            DropdownMenu(expanded, { expanded = false }) { choices.forEach { (choice, label) ->
                DropdownMenuItem(text = { Text(label) }, onClick = { expanded = false; onChange(choice) })
            } }
        }
    }
}

@Composable
internal fun SoundSection(title: String, enabled: Boolean, checked: Boolean? = null,
    onChecked: ((Boolean) -> Unit)? = null, onReset: (() -> Unit)? = null,
    initiallyExpanded: Boolean? = null, help: SoundHelp? = null, summary: String? = null, showHeader: Boolean = true,
    content: @Composable ColumnScope.() -> Unit) {
    var expanded by rememberSaveable { mutableStateOf(initiallyExpanded != false) }
    val depth = LocalSoundSectionDepth.current
    Column(Modifier.fillMaxWidth().padding(start = if (depth > 0) 12.dp else 0.dp, bottom = 16.dp)) {
        if (showHeader) {
            Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.weight(1f).heightIn(min = 48.dp).then(if (initiallyExpanded != null)
                    Modifier.clickable { expanded = !expanded }.semantics {
                        contentDescription = "${if (expanded) "Collapse" else "Expand"} $title"
                    } else Modifier), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
                        Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
                        if (!expanded && summary != null) Text(summary, style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 3.dp))
                    }
                    if (initiallyExpanded != null) Icon(if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                        null, Modifier.size(20.dp))
                }
                SoundHelpButton(title, help)
                if (checked != null && onChecked != null) Switch(checked, onChecked, enabled = enabled,
                    modifier = Modifier.semantics { contentDescription = "Enable $title" })
            }
            HorizontalDivider()
        }
        AnimatedVisibility(expanded) {
            Column(Modifier.fillMaxWidth()) {
                CompositionLocalProvider(LocalSoundSectionDepth provides depth + 1) { content() }
                if (onReset != null) TextButton(onReset, enabled = enabled,
                    modifier = Modifier.align(Alignment.End).semantics { contentDescription = "Reset $title" }) {
                    Text("Reset $title", style = MaterialTheme.typography.labelMedium)
                }
            }
        }
    }
}

@Composable
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal fun EqualizerResponse(settings: AdvancedAudioSettings, sampleRate: Int, graphHeight: Dp = 120.dp) {
    val rate = sampleRate.takeIf { it > 0 } ?: 48_000
    val frequencies = remember(rate) { List(96) { index -> 20f * (min(20_000f, rate * .49f) / 20f).pow(index / 95f) } }
    val left = remember(settings, rate) { DspAudioProcessor.frequencyResponseDb(settings, frequencies, rate, 0) }
    val right = remember(settings, rate) { DspAudioProcessor.frequencyResponseDb(settings, frequencies, rate, 1) }
    val low = min(-12f, floor((left + right).minOrNull().orZero() / 6f) * 6f)
    val high = max(12f, ceil((left + right).maxOrNull().orZero() / 6f) * 6f)
    val primary = MaterialTheme.colorScheme.primary
    val secondary = MaterialTheme.colorScheme.tertiary
    val grid = MaterialTheme.colorScheme.outlineVariant
    Column(Modifier.fillMaxWidth().padding(vertical = if (graphHeight < 120.dp) 4.dp else 8.dp)) {
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("EQ response", style = MaterialTheme.typography.labelSmall)
            Text("${number(low, 0)}…+${number(high, 0)} dB", style = MaterialTheme.typography.labelSmall)
        }
        Canvas(Modifier.fillMaxWidth().height(graphHeight).semantics {
            contentDescription = "Equalizer frequency response, left and right, from ${number(low)} to ${number(high)} decibels"
        }) {
            val zero = size.height * high / (high - low)
            drawLine(grid, Offset(0f, zero), Offset(size.width, zero), 1.dp.toPx())
            for (fraction in listOf(0f, 1f / 3, 2f / 3, 1f)) drawLine(grid.copy(alpha = .5f),
                Offset(size.width * fraction, 0f), Offset(size.width * fraction, size.height), 1.dp.toPx())
            fun curve(values: List<Float>): Path = Path().apply { values.forEachIndexed { index, gain ->
                val x = size.width * index / (values.size - 1).coerceAtLeast(1)
                val y = size.height * (high - gain.coerceIn(low, high)) / (high - low)
                if (index == 0) moveTo(x, y) else lineTo(x, y)
            } }
            drawPath(curve(right), secondary, style = Stroke(2.dp.toPx()))
            drawPath(curve(left), primary, style = Stroke(2.dp.toPx()))
        }
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val labels = if (maxWidth < 172.dp * LocalDensity.current.fontScale) 2 else 4
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                repeat(labels) { index ->
                    val hz = 20f * (frequencies.last() / 20f).pow(index.toFloat() / (labels - 1))
                    Text(frequency(hz), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        if (left != right) Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("L", color = primary, style = MaterialTheme.typography.labelSmall)
            Text("R", color = secondary, style = MaterialTheme.typography.labelSmall)
        }
    }
}

internal fun number(value: Float, decimals: Int = 2): String = String.format(Locale.ROOT, "%.${decimals}f", value)
    .let { if (decimals == 0) it else it.trimEnd('0').trimEnd('.') }.let { if (it == "-0") "0" else it }
internal fun decibels(value: Float) = "${if (value > 0) "+" else ""}${number(value)} dB"
internal fun frequency(value: Float) = if (value >= 1000) "${number(value / 1000)} kHz" else "${number(value)} Hz"
private fun Float?.orZero() = this?.takeIf { it.isFinite() } ?: 0f
