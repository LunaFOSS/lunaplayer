package com.lunaplayer.app.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.lunaplayer.app.data.formatDuration
import com.lunaplayer.app.playback.*
import kotlinx.coroutines.delay
import kotlin.math.log10
import kotlin.math.log2
import kotlin.math.pow
import kotlin.math.roundToInt

@Composable
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
fun SoundScreen(connection: PlayerConnection, state: PlaybackState, modifier: Modifier = Modifier,
    initialTab: SoundTab = SoundTab.Equalizer, onBack: (() -> Unit)? = null) {
    SoundPanel(state, rememberSoundActions(connection), modifier, initialTab, onBack)
}

@Composable
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal fun rememberSoundActions(connection: PlayerConnection) =
    remember(connection) { SoundActions(
        audio = connection::setAdvancedAudio, options = connection::setPlaybackOptions,
        volume = connection::setVolume, speed = connection::setSpeed, pitch = connection::setPitch,
        skipSilence = connection::setSkipSilence, sleep = connection::setSleepTimer, cancelSleep = connection::cancelSleepTimer,
        savePreset = connection::saveAudioPreset, applyPreset = connection::applyAudioPreset,
        deletePreset = connection::deleteAudioPreset,
        bindOutput = connection::bindOutputPreset, loopA = connection::setLoopA, loopB = connection::setLoopB,
        clearLoop = connection::clearLoop, addBookmark = connection::addBookmark,
        playBookmark = connection::playBookmark, deleteBookmark = connection::deleteBookmark, seekBy = connection::seekBy,
    ) }

internal data class SoundActions(
    val audio: (AdvancedAudioSettings) -> Unit = {}, val options: (PlaybackOptions) -> Unit = {},
    val volume: (Float) -> Unit = {}, val speed: (Float) -> Unit = {}, val pitch: (Float) -> Unit = {},
    val skipSilence: (Boolean) -> Unit = {}, val sleep: (Int) -> Unit = {}, val cancelSleep: () -> Unit = {},
    val savePreset: (String) -> Unit = {}, val applyPreset: (String) -> Unit = {}, val deletePreset: (String) -> Unit = {},
    val bindOutput: (String?) -> Unit = {},
    val loopA: () -> Unit = {}, val loopB: () -> Unit = {}, val clearLoop: () -> Unit = {},
    val addBookmark: (String) -> Unit = {}, val playBookmark: (String) -> Unit = {},
    val deleteBookmark: (String) -> Unit = {}, val seekBy: (Long) -> Unit = {},
)

enum class SoundTab { Equalizer, Tone, Gain, Playback, Output }

@Composable
internal fun SoundPanel(state: PlaybackState, actions: SoundActions, modifier: Modifier = Modifier,
    initialTab: SoundTab = SoundTab.Equalizer, onBack: (() -> Unit)? = null) {
    var selected by rememberSaveable(initialTab) { mutableStateOf(initialTab) }
    var presets by rememberSaveable { mutableStateOf(false) }
    val pages = rememberSaveableStateHolder()
    BoxWithConstraints(modifier.fillMaxSize()) {
        val scale = LocalDensity.current.fontScale.coerceAtLeast(1f)
        val landscape = isLandscapeWindow()
        val split = landscape && maxWidth >= 560.dp + 240.dp * (scale - 1f)
        val short = !split && (landscape || maxHeight < 340.dp)
        val paneWidth = maxOf(maxWidth * .31f, 152.dp + 84.dp * scale).coerceAtMost(360.dp)
        val tabSpace = maxWidth - 116.dp * scale - if (onBack == null) 56.dp else 88.dp
        val inlineTabs = landscape && tabSpace >= 112.dp * scale
        Column(Modifier.fillMaxSize()) {
            PageHeader("Sound", onBack = onBack) {
                if (inlineTabs) SoundTabs(selected, { selected = it }, Modifier.widthIn(max = tabSpace), inline = true)
                TextButton({ presets = true }) { Text("Presets") }
            }
            if (!split && !short) Box(Modifier.padding(horizontal = 16.dp)) { SoundProcessing(state, actions) }
            if (inlineTabs) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            else SoundTabs(selected, { selected = it }, Modifier.fillMaxWidth())
            pages.SaveableStateProvider(selected.name) {
                Row(Modifier.fillMaxWidth().weight(1f)) {
                    if (split) {
                        SoundSummary(selected, state, actions, Modifier.width(paneWidth).fillMaxHeight())
                        VerticalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .6f))
                    }
                    val scroll = rememberScrollState()
                    BoxWithConstraints(Modifier.weight(1f).fillMaxHeight()) {
                        val viewport = maxHeight
                        val inline = split && maxWidth >= 444.dp * scale
                        CompositionLocalProvider(LocalInlineSoundSliders provides inline) {
                            Column(Modifier.fillMaxSize().verticalScroll(scroll).testTag("sound-settings")
                                .padding(start = 16.dp, end = StandardScrollContentEnd, bottom = 32.dp)) {
                                if (short) SoundProcessing(state, actions)
                                when (selected) {
                                    SoundTab.Equalizer -> EqualizerPage(state, actions, split, viewport)
                                    SoundTab.Tone -> TonePage(state, actions)
                                    SoundTab.Gain -> GainPage(state, actions, split)
                                    SoundTab.Playback -> PlaybackPage(state, actions, split, expandNavigation = initialTab == SoundTab.Playback)
                                    SoundTab.Output -> OutputPage(state, actions, split)
                                }
                            }
                        }
                        FastScrollOverlay(scroll)
                    }
                }
            }
        }
    }
    if (presets) SoundPresets(state, actions) { presets = false }
}

