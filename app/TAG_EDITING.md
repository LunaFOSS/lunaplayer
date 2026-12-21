# Tag inspection and editing

Open **Track information** for a local library track. Expand **Embedded tags** and tap the pencil beside a field, or use **Edit tags** to change several fields at once. Both editors use the same save checks. Changes stay in the editor until you tap **Save**. Files opened for playback only are read-only.

## Supported fields

- **MP3 with ID3v2.3 or ID3v2.4** supports standard text frames and custom text descriptions. Track and disc fields accept a single number or a number and total such as `3/12`. A file with only ID3v1 tags retains those values when a new ID3v2.4 tag is created. Repeated ID3v2.3 values use null-separated text, which some older readers do not support.
- **FLAC and Ogg Vorbis** support standard and custom Vorbis comments, including repeated values.
- **M4A with iTunes metadata** supports single-value text such as title, artist, album, genre and date, plus track and disc numbers with optional totals. Choose a standard field to add it. Artwork, freeform fields, repeated values and localized fields stay read-only. The writer requires a single track, one media region, 32-bit chunk offsets and an existing metadata list. Unsupported layouts open read-only.

The reader shows the original field names and the values exposed by the parser. Unknown binary payloads and structured credits stay read-only. **Edit album art** replaces the front cover on supported MP3, FLAC and Ogg Vorbis files with a JPEG or PNG while preserving other pictures and metadata. See [artwork limits](PLAYBACK_RULES_AND_WIDGETS.md#artwork).

Embedded fields use their declared container encoding. Common information prefers these values over Android retriever strings. A conservative display-only fallback repairs exact UTF-8-as-Latin-1 runs containing C1 control characters in Android metadata and cached catalog or queue metadata; valid accented text and raw tag values are retained.

All parsing and file IO occur off the UI thread and only for explicitly opened track information. Content URIs are copied to an app-private temporary file for the library's random-access reader. Saving requires temporary storage for an original recovery copy and an edited staging copy.

## Verified saves

When you tap **Save**, Luna Player takes the following steps.

1. Acquire an acknowledged playback edit token so a decoder cannot open the source during replacement.
2. Obtain Android write access if needed through MediaStore consent on Android 10+, storage write permission on Android 8/9 or a write grant to the same document through the system picker.
3. Copy the original, check that its hash still matches the inspected snapshot, and edit a staging copy. The M4A writer updates the supported metadata boxes directly. Other formats use Jaudiotagger in Android mode.
4. Read the staging copy again. Verify the requested fields or front cover, unchanged tag fields, retained artwork, and encoded audio. MP3 checks skip the leading tag. FLAC checks include unchanged metadata blocks and encoded audio. Ogg checks compare packets independently of comment pages. M4A checks compare the media bytes and every chunk offset relative to the media. Untouched M4A metadata boxes are copied in order and verified byte for byte to preserve values the parser may omit.
5. Retain a recovery manifest and original before overwriting the URI. Verify the saved file's complete hash. If replacement fails, attempt to restore and verify the original. If recovery cannot finish, retain the original and offer **Restore original** when track information is reopened.
6. Publish refreshed library metadata and reopen the playback source paused, releasing only the acquired edit token.

Document providers do not offer a universal atomic replacement operation. The original recovery copy protects interrupted app writes and failed-provider recovery; it is not a guarantee against power loss, inaccessible providers, or loss of app storage. Recovery copies are private app data and are removed after successful verification or restoration. Playback remains paused after editing.

The implementation uses [jaudiotagger 3.0.1](https://www.jthink.net/jaudiotagger/index.jsp), including its Android artwork mode. Native field names are retained; repeated Vorbis fields follow the [Xiph comment specification](https://xiph.org/vorbis/doc/v-comment.html). FLAC block preservation follows the [FLAC format reference](https://xiph.org/flac/format.html), and URI consent follows [Android's shared-media write guidance](https://developer.android.com/training/data-storage/shared/media#update-other-apps-files).

Tests use generated short sine-wave files only. JVM tests cover ID3v2.3/2.4, FLAC/Ogg custom and repeated values, unknown fields, artwork and encoded-audio preservation, stale snapshots, permission denial, provider verification failure and recovery. A separate Android test exercises MP3, FLAC and M4A file-descriptor writes in the release build. These fixtures do not establish compatibility with every malformed tag, encrypted frame or document provider.
