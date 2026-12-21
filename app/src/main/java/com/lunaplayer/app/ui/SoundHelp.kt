package com.lunaplayer.app.ui

import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/** Short, on-demand definitions, kept separate from setting values and their command lifecycle. */
internal enum class SoundHelp(val explanation: String) {
    Processing("Bypasses EQ, tone, preamp, stereo processing and the limiter when off. ReplayGain, speed/pitch and output settings stay active."),
    GraphicEqualizer("Boosts or cuts fixed frequency bands: bass on the left, treble on the right. Lower Preamp if boosts cause distortion."),
    BandLayout("Spaces the selected number of bands between the first and last frequencies. More bands give finer control."),
    GraphicQ("Sets each band's width: higher Q affects a narrower range of frequencies; lower Q spreads the change more widely."),
    ParametricEqualizer("Build your own filters with a chosen frequency, gain, width and channel. Active filters add to the graphic EQ and tone controls."),
    Peak("Boosts or cuts a band around the chosen frequency. Q controls its width."),
    LowShelf("Boosts or cuts frequencies below the chosen frequency. Q changes the shape of the transition."),
    HighShelf("Boosts or cuts frequencies above the chosen frequency. Q changes the shape of the transition."),
    LowPass("Reduces frequencies above the chosen cutoff, keeping lower sounds. Higher Q adds emphasis near the cutoff."),
    HighPass("Reduces frequencies below the chosen cutoff, keeping higher sounds. Higher Q adds emphasis near the cutoff."),
    Notch("Cuts a narrow band around the chosen frequency. Higher Q makes the cut narrower."),
    Channel("Applies this filter to both channels, only the left, or only the right."),
    FilterFrequency("Sets the filter's center or cutoff frequency. Frequencies above half the output sample rate cannot be represented."),
    FilterGain("Positive values boost this frequency range; negative values reduce it. Several boosts can add together, so leave headroom with Preamp."),
    FilterQ("Higher Q narrows peak/notch filters and adds resonance to pass filters. Lower Q gives a broader or gentler effect."),
    ShelfQ("Changes the shelf's transition shape. Higher values can add a bump or dip near its frequency; about 0.7 gives a smooth transition."),
    ToneFrequencies("Moves where bass and treble adjustments take effect. Bass changes the low end; treble changes the high end."),
    StereoWidth("100% keeps the original stereo image; 0% combines it to mono. Values above 100% widen stereo differences and may change mono compatibility."),
    Mono("Combines left and right into the same signal on both sides. This overrides Stereo width."),
    PlayerVolume("Adjusts Luna Player's volume independently of Android's media volume. Preamp instead changes the level inside sound processing."),
    Preamp("Changes the level before EQ and tone processing. Use a negative value to leave room for boosts and reduce clipping."),
    ReplayGain("Uses existing loudness tags to even out playback volume. It does not scan the audio or change the file."),
    ReplayGainMode("Track evens out individual songs; Album preserves an album's level differences. Smart uses Track when shuffled and Album otherwise."),
    ReplayGainPreamp("Adds this gain to the loudness adjustment for tagged tracks. Positive values play louder but leave less headroom."),
    UntaggedPreamp("Used when a track has no usable ReplayGain tags. It does not analyze the track's loudness."),
    TaggedPeaks("Reduces ReplayGain when a stored peak predicts clipping. Later EQ boosts or overlapping tracks can still raise peaks."),
    Limiter("Turns down peaks that exceed the ceiling, linking channels to preserve the stereo image. It limits samples per track, not true peaks or the combined crossfade."),
    LimiterCeiling("Sets the highest allowed sample level. A negative ceiling leaves extra headroom below digital maximum."),
    LimiterRelease("How quickly volume recovers after a peak. Longer times sound smoother but can hold the level down longer."),
    PlaybackSpeed("Changes playback duration while keeping your chosen pitch. 1× is normal speed; processing uses Sonic."),
    Pitch("Changes musical pitch without changing your chosen playback speed. One semitone is one piano key; 12 semitones is an octave."),
    AutomaticCrossfade("Overlaps the end of one track with the start of the next under the chosen rule. Repeat-one, A–B loops and stop-after-current prevent automatic fades."),
    CrossfadeDuration("Sets the target overlap for automatic track changes. Short tracks or preparation delays may shorten it."),
    ManualCrossfade("Overlaps tracks when you select a song or skip manually. Zero switches immediately."),
    FadeCurve("Equal power usually avoids a volume dip between unrelated tracks but can raise combined peaks. Linear uses straight fades and may sound quieter in the middle."),
    PauseFade("Fades the sound in when playing and out when pausing. Zero makes play and pause immediate."),
    SeekFade("Briefly fades out and back in around a seek to soften the jump. Zero seeks immediately."),
    Gap("Adds silence after a track when no automatic crossfade applies. Zero adds no deliberate gap."),
    PreviousRestart("When enabled, back swipes and Previous controls restart the current track after the selected threshold; before it, they select the preceding track. This also applies to widgets, notifications and connected devices. Turn it off to always go to the preceding track. At the beginning of a queue, Previous restarts the first track when there is no preceding track."),
    SkipErrors("Moves past tracks that fail to play. Stops after five consecutive failures instead of skipping indefinitely."),
    Silence("Skips sufficiently quiet passages using the threshold and durations below. Short quiet passages are preserved."),
    SilenceThreshold("Audio below this level in every channel is treated as silence. A higher value skips more quiet audio and can remove soft sounds."),
    MinimumSilence("A quiet passage must last this long before it can be skipped. These durations use the original audio time, regardless of playback speed."),
    RetainedSilence("Keeps a little silence at the edges of a skipped passage. More padding can make speech pauses sound more natural."),
    LoopBookmarks("Set A and B to repeat a passage in the current track. Bookmarks save named positions you can return to later."),
    FinishTrack("When the timer expires, waits until the current track ends before stopping. Otherwise playback pauses at the timer deadline."),
    SleepFade("Sets how long playback fades out when the timer pauses it. Finish current track takes priority while a track is playing."),
    AudioPath("Shows the active track's decoder and configured AudioTrack output. Android may still mix or resample before the physical device."),
    FloatOutput("Requests floating-point AudioTrack output; turning it off uses 16-bit PCM. Processing stays floating point, and Android may convert the output again."),
    SampleRate("Automatic follows the source rate; other choices resample using Sonic. This requests an AudioTrack rate, not a guaranteed DAC rate or added source detail."),
    Buffer("A larger buffer can tolerate more scheduling delays; a smaller one may respond faster. Android enforces a minimum, and this is not total playback latency."),
    Preload("How far before a track ends to prepare the next crossfade track. More lead time can help slow storage but keeps another decoder active longer."),
    SoftwareDecoder("Prefers a compatible Android software decoder when available. It may use more CPU and does not add support for new formats."),
    Dither("Adds very quiet noise when converting to 16-bit output to reduce quantization distortion. It has no effect on float output."),
    OutputProfile("Saves sound and selected output/interruption settings for this Android device type and name. Matching devices can share the same profile."),
    AudioFocus("Coordinates playback with other apps and calls. Turning it off stops Luna Player requesting and responding to audio focus."),
    TemporaryInterruption("Chooses whether a brief duck request lowers the volume or pauses playback. Stronger focus interruptions can still pause it."),
    DuckedVolume("The fraction of your player volume used during a brief interruption. 20% is one fifth of the normal level."),
    ResumeFocus("Resumes after a temporary focus interruption if playback was active beforehand. A manual pause cancels that automatic resume."),
    ResumeHeadphones("Starts or resumes the current queue when wired or USB headphones connect. Existing connections at app startup do not trigger it."),
    ResumeBluetooth("Starts or resumes the current queue when a Bluetooth audio output connects. Existing connections at app startup do not trigger it."),
    RouteCapabilities("Lists rates and encodings advertised by Android, not the DAC's current mode. Underruns count audio starvation; recoveries count engine restarts after errors."),
    Meters("Peak shows the highest sample level; RMS shows average signal energy. These meters cover the active track before player/Android volume, not the combined crossfade."),
    Presets("Presets save sound processing settings; playback policies stay separate. JSON preserves all sound settings, while Equalizer APO exports supported EQ and preamp only."),
}

@Composable
internal fun SoundHelpButton(title: String, help: SoundHelp?) {
    if (help == null) return
    var visible by rememberSaveable(title) { mutableStateOf(false) }
    IconButton(onClick = { visible = true }) {
        Icon(Icons.Rounded.Info, contentDescription = "About $title", modifier = Modifier.size(18.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    if (visible) AlertDialog(onDismissRequest = { visible = false }, title = { Text(title) },
        text = { Text(help.explanation) }, confirmButton = {
            TextButton(onClick = { visible = false }) { Text("Got it") }
        })
}