@Composable
private fun SoundTabs(selected: SoundTab, onSelect: (SoundTab) -> Unit, modifier: Modifier, inline: Boolean = false) {
    val scroll = rememberScrollState()
    Row(modifier.horizontalScroll(scroll).padding(horizontal = if (inline) 6.dp else 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        SoundTab.entries.forEach { tab ->
            val requester = remember { BringIntoViewRequester() }
            FilterChip(selected == tab, { onSelect(tab) }, label = { Text(tab.name) }, shape = RoundedCornerShape(6.dp),
                modifier = Modifier.bringIntoViewRequester(requester).semantics { contentDescription = "Sound tab ${tab.name}" })
            // The header measures its actions after composition. Reveal a deep link only once
            // the scroll container has a viewport, and reveal it again if the window resizes.
            if (selected == tab && scroll.viewportSize > 0) {
                LaunchedEffect(requester, scroll.viewportSize) { requester.bringIntoView() }
            }
        }
    }
}

@Composable
private fun SoundProcessing(state: PlaybackState, actions: SoundActions, compact: Boolean = false) {
    SoundSwitch("Audio processing", state.audio.enabled, state.connected, { actions.audio(state.audio.copy(enabled = it)) },
        help = SoundHelp.Processing, description = "Enable audio processing", compact = compact)
}

/** Keep the response or primary controls in sight while scrolling through the finer adjustments. */
@Composable
private fun SoundSummary(tab: SoundTab, state: PlaybackState, actions: SoundActions, modifier: Modifier) {
    val scroll = rememberScrollState()
    BoxWithConstraints(modifier) {
        val switches = if (tab == SoundTab.Equalizer) 2 else 1
        val graphHeight = (maxHeight - 48.dp * switches - 40.dp).coerceIn(48.dp, 180.dp)
        Column(Modifier.fillMaxSize().verticalScroll(scroll).padding(start = 16.dp, end = StandardScrollContentEnd)) {
            SoundProcessing(state, actions, compact = true)
            if (tab == SoundTab.Equalizer) {
                SoundSwitch("Graphic equalizer", state.audio.graphicEnabled, state.connected,
                    { actions.audio(state.audio.copy(graphicEnabled = it)) }, help = SoundHelp.GraphicEqualizer,
                    description = "Enable Graphic equalizer", compact = true)
            }
            when (tab) {
                SoundTab.Equalizer, SoundTab.Tone -> EqualizerResponse(state.audio,
                    state.audioPath.outputRate.takeIf { it > 0 } ?: state.audioPath.sourceRate, graphHeight)
                SoundTab.Gain -> LevelControls(state, actions)
                SoundTab.Playback -> TempoControls(state, actions)
                SoundTab.Output -> OutputMeters(state.audioPath)
            }
        }
        FastScrollOverlay(scroll)
    }
}

@Composable
private fun EqualizerPage(state: PlaybackState, actions: SoundActions, split: Boolean, viewport: Dp) {
    val a = state.audio; val enabled = state.connected
    if (!split) EqualizerResponse(a, state.audioPath.outputRate.takeIf { it > 0 } ?: state.audioPath.sourceRate)
    SoundSection("Graphic equalizer", enabled, a.graphicEnabled, { actions.audio(a.copy(graphicEnabled = it)) },
        onReset = { actions.audio(a.copy(graphicGainsDb = List(a.graphicBandCount) { 0f })) },
        help = SoundHelp.GraphicEqualizer, showHeader = !split) {
        val bandChoices: @Composable () -> Unit = {
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(10, 15, 31).forEach { count -> FilterChip(a.graphicBandCount == count,
                    { actions.audio(a.withGraphicBandCount(count)) }, enabled = enabled, label = { Text("$count bands") }) }
            }
        }
        if (!split) bandChoices()
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            // Make the fader bank visible on entry, including the value buttons and frequency labels.
            val scale = LocalDensity.current.fontScale.coerceAtLeast(1f)
            val available = viewport - 50.dp - 16.dp * scale
            val height = (if (split && available >= 140.dp) available - 48.dp else available).coerceIn(96.dp, 170.dp)
            // Show whole bands at rest. Extra bands stay reachable by horizontal scrolling.
            val visibleBands = (maxWidth / (48.dp * scale)).toInt().coerceIn(1, a.graphicBandCount)
            val width = if (split) maxWidth / visibleBands else 58.dp
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
                a.graphicFrequencies().forEachIndexed { index, hz -> key(index) {
                    GraphicFader(hz, a.graphicGainsDb.getOrElse(index) { 0f }, enabled, width, height) { value ->
                        actions.audio(a.copy(graphicGainsDb = a.graphicGainsDb.toMutableList().apply { this[index] = value }))
                    }
                } }
            }
        }
        if (split) bandChoices()
        SoundSection("Band layout", enabled, initiallyExpanded = false, onReset = { actions.audio(a.withGraphicBandCount(10)) }, help = SoundHelp.BandLayout,
            summary = "${a.graphicBandCount} bands · ${frequency(a.graphicFirstFrequencyHz)} – ${frequency(a.graphicLastFrequencyHz)}") {
            SoundNumber("Band count", a.graphicBandCount.toFloat(), 5f..32f, enabled,
                { actions.audio(a.withGraphicBandCount(it.roundToInt())) }, { it.roundToInt().toString() })
            SoundNumber("First frequency", a.graphicFirstFrequencyHz, 5f..200f, enabled,
                { actions.audio(a.copy(graphicFirstFrequencyHz = it)) }, ::frequency, true)
            SoundNumber("Last frequency", a.graphicLastFrequencyHz, 14_000f..20_000f, enabled,
                { actions.audio(a.copy(graphicLastFrequencyHz = it)) }, ::frequency)
            SoundNumber("Graphic Q", a.graphicQ, .1f..18f, enabled, { actions.audio(a.copy(graphicQ = it)) }, logarithmic = true, help = SoundHelp.GraphicQ)
        }
    }
    SoundSection("Parametric equalizer", enabled, a.parametricEnabled, { actions.audio(a.copy(parametricEnabled = it)) },
        onReset = { actions.audio(a.copy(parametricBands = emptyList())) }, help = SoundHelp.ParametricEqualizer) {
        a.parametricBands.forEachIndexed { index, band -> key(band.id) {
            fun update(value: ParametricBand) = actions.audio(a.copy(parametricBands = a.parametricBands.map { if (it.id == band.id) value else it }))
            SoundSection("${index + 1} · ${filterName(band.type)} · ${frequency(band.frequencyHz)}", enabled,
                band.enabled, { update(band.copy(enabled = it)) }, initiallyExpanded = false,
                summary = buildList {
                    if (band.type in listOf(DspFilterType.Peak, DspFilterType.LowShelf, DspFilterType.HighShelf)) add(decibels(band.gainDb))
                    add("Q ${number(band.q)}"); add(band.channel.name)
                }.joinToString(" · ")) {
                SoundChoice("Filter type", band.type, DspFilterType.entries.map { it to filterName(it) }, enabled, help = filterHelp(band.type)) { update(band.copy(type = it)) }
                SoundChoice("Channel", band.channel, DspChannel.entries.map { it to it.name }, enabled, help = SoundHelp.Channel) { update(band.copy(channel = it)) }
                SoundNumber("Filter ${index + 1} frequency", band.frequencyHz, 5f..40_000f, enabled,
                    { update(band.copy(frequencyHz = it)) }, ::frequency, true, help = SoundHelp.FilterFrequency)
                if (band.type in listOf(DspFilterType.Peak, DspFilterType.LowShelf, DspFilterType.HighShelf))
                    SoundNumber("Filter ${index + 1} gain", band.gainDb, -24f..24f, enabled, { update(band.copy(gainDb = it)) }, ::decibels, help = SoundHelp.FilterGain)
                SoundNumber("Filter ${index + 1} Q", band.q, .1f..18f, enabled, { update(band.copy(q = it)) }, logarithmic = true, help = if (band.type in listOf(DspFilterType.LowShelf, DspFilterType.HighShelf)) SoundHelp.ShelfQ else SoundHelp.FilterQ)
                TextButton({ actions.audio(a.copy(parametricBands = a.parametricBands.filterNot { it.id == band.id })) }, enabled = enabled) {
                    Icon(Icons.Rounded.DeleteOutline, null, Modifier.size(18.dp)); Text("Remove filter")
                }
            }
        } }
        TextButton({ actions.audio(a.copy(parametricEnabled = true, parametricBands = a.parametricBands + ParametricBand())) },
            enabled = enabled && a.parametricBands.size < AdvancedAudioSettings.MAX_PARAMETRIC_BANDS) {
            Icon(Icons.Rounded.Add, null, Modifier.size(18.dp)); Text("Add filter")
        }
    }
}

