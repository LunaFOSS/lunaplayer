Luna Player waveform test audio

All recordings are synthetic. Only the instrumentation test APK includes them.

Four-second stereo fixtures

dynamics.mp3 and dynamics.flac use 48 kHz stereo sine waves at 440 Hz on the
left and 660 Hz on the right. The amplitude changes once per second through
0.0, 0.2, 0.4 and 0.8. Both files use the same input.

ffmpeg -i source.wav -c:a libmp3lame -b:a 320k dynamics.mp3
ffmpeg -i source.wav -c:a flac dynamics.flac

MP3 encoding and seek tests

The eight-second signal mixes two sine waves per channel with a slow amplitude
envelope. The four two-second sections use amplitudes of 0.0, 0.12, 0.35 and
0.8 so the tests can check the shape of the decoded waveform.

- dynamics-44100-cbr.mp3 uses 44.1 kHz stereo at 320 kb/s and an ID3v2.3
  Unicode title.
- dynamics-44100-vbr.mp3 uses LAME VBR quality 2 with a Xing gapless header.
- dynamics-44100-no-xing.mp3 uses 192 kb/s without a Xing or Info seek header.
- dynamics-22050-mono.mp3 uses the same signal downmixed to mono and resampled
  to 22.05 kHz for MPEG-2 Layer III at 64 kb/s.

short-silent.mp3 contains 150 milliseconds of the initial silence in 44.1 kHz
stereo at 128 kb/s. Its waveform must stay flat.
