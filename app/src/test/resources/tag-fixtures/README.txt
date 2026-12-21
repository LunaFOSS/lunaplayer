Test-only original audio: 0.4 second 440 Hz sine wave generated using ffmpeg's lavfi sine source.
No third-party music or artwork is included. These files appear only in JVM test resources and Android test assets.
MP3: libmp3lame, 128 kb/s, ID3v2.4. FLAC: native FLAC encoder. Ogg: libvorbis.
All fixtures use 44,100 Hz mono and the TITLE tag "Original title".

M4A uses FFmpeg's native AAC encoder at 96 kb/s with -movflags +faststart,
artist "Original artist", track 3/13 and disc 1/3. To reproduce it, append two boxes
to ilst and increase the ilst, meta, udta and moov sizes and the single stco
offset by the combined length of the new boxes.
The covr box contains a 2x2 black PNG from FFmpeg's color source (data type 14).
One ---- box has mean "com.apple.iTunes", name "CATALOGNUMBER" and two UTF-8
data boxes (type 1, locale 0) containing "CAT-001" and "CAT-002". Keeping both
values in one box catches writers that silently discard the second value.