@Composable
private fun GraphicFader(hz: Float, gain: Float, enabled: Boolean, width: Dp, height: Dp, onChange: (Float) -> Unit) {
    var value by remember { mutableFloatStateOf(gain) }; var changing by remember { mutableStateOf(false) }; var editing by remember { mutableStateOf(false) }
    LaunchedEffect(gain, enabled) { if (!changing || !enabled) value = gain; if (!enabled) changing = false }
    Column(Modifier.width(width), horizontalAlignment = Alignment.CenterHorizontally) {
        TextButton({ editing = true }, enabled = enabled, contentPadding = PaddingValues(0.dp),
            modifier = Modifier.semantics { contentDescription = "Set ${frequency(hz)} gain" }) { Text(number(value, 1)) }
        Box(Modifier.height(height).fillMaxWidth(), contentAlignment = Alignment.Center) {
            Slider(value, { changing = true; value = it }, onValueChangeFinished = { onChange(value); changing = false },
                valueRange = -24f..24f, enabled = enabled, modifier = Modifier.requiredWidth(height - 10.dp).rotate(-90f)
                    .semantics { contentDescription = "${number(hz)} hertz equalizer gain in decibels" })
        }
        Text(if (hz >= 1000) "${number(hz / 1000, 1)}k" else number(hz, 1), style = MaterialTheme.typography.labelSmall)
    }
    if (editing) SoundNumberDialog("${frequency(hz)} gain", value, -24f..24f, { editing = false }) { value = it; onChange(it); editing = false }
}

