# Luna Player audio engine

Luna Player owns `app/src/main/java/androidx/media3/exoplayer/audio/LunaAudioSink.java`, a source fork of AndroidX Media3 **1.11.0** `DefaultAudioSink`. Its original Android Open Source Project copyright and Apache 2.0 header remain intact. The full license is distributed in [Apache-2.0.txt](src/main/assets/licenses/Apache-2.0.txt).

## Provenance

The source was copied from `androidx/media3/exoplayer/audio/DefaultAudioSink.java` in Google's published [media3-exoplayer 1.11.0 sources JAR](https://dl.google.com/dl/android/maven2/androidx/media3/media3-exoplayer/1.11.0/media3-exoplayer-1.11.0-sources.jar), SHA-256:

```text
2d583de9d39b48e45f9a29f1d94d23032c0642cfc7ca4bbe1967071d26a60ed6
```

The corresponding [media3-common 1.11.0 sources JAR](https://dl.google.com/dl/android/maven2/androidx/media3/media3-common/1.11.0/media3-common-1.11.0-sources.jar), containing `SonicAudioProcessor` and the processor interfaces, has SHA-256:

```text
a1fdf302c059a4d75b3005996a85d96619ccff4a4bf53435bf1f9fd053d86e3e
```

The fork remains in Media3's audio package to use its package-private implementation helpers. It has a distinct class name and is compiled with the app; it does not replace, rewrite, or shadow `DefaultAudioSink` in an AAR.

## Maintained differences

1. Rename the sink and its builder return type to `LunaAudioSink`.
2. Reuse the original `DefaultAudioSink` nested provider interfaces and default chain instead of redeclaring incompatible copies. Existing Media3 output providers therefore retain their original types.
3. Add the custom processor chain after either PCM conversion branch. Upstream bypasses the custom chain for float output.
4. Permit audio-processor speed, pitch, and silence handling for float PCM. Media3 1.11.0 `SonicAudioProcessor.configure` explicitly accepts PCM16 and PCM float; its float implementation preserves the encoding.
5. When float processing is enabled, normalize **all linear PCM** to float, including decoded PCM16. The final chain stage determines the actual output encoding. Builder documentation describes this contract.

Encoder-delay/padding trimming, channel mapping, gapless stream reconfiguration, native output position handling, media-time checkpoints, writes, output-provider negotiation, audio focus interfaces, and release behavior are retained from upstream. Offload, passthrough, and tunneling restrictions remain. Callers enabling float processing must supply the float-capable Luna Player chain; the legacy default chain is retained only for compatibility with integer-mode callers.

## Luna Player chain

Each player/deck gets its own `LunaAudioProcessorChain` and processor instances:

```text
Decoder PCM → Media3 trim/channel map → float conversion
            → silence removal → Sonic speed/pitch/sample rate
            → Luna Player DSP → optional final PCM16 quantization → AudioOutput
```

The sink should have `setEnableFloatOutput(true)`. The chain's `outputFloat` option selects float output or final PCM16 conversion, allowing high-precision processing in both cases. Supported requested rates are source rate (`0`), 44.1, 48, 88.2, 96, 176.4, and 192 kHz. Sonic supplies resampling; this is not a claim to SoX or a device's final DAC rate.

`LunaSilenceAudioProcessor` accepts float and PCM16. It detects silence across every channel, preserves short quiet passages and leading/trailing padding byte-for-byte, and buffers only a bounded detection window. Detection is before Sonic, so threshold durations use source time rather than changing with playback speed. The chain converts removed source frames into the output sample-rate domain for the sink's existing media-clock accounting. It does not multiply skipped duration by playback speed. Configuration rejects lookahead exceeding 16 MiB instead of allocating an unbounded buffer.

`PcmOutputAudioProcessor` performs final float-to-PCM16 saturation and rounding, handles non-finite values, and optionally applies TPDF dither. Dither is applied only during float-to-integer conversion, never to float output. Output rate/format and silence window settings require controlled sink reconfiguration. DSP and the final dither flag can update without resetting the pipeline; speed/pitch and skip-silence changes retain the sink's normal drain/checkpoint protocol.

## Processing and controls

`DspAudioProcessor` uses double-precision filter coefficients, histories and calculations with float PCM between processors. It provides:

- Graphic EQ with 5–32 bands, standard 10/15/31-band layouts, custom endpoint frequencies and Q.
- Up to 32 parametric bands: peak, low/high shelf, low/high pass and notch, with left/right/both channel selection.
- Preamp, independent bass/treble shelf frequency/gain/Q, balance, stereo width, mono and channel swap.
- Linked sample-peak limiting with adjustable ceiling/release, output peak/RMS meters, gain reduction and clipping counts. This limiter has no lookahead and is not an oversampled true-peak limiter.
- Smoothed setting changes and ReplayGain. Track, Album and Smart modes use metadata gain/peak values; Smart chooses track gain when shuffled and album gain otherwise. Tagged peak protection covers the ReplayGain stage; later EQ or mixing can still increase peaks.

ReplayGain metadata reads are bounded background operations with shared caching and invalidation. Recognized sources include ID3v2, FLAC/Vorbis comments, Ogg Vorbis/Opus, MP4 freeform fields, APEv2, WAV/AIFF ID3 chunks, and WMA text descriptors. Missing or malformed tags use the configured untagged policy. This is tag-based gain adjustment, not a loudness scan of the entire recording.

## Service, queues and transitions

`PlaybackService` owns playback on a dedicated looper. The logical library queue remains independent of the native decoder window: the active player keeps the current source and a bounded set of successors for ordinary gapless playback. Speed/pitch progress is derived from the active native player's media position, including Sonic's duration mapping and skipped silence.

Crossfades use two real ExoPlayer instances, each with its own decoder, sink, processor chain and AudioTrack. The service prepares the incoming source paused and muted. Once ready, it promotes that deck to the active MediaSession player, retains the old deck for its outgoing tail, and applies complementary envelopes. The outgoing deck is restricted to its current item and released when the transition ends. This is actual overlapping playback, not an animation or an instantaneous track switch hidden by volume changes.

Automatic policies are Off, All tracks, While shuffled and Between albums. Manual changes have their own duration. Linear envelopes preserve the sum of amplitudes; equal-power envelopes preserve the sum of squared amplitudes. The preparation lead time is configurable; automatic fade length is also bounded for short tracks. Play/pause and seek fades, an intentional gap between tracks, stop-after-current, sleep fade/finish-track, configurable seek jumps, A–B loops and persistent bookmarks are separate policies.

The two AudioTracks are mixed by Android. Their transition envelopes are scheduled on the service looper; they are not a single sample-synchronous PCM mixer. Prepared-deck readiness and native output buffering affect the audible handoff. A–B loop seeks likewise use the service clock and decoder seek behavior rather than sample-exact loop rendering. Ordinary gapless playback retains Media3's encoder-delay/padding handling; each codec/container and sample-rate transition still needs native validation.

Queue edits, interruption handling and source edits must cancel obsolete transitions. Tag-writing leases cover active, prepared and outgoing sources. A release failure must reject the write rather than acknowledge an uncertain source state. Output configuration changes rebuild the relevant player while retaining logical selection, native position, playback parameters and nominal user volume; source guards take precedence over rebuilding.

## Focus and output profiles

One `AudioEnvironment` owns Android audio focus for all decks. It can lower volume by a chosen factor or pause on a duck request, optionally resume after transient focus loss, and independently opt in to wired/USB-headset or Bluetooth connection resume. Repeated transient interruptions preserve the original resume intent. Explicit pause, noisy/disconnect events, permanent loss, changed policy and service shutdown invalidate pending automatic resumes. The initial device enumeration is not treated as a new connection.

Named presets persist DSP settings. Output profiles bind DSP plus selected output/interruption settings to the Android device type and reported product name. They do not identify a device by a guaranteed unique hardware serial number. Route changes can restore float/integer output, requested sample rate, buffer target, software-decoder preference and duck behavior. Global queue, sleep and crossfade choices remain playback policies. Profile application that changes the PCM configuration requires an output rebuild.

`LunaRenderersFactory` selects the owned sink and keeps Sonic responsible for tempo/pitch instead of Android `AudioTrack` playback parameters. Software-decoder preference reorders compatible Android MediaCodec decoders; it does not bundle FFmpeg or promise a software decoder for every format. The sink uses Media3's AudioTrack output provider. Buffer targets are frame-aligned and subject to Android's minimum size.

## What Audio Path reports

The diagnostic view separates compressed source format, selected decoder, decoded PCM, processing settings, configured AudioTrack rate/encoding/channels/buffer, audio session and Android route information. Meters describe the active deck's DSP output, before final integer quantization and Android volume/mixing. During a crossfade they do not represent a combined measurement of both decks. Counts and native positions can establish that both players were advancing; they are not measurements of acoustic output.

Device-advertised rates and encodings are capabilities, not proof of the DAC's current operating mode. Configured buffer duration is not total end-to-end latency. Float processing/output preserves the software path's precision but does not increase information in a 16-bit or lossy source.

Android controls the final mix and routing. A requested 192 kHz float AudioTrack alone cannot establish bit-perfect hardware output. The limiter operates per deck before Android sums the crossfade. Correlated material can have a larger combined peak, especially with equal-power envelopes.

## Verification and upgrades

`LunaAudioProcessorChainTest` covers custom-chain inclusion for decoded PCM16/24/float, sub-PCM16 precision, float Sonic speed/resampling and clock mapping, resampled silence accounting, multichannel/chunked silence with end padding, bounded final quantization/dither, and disabling silence after a drain. These are processor/configuration tests; release acceptance must separately exercise actual Android decoding and the native output clock.

Focus tests exercise interruption/connection sequences on SDK 31 and 35, including cancellation of delayed resumes. Persistence tests cover independent presets/profiles/bookmarks, partially specified settings and bounded invalid values. Envelope tests verify endpoints, symmetry and linear/equal-power invariants. When reporting playback tests, include the checks performed, the device or emulator, decoded formats, output configuration, any underruns or stalls and how playback recovered. Software-rendered emulator results do not establish physical-device audio latency or DAC behavior.

On each Media3 upgrade, compare the fork against that release's `DefaultAudioSink` and reapply this small set of behavioral changes. Review the Sonic, trimming, channel mapping, processor lifecycle, and output-provider contracts together. Keep the source provenance and hashes synchronized with the dependency version.
