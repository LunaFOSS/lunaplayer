# Playback rules, artwork and widgets

## Podcast mode and shuffle

Open a track's **Playback rules** from its library or player menu. A folder's rules are also available from its library page. Podcast mode remembers the native playback position; shuffle exclusion independently controls eligibility for shuffled playback. Neither changes the audio file or playlist membership. An explicit **Play next** request still plays an excluded track once; repeat-all does not bring that consumed request back into shuffle. Pending explicit requests survive queue restoration.

Rules follow a track's URI and the library's folder path. A track override wins over a folder rule; the nearest configured folder wins over its parents. Folder rules include descendants and respect path boundaries. A track may explicitly opt out of an inherited rule, or return to using the folder rule. Files imported/indexed under different URIs can have separate rules, as elsewhere in the library.

Positions are checkpointed during playback and on pauses, track changes and service shutdown. Completion clears the saved position. A sudden process kill can lose progress since the latest periodic checkpoint. Settings → Playback rules lists assignments and remembered positions, with individual/folder/all resets. Removing an override returns to the inherited folder rule; removing all podcast rules disables resumption. Saved positions remain until reset separately.

Rules and positions use a separate SQLite database, with IO on one background worker. The service keeps a current-position overlay so rapid switches do not wait for disk writes. Reset generations prevent older queued checkpoints from undoing a reset. Podcast checkpoints do not rebuild the library catalog or shuffle order. Shuffling filters the visible logical order while retaining the complete source queue; the native player still prepares only a bounded window.

## Artwork

Track information's artwork button selects a JPEG or PNG to replace the file's front cover. Limits are 12 MB, 8192 pixels per side and 32 megapixels. Image bounds and a sampled decode are validated before saving; original image bytes are retained rather than recompressed.

Cover replacement supports MP3 ID3v2.3/2.4, FLAC and Ogg Vorbis. On supported M4A files you can [edit text and track numbers](TAG_EDITING.md#supported-fields). Under the playback source guard, the tag transaction stages the change, verifies encoded audio and unchanged raw metadata/secondary artwork, and retains recovery data if provider restoration fails. Android may require write consent or a document grant. The artwork revision is persisted in the catalog and queue metadata to invalidate cover, thumbnail and palette caches even when the new image has the same byte size.

Player quick actions can sit at either artwork edge, in its corners, below the cover or track information, or above/below playback controls. Choose up to four actions in the corners or eight in other layouts. Set their order, alignment and opacity in **Customize player**. Spare actions move into an overflow menu when space is limited. The default artwork tap fades the actions for three seconds; a second tap restores them. Artwork tap and long-press behavior are independently configurable.

With Player gestures enabled in Settings → Appearance, dragging horizontally moves the cover with your finger. Releasing a sufficient swipe continues the cover and metadata in the same direction using the release velocity while native playback changes tracks. A short or cancelled drag returns to the current track. Queue boundaries and previous-track restart settle back without an empty-cover transition. Previous/next buttons also use directional transitions. By default, swipe up opens Queue and swipe down returns to the preceding page, including the playlist you opened the player from. Both gestures are configurable. Downward dismissal keeps moving while its outgoing viewport stays stable. Seeking and transport controls keep their own gestures.

## Widgets

**Compact** provides metadata, previous, play/pause and next in one row. **Artwork** fills its area with a cover and puts metadata and transport over the bottom. Narrow artwork widgets retain their cover while hiding extra mode buttons when space is insufficient; very short sizes use the compact layout. Both open Player when their artwork or metadata is tapped. Add either widget from the launcher or request pinning in **Settings → Home screen widgets** on supported devices.

Use **Settings → Home screen widgets → Customize widgets** to choose an installed instance, or use the launcher's Edit action where supported. The editor keeps a live preview above five sections. Each instance saves its own appearance. Cancelling leaves the installed widget unchanged.

| Section | Controls |
| --- | --- |
| Background | Dark/light palette, custom color and opacity, and corner radius. |
| Layout | Horizontal/vertical padding; top/center/bottom content position; controls above/below or before/after metadata; row alignment, button spacing and control order. |
| Text | Independent title and metadata visibility, size, color, font (Sans, Condensed, Serif, Mono), bold, italic, and alignment; optional album name. |
| Buttons | Flat, circle, or rounded backgrounds; separate icon and button colors; icon size; optional previous, next, shuffle/repeat, and customization shortcut. |
| Artwork | Full background, thumbnail, or none; crop/fit; opacity, dimming, corners, and shadow; readability gradient; optional metadata panel with its own color and opacity. |

Colors support swatches, hue/saturation/brightness/alpha controls, and exact `#RRGGBB` or `#AARRGGBB` entry. Tap a slider's value for exact numeric entry. Artwork, Minimal, Glass, Compact, and Bold presets provide starting points. The editor also offers Revert changes and Reset to defaults; drafts survive rotation.

**Artwork background** places the cover across the entire widget behind its controls. **Crop to fill** fills the available area; **Fit whole cover** preserves the entire cover within it. Background opacity, artwork opacity, artwork dimming, and readability gradient are separate controls. A customization shortcut is available on taller artwork-background widgets.

Padding and text size adapt when the widget is too small for the requested values, while preserving the saved settings for larger sizes. Transport touch targets remain at least 48dp. Thumbnails and optional mode buttons hide when space is insufficient. Very short widgets use one row; taller widgets honor the selected text/control placement. The Automatic choice follows the available host size. Reordering controls retains their individual actions; padding and spacing yield before touch targets shrink. Graphic transformations use a bounded cache off the UI thread, and text remains native accessible text.

Widgets use platform RemoteViews and event-driven updates, with periodic polling disabled. Artwork loading and small snapshot persistence run away from the player/UI loop. Explicit immutable PendingIntents control a short-lived MediaController connection. Cold playback waits for the saved queue to restore. On Android 15 and later, a widget that resumes playback with audio focus waits for Media3 to publish the foreground notification before requesting focus. Widgets display the last selected track when playback is inactive, without loading the complete library.

The implementation follows Android's [widget update guidance](https://developer.android.com/develop/ui/views/appwidgets/advanced) and [flexible layout guidance](https://developer.android.com/develop/ui/views/appwidgets/layouts). Launcher placement, cell sizes and pin support depend on the installed launcher. Native tests use an actual AppWidgetHost on an isolated emulator; they do not establish compatibility with every third-party launcher.