@Composable
private fun TonePage(state: PlaybackState, actions: SoundActions) {
    val a = state.audio; val enabled = state.connected
    SoundSection("Tone", enabled, a.toneEnabled, { actions.audio(a.copy(toneEnabled = it)) }, onReset = {
        actions.audio(a.copy(bassDb = 0f, bassFrequencyHz = 100f, bassQ = .70710677f,
            trebleDb = 0f, trebleFrequencyHz = 10_000f, trebleQ = .70710677f))
    }) {
        SoundNumber("Bass", a.bassDb, -18f..18f, enabled, { actions.audio(a.copy(bassDb = it)) }, ::decibels)
        SoundNumber("Treble", a.trebleDb, -18f..18f, enabled, { actions.audio(a.copy(trebleDb = it)) }, ::decibels)
        SoundSection("Tone frequencies", enabled, initiallyExpanded = false, help = SoundHelp.ToneFrequencies,
            summary = "Bass ${frequency(a.bassFrequencyHz)} · Treble ${frequency(a.trebleFrequencyHz)}") {
            SoundNumber("Bass frequency", a.bassFrequencyHz, 20f..1000f, enabled, { actions.audio(a.copy(bassFrequencyHz = it)) }, ::frequency, true)
            SoundNumber("Bass Q", a.bassQ, .1f..4f, enabled, { actions.audio(a.copy(bassQ = it)) }, logarithmic = true, help = SoundHelp.ShelfQ)
            SoundNumber("Treble frequency", a.trebleFrequencyHz, 1000f..20_000f, enabled, { actions.audio(a.copy(trebleFrequencyHz = it)) }, ::frequency, true)
            SoundNumber("Treble Q", a.trebleQ, .1f..4f, enabled, { actions.audio(a.copy(trebleQ = it)) }, logarithmic = true, help = SoundHelp.ShelfQ)
        }
    }
    SoundSection("Stereo", enabled, onReset = { actions.audio(a.copy(balance = 0f, stereoWidth = 1f, mono = false, swapChannels = false)) }) {
        SoundNumber("Balance", a.balance, -1f..1f, enabled, { actions.audio(a.copy(balance = it)) },
            { if (it == 0f) "Center" else "${if (it < 0) "L" else "R"} ${(kotlin.math.abs(it) * 100).roundToInt()}%" })
        SoundNumber("Stereo width", a.stereoWidth, 0f..2f, enabled, { actions.audio(a.copy(stereoWidth = it)) }, { "${(it * 100).roundToInt()}%" }, help = SoundHelp.StereoWidth)
        SoundSwitch("Mono", a.mono, enabled, { actions.audio(a.copy(mono = it)) }, help = SoundHelp.Mono)
        SoundSwitch("Swap left / right", a.swapChannels, enabled, { actions.audio(a.copy(swapChannels = it)) })
    }
}

@Composable
private fun LevelControls(state: PlaybackState, actions: SoundActions) {
    val a = state.audio
    val enabled = state.connected
    SoundSection("Levels", enabled, onReset = { actions.volume(1f); actions.audio(a.copy(preampDb = 0f)) }) {
        SoundNumber("Player volume", state.volume, 0f..1f, enabled, actions.volume, { "${(it * 100).roundToInt()}%" }, help = SoundHelp.PlayerVolume)
        SoundNumber("Preamp", a.preampDb, -60f..24f, enabled, { actions.audio(a.copy(preampDb = it)) }, ::decibels, help = SoundHelp.Preamp)
    }
}

@Composable
private fun GainPage(state: PlaybackState, actions: SoundActions, split: Boolean) {
    val a = state.audio; val enabled = state.connected; val rg = a.replayGain
    if (!split) LevelControls(state, actions)
    SoundSection("ReplayGain", enabled, onReset = { actions.audio(a.copy(replayGain = ReplayGainSettings())) }, help = SoundHelp.ReplayGain) {
        SoundChoice("ReplayGain mode", rg.mode, ReplayGainMode.entries.map { it to it.name }, enabled, help = SoundHelp.ReplayGainMode) { actions.audio(a.copy(replayGain = rg.copy(mode = it))) }
        if (rg.mode != ReplayGainMode.Off) {
            SoundNumber("ReplayGain preamp", rg.preampDb, -24f..24f, enabled, { actions.audio(a.copy(replayGain = rg.copy(preampDb = it))) }, ::decibels, help = SoundHelp.ReplayGainPreamp)
            SoundNumber("Untagged preamp", rg.noTagsPreampDb, -24f..24f, enabled, { actions.audio(a.copy(replayGain = rg.copy(noTagsPreampDb = it))) }, ::decibels, help = SoundHelp.UntaggedPreamp)
            SoundSwitch("Prevent clipping from tagged peaks", rg.preventClipping, enabled, { actions.audio(a.copy(replayGain = rg.copy(preventClipping = it))) }, help = SoundHelp.TaggedPeaks)
            DetailRow("Applied gain", "${state.audioPath.replayGainSource} · ${decibels(state.audioPath.replayGainDb)}")
        }
    }
    SoundSection("Limiter", enabled, a.limiterEnabled, { actions.audio(a.copy(limiterEnabled = it)) },
        onReset = { actions.audio(a.copy(limiterEnabled = true, limiterCeilingDb = 0f, limiterReleaseMs = 80f)) }, help = SoundHelp.Limiter) {
        SoundNumber("Limiter ceiling", a.limiterCeilingDb, -12f..0f, enabled, { actions.audio(a.copy(limiterCeilingDb = it)) }, ::decibels, help = SoundHelp.LimiterCeiling)
        SoundNumber("Limiter release", a.limiterReleaseMs, 10f..1000f, enabled, { actions.audio(a.copy(limiterReleaseMs = it)) }, { "${number(it, 0)} ms" }, true, help = SoundHelp.LimiterRelease)
    }
}

@Composable
private fun TempoControls(state: PlaybackState, actions: SoundActions) {
    val enabled = state.connected
    SoundSection("Tempo / pitch", enabled, onReset = { actions.speed(1f); actions.pitch(1f) }) {
        SoundNumber("Playback speed", state.speed, .25f..3f, enabled, actions.speed, { "${number(it)}×" }, help = SoundHelp.PlaybackSpeed)
        SoundNumber("Pitch", (12f * log2(state.pitch.coerceAtLeast(.01f))).coerceIn(-12f, 12f), -12f..12f, enabled,
            { actions.pitch(2.0.pow(it / 12.0).toFloat()) }, { "${if (it > 0) "+" else ""}${number(it)} st" }, help = SoundHelp.Pitch)
    }
}

@Composable
private fun PlaybackPage(state: PlaybackState, actions: SoundActions, split: Boolean, expandNavigation: Boolean) {
    val o = state.options; val enabled = state.connected
    if (!split) TempoControls(state, actions)
    SoundSection("Transitions", enabled, initiallyExpanded = false,
        summary = when (o.autoCrossfade) {
            AutoCrossfade.Off -> "Automatic crossfade off"
            AutoCrossfade.Always -> "Crossfade all tracks · ${number(o.crossfadeMs / 1000f)} s"
            AutoCrossfade.Shuffle -> "Crossfade while shuffled · ${number(o.crossfadeMs / 1000f)} s"
            AutoCrossfade.AlbumBoundary -> "Crossfade between albums · ${number(o.crossfadeMs / 1000f)} s"
        }, onReset = {
        actions.options(o.copy(autoCrossfade = AutoCrossfade.Off, crossfadeMs = 5_000, manualCrossfadeMs = 0,
            fadeCurve = FadeCurve.EqualPower, pauseFadeMs = 0, seekFadeMs = 0, gapMs = 0))
    }) {
        SoundChoice("Automatic crossfade", o.autoCrossfade, listOf(AutoCrossfade.Off to "Off", AutoCrossfade.Always to "All tracks",
            AutoCrossfade.Shuffle to "While shuffled", AutoCrossfade.AlbumBoundary to "Between albums"), enabled, help = SoundHelp.AutomaticCrossfade) { actions.options(o.copy(autoCrossfade = it)) }
        SoundNumber("Crossfade duration", o.crossfadeMs.toFloat(), 250f..15_000f, enabled, { actions.options(o.copy(crossfadeMs = it.roundToInt())) }, ::milliseconds, help = SoundHelp.CrossfadeDuration)
        SoundNumber("Manual track crossfade", o.manualCrossfadeMs.toFloat(), 0f..10_000f, enabled, { actions.options(o.copy(manualCrossfadeMs = it.roundToInt())) }, ::milliseconds, help = SoundHelp.ManualCrossfade)
        SoundChoice("Fade curve", o.fadeCurve, listOf(FadeCurve.EqualPower to "Equal power", FadeCurve.Linear to "Linear"), enabled, help = SoundHelp.FadeCurve) { actions.options(o.copy(fadeCurve = it)) }
        SoundNumber("Play / pause fade", o.pauseFadeMs.toFloat(), 0f..3_000f, enabled, { actions.options(o.copy(pauseFadeMs = it.roundToInt())) }, ::milliseconds, help = SoundHelp.PauseFade)
        SoundNumber("Seek fade", o.seekFadeMs.toFloat(), 0f..500f, enabled, { actions.options(o.copy(seekFadeMs = it.roundToInt())) }, ::milliseconds, help = SoundHelp.SeekFade)
        SoundNumber("Gap between tracks", o.gapMs.toFloat(), 0f..10_000f, enabled, { actions.options(o.copy(gapMs = it.roundToInt())) }, ::milliseconds, help = SoundHelp.Gap)
    }
    SoundSection("Navigation", enabled, initiallyExpanded = expandNavigation,
        summary = if (o.previousRestartsTrack) "Previous restarts after ${number(o.previousRestartMs / 1000f)} s"
            else "Previous always changes tracks", onReset = {
        actions.options(o.copy(seekJumpSeconds = 10, previousRestartsTrack = true, previousRestartMs = 3_000,
            skipOnError = false, stopAfterCurrent = false))
    }) {
        SoundNumber("Seek jump", o.seekJumpSeconds.toFloat(), 1f..120f, enabled, { actions.options(o.copy(seekJumpSeconds = it.roundToInt())) }, { "${it.roundToInt()} s" })
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton({ actions.seekBy(-o.seekJumpSeconds * 1000L) }, enabled = enabled && state.currentTrack != null) { Text("−${o.seekJumpSeconds}s") }
            OutlinedButton({ actions.seekBy(o.seekJumpSeconds * 1000L) }, enabled = enabled && state.currentTrack != null) { Text("+${o.seekJumpSeconds}s") }
        }
        SoundSwitch("Previous restarts current track", o.previousRestartsTrack, enabled,
            { actions.options(o.copy(previousRestartsTrack = it)) },
            detail = "Applies to back swipes and Previous controls, including widgets and connected devices.", help = SoundHelp.PreviousRestart)
        SoundNumber("Restart after", o.previousRestartMs / 1_000f, 1f..30f, enabled && o.previousRestartsTrack,
            { actions.options(o.copy(previousRestartMs = (it * 1_000).roundToInt())) }, { "${number(it)} s" })
        if (!o.previousRestartsTrack) Text("Off: go to the previous track. Your restart threshold is kept.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        SoundSwitch("Stop after current track", o.stopAfterCurrent, enabled, { actions.options(o.copy(stopAfterCurrent = it)) })
        SoundSwitch("Skip tracks that fail to play", o.skipOnError, enabled, { actions.options(o.copy(skipOnError = it)) }, help = SoundHelp.SkipErrors)
    }
    SoundSection("Silence", enabled, state.skipSilence, actions.skipSilence, initiallyExpanded = false,
        onReset = { actions.options(o.copy(silenceThresholdDb = -50f, silenceMinMs = 200, silencePaddingMs = 30)) }, help = SoundHelp.Silence,
        summary = if (state.skipSilence) "Skip passages below ${decibels(o.silenceThresholdDb)}" else "Keep quiet passages") {
        SoundNumber("Silence threshold", o.silenceThresholdDb, -90f..-20f, enabled, { actions.options(o.copy(silenceThresholdDb = it)) }, ::decibels, help = SoundHelp.SilenceThreshold)
        SoundNumber("Minimum silence", o.silenceMinMs.toFloat(), 50f..2_000f, enabled, { actions.options(o.copy(silenceMinMs = it.roundToInt())) }, ::milliseconds, help = SoundHelp.MinimumSilence)
        SoundNumber("Retained silence", o.silencePaddingMs.toFloat(), 0f..200f, enabled, { actions.options(o.copy(silencePaddingMs = it.roundToInt())) }, ::milliseconds, help = SoundHelp.RetainedSilence)
    }
    LoopAndBookmarks(state, actions)
    SleepControls(state, actions)
}

@Composable
private fun LoopAndBookmarks(state: PlaybackState, actions: SoundActions) {
    val enabled = state.connected && state.currentTrack != null
    var bookmark by remember { mutableStateOf(false) }
    SoundSection("A–B loop / bookmarks", state.connected, initiallyExpanded = false, help = SoundHelp.LoopBookmarks,
        summary = "${if (state.loop == null) "No loop" else "Loop set"} · ${state.bookmarks.size} bookmarks") {
        DetailRow("A", state.loop?.startMs?.let(::formatDuration) ?: "—")
        DetailRow("B", state.loop?.endMs?.let(::formatDuration) ?: "—")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(actions.loopA, enabled = enabled) { Text("Set A") }
            OutlinedButton(actions.loopB, enabled = enabled && state.loop?.let {
                it.trackId == state.currentTrack?.id && state.positionMs > it.startMs + 250
            } == true) { Text("Set B") }
            TextButton(actions.clearLoop, enabled = enabled && state.loop != null) { Text("Clear") }
        }
        TextButton({ bookmark = true }, enabled = enabled) { Icon(Icons.Rounded.Add, null, Modifier.size(18.dp)); Text("Bookmark position") }
        state.bookmarks.forEach { mark -> Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            TextButton({ actions.playBookmark(mark.id) }, Modifier.weight(1f).semantics {
                contentDescription = "Jump to bookmark ${mark.title} at ${formatDuration(mark.positionMs)}"
            }, enabled = enabled) { Text("${formatDuration(mark.positionMs)} · ${mark.title}", Modifier.fillMaxWidth()) }
            IconButton({ actions.deleteBookmark(mark.id) }, enabled = state.connected) { Icon(Icons.Rounded.DeleteOutline, "Delete bookmark ${mark.title}") }
        } }
    }
    if (bookmark) SoundTextDialog("Bookmark", "Name", formatDuration(state.positionMs), "Save", { bookmark = false }) { actions.addBookmark(it); bookmark = false }
}

@Composable
private fun SleepControls(state: PlaybackState, actions: SoundActions) {
    val o = state.options; val enabled = state.connected
    var custom by remember { mutableStateOf(false) }; var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(state.sleepEndTimeMs) { while (state.sleepEndTimeMs != null) { now = System.currentTimeMillis(); delay(1000) } }
    val timerStatus = if (state.sleepFinishingTrack) "End of current track" else
        state.sleepEndTimeMs?.let { formatDuration((it - now).coerceAtLeast(0)) } ?: "Off"
    SoundSection("Sleep timer", enabled, initiallyExpanded = false, summary = timerStatus) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(timerStatus, Modifier.weight(1f))
            if (state.sleepEndTimeMs != null || state.sleepFinishingTrack)
                TextButton(actions.cancelSleep, enabled = enabled) { Text("Cancel timer") }
        }
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(15, 30, 60, 90).forEach { minutes -> FilterChip(false, { actions.sleep(minutes) }, enabled = enabled, label = { Text("${minutes}m") }) }
            FilterChip(false, { custom = true }, enabled = enabled, label = { Text("Custom") })
        }
        SoundSwitch("Finish current track", o.sleepFinishTrack, enabled, { actions.options(o.copy(sleepFinishTrack = it)) }, help = SoundHelp.FinishTrack)
        SoundNumber("Sleep fade", o.sleepFadeMs.toFloat(), 0f..30_000f, enabled, { actions.options(o.copy(sleepFadeMs = it.roundToInt())) }, ::milliseconds, help = SoundHelp.SleepFade)
    }
    if (custom) SoundNumberDialog("Sleep timer minutes", 30f, 1f..1440f, { custom = false }) { actions.sleep(it.roundToInt()); custom = false }
}

@Composable
private fun OutputPage(state: PlaybackState, actions: SoundActions, split: Boolean) {
    val o = state.options; val a = state.audio; val enabled = state.connected; val path = state.audioPath
    SoundSection("Audio path", enabled, initiallyExpanded = true, help = SoundHelp.AudioPath,
        summary = "${path.device} · ${rate(path.outputRate)}") {
        DetailRow("Source", "${path.sourceMime} · ${rate(path.sourceRate)} · ${channels(path.sourceChannels)}")
        DetailRow("Decoder", path.decoder); DetailRow("Decoded PCM", path.decodedEncoding)
        DetailRow("Processing", if (a.enabled) "Float DSP" else "DSP bypassed")
        DetailRow("Tempo / pitch", "${number(state.speed)}× · ${number(12f * log2(state.pitch.coerceAtLeast(.01f)))} st")
        DetailRow("ReplayGain", "${path.replayGainSource} · ${decibels(path.replayGainDb)}")
        DetailRow("Transitions", path.transition)
        DetailRow("AudioTrack", "${rate(path.outputRate)} · ${path.outputEncoding} · ${channels(path.outputChannels)}")
        DetailRow("Configured buffer", "${path.bufferFrames} frames · ${path.bufferBytes} bytes · ${path.bufferDurationMs} ms")
        DetailRow("Output", path.device); DetailRow("Audio session", path.audioSessionId.toString())
        if (!split) OutputMeters(path)
    }
    SoundSection("Output format / buffer", enabled, initiallyExpanded = false,
        summary = "${if (o.outputFloat) "Float" else "16-bit"} · ${if (o.outputSampleRate == 0) "Automatic rate" else rate(o.outputSampleRate)} · ${o.bufferMs} ms buffer", onReset = {
        actions.options(o.copy(outputFloat = true, outputSampleRate = 0, bufferMs = 250, preferSoftwareDecoder = false, preloadSeconds = 15))
        actions.audio(a.copy(ditherEnabled = false))
    }) {
        SoundSwitch("Request float output", o.outputFloat, enabled, { actions.options(o.copy(outputFloat = it)) }, help = SoundHelp.FloatOutput)
        SoundChoice("Requested sample rate", o.outputSampleRate, PlaybackOptions.sampleRates.map { it to if (it == 0) "Automatic" else rate(it) }, enabled, help = SoundHelp.SampleRate) { actions.options(o.copy(outputSampleRate = it)) }
        SoundNumber("Requested buffer", o.bufferMs.toFloat(), 60f..1000f, enabled, { actions.options(o.copy(bufferMs = it.roundToInt())) }, ::milliseconds, help = SoundHelp.Buffer)
        SoundNumber("Preload", o.preloadSeconds.toFloat(), 3f..60f, enabled, { actions.options(o.copy(preloadSeconds = it.roundToInt())) }, { "${it.roundToInt()} s" }, help = SoundHelp.Preload)
        SoundSwitch("Prefer software decoder", o.preferSoftwareDecoder, enabled, { actions.options(o.copy(preferSoftwareDecoder = it)) }, help = SoundHelp.SoftwareDecoder)
        SoundSwitch("Dither integer output", a.ditherEnabled, enabled, { actions.audio(a.copy(ditherEnabled = it)) }, help = SoundHelp.Dither)
    }
    SoundSection("Output profile", enabled, initiallyExpanded = false, help = SoundHelp.OutputProfile,
        summary = if (state.outputProfile == null) "No saved profile for this output" else "Saved settings for ${path.device}") {
        DetailRow("Current output", path.device); DetailRow("Profile", if (state.outputProfile == null) "None" else "Saved")
        TextButton({ actions.bindOutput(path.device) }, enabled = enabled && path.audioSessionId > 0 && ':' in path.deviceKey) {
            Text("Save current settings for this output")
        }
        if (state.outputProfile != null) TextButton({ actions.bindOutput(null) }, enabled = enabled) { Text("Forget output profile") }
    }
    SoundSection("Focus / connection", enabled, initiallyExpanded = false,
        summary = "Interruptions and headphone / Bluetooth resume", onReset = {
        actions.options(o.copy(audioFocus = true, duckBehavior = DuckBehavior.LowerVolume, duckVolume = .2f,
            resumeAfterFocus = true, resumeHeadset = false, resumeBluetooth = false))
    }) {
        SoundSwitch("Audio focus", o.audioFocus, enabled, { actions.options(o.copy(audioFocus = it)) }, help = SoundHelp.AudioFocus)
        SoundChoice("Temporary interruption", o.duckBehavior, listOf(DuckBehavior.LowerVolume to "Lower volume", DuckBehavior.Pause to "Pause"), enabled, help = SoundHelp.TemporaryInterruption) { actions.options(o.copy(duckBehavior = it)) }
        if (o.duckBehavior == DuckBehavior.LowerVolume) SoundNumber("Ducked volume", o.duckVolume, 0f..1f, enabled, { actions.options(o.copy(duckVolume = it)) }, { "${(it * 100).roundToInt()}%" }, help = SoundHelp.DuckedVolume)
        SoundSwitch("Resume after interruption", o.resumeAfterFocus, enabled, { actions.options(o.copy(resumeAfterFocus = it)) }, help = SoundHelp.ResumeFocus)
        SoundSwitch("Resume when headphones connect", o.resumeHeadset, enabled, { actions.options(o.copy(resumeHeadset = it)) }, help = SoundHelp.ResumeHeadphones)
        SoundSwitch("Resume when Bluetooth connects", o.resumeBluetooth, enabled, { actions.options(o.copy(resumeBluetooth = it)) }, help = SoundHelp.ResumeBluetooth)
    }
    SoundSection("Android route capabilities", enabled, initiallyExpanded = false, help = SoundHelp.RouteCapabilities,
        summary = "Reported formats and playback diagnostics") {
        DetailRow("Reported sample rates", path.deviceRates.takeIf { it.isNotEmpty() }?.joinToString { rate(it) } ?: "Not reported")
        DetailRow("Reported encodings", path.deviceEncodings.takeIf { it.isNotEmpty() }?.joinToString() ?: "Not reported")
        DetailRow("Audio underruns", state.audioUnderruns.toString()); DetailRow("Engine recoveries", state.engineRecoveries.toString())
        DetailRow("Processed frames", path.dspFrames.toString()); DetailRow("Crossfades", path.crossfades.toString())
    }
}

@Composable
private fun OutputMeters(path: AudioPathState) {
    Row(Modifier.fillMaxWidth().padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("Before player / Android volume", style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
        SoundHelpButton("Output meters", SoundHelp.Meters)
    }
    listOf(Triple("L", path.peakLeft, path.rmsLeft), Triple("R", path.peakRight, path.rmsRight)).forEach { (label, peak, rms) ->
        Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(label, Modifier.width(24.dp), style = MaterialTheme.typography.labelMedium)
            LinearProgressIndicator(progress = { peak.coerceIn(0f, 1f) }, modifier = Modifier.weight(1f).height(6.dp),
                color = if (peak > 1f) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary, drawStopIndicator = {})
        }
        Text("${dbfs(peak)} peak · ${dbfs(rms)} RMS", style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 24.dp))
    }
    DetailRow("Limiter reduction", decibels(path.limiterReductionDb)); DetailRow("Clipped samples", path.clippedSamples.toString())
}

@Composable
private fun DetailRow(title: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Text(title, Modifier.weight(.42f), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, Modifier.weight(.58f), style = MaterialTheme.typography.bodySmall)
    }
}

private fun filterName(type: DspFilterType) = when (type) {
    DspFilterType.Peak -> "Peak"; DspFilterType.LowShelf -> "Low shelf"; DspFilterType.HighShelf -> "High shelf"
    DspFilterType.LowPass -> "Low pass"; DspFilterType.HighPass -> "High pass"; DspFilterType.Notch -> "Notch"
}
private fun milliseconds(value: Float) = if (value == 0f) "Off" else "${number(value, 0)} ms"
private fun rate(value: Int) = if (value > 0) "${number(value / 1000f, 1)} kHz" else "—"
private fun channels(value: Int) = when { value <= 0 -> "—"; value == 1 -> "mono"; value == 2 -> "stereo"; else -> "$value channels" }
private fun dbfs(value: Float) = if (value > .000001f && value.isFinite()) "${number(20 * log10(value), 1)} dBFS" else "−∞ dBFS"

private fun filterHelp(type: DspFilterType) = when (type) {
    DspFilterType.Peak -> SoundHelp.Peak
    DspFilterType.LowShelf -> SoundHelp.LowShelf
    DspFilterType.HighShelf -> SoundHelp.HighShelf
    DspFilterType.LowPass -> SoundHelp.LowPass
    DspFilterType.HighPass -> SoundHelp.HighPass
    DspFilterType.Notch -> SoundHelp.Notch
}
