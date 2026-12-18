# Changelog

## 0.14.0 · Match creator captions to spoken word times

- Start using the automatic caption timing as soon as it arrives. Check a second track in the same language when the creator supplied one. A failed second request leaves the first track in use.
- Align nearby phrases to compensate for timing differences between the two tracks. Recover a missed word only when the automatic track supplies an individual time slot. Reject ambiguous repeats, insertions and unsupported substitutions.
- Keep the existing audio timing for videos with only automatic captions. Diagnostics report how many additional mutes came from paired captions.
- Import one .mpp in Morphe Manager and repatch a clean supported YouTube APK. Keep your package name and signing key. This version was tested with YouTube 21.30.216.

## 0.13.3 · Match mutes to audio samples

- Allow up to five seconds on cold launch for caption timing before the player queues its first audio packet. Limit very short words followed by sound annotations to the start of the next spoken word.
- Use the media sink’s timestamp on matching PCM16 output buffers. Preserve source bytes, short writes and errors.
- Estimate caption lag from the surrounding speech. Move both ends together to avoid lengthening the mute.
- Retain the volume fallback for unsupported outputs. The filter still requires word timing. It cannot isolate two simultaneous voices.

## 0.12.0 · Protect surrounding dialogue

- Fetch public caption tracks without depending on a timestamp inside the web player JavaScript. Prefer word-timed automatic captions in the chosen language.
- Keep word boundaries intact in the default mode. Leave unanchored sentence matches audible and show the skipped count in diagnostics.
- Check the proportion of separately timed words before accepting a track as complete. Keep richer timing when a less detailed caption response arrives later.
- The optional personal build includes offline timing corrections. It requires no additional app or audio analysis at playback time.
- Incorrect timestamps and overlapping voices remain limitations. No universal accuracy guarantee is implied.

## 0.11.0 - caption timing alpha

- Preserve timestamps around speaker arrows, spaces, punctuation and censored-word markers. Join untimed fragments to their spoken group and preserve intentional partial matches.
- Add bounded early and late protection for automatic word timings. Keep gaps between separate windows audible and retain manual-caption timing and zero-buffer behavior.
- Use playback speed and the next boundary to schedule checks. Re-read the player clock when each timer fires and back off during stalls.
- Count useful timestamp transitions so sparse or repeated zero offsets cannot suppress better timed captions.

## 0.10.1 - simplified settings alpha

- Native Android 14 verification passed for the six-entry main screen, grouped controls, word/channel editing and live channel toolbar alongside all 115 selected patches. Original tested settings restored; temporary helper removed.

- Remove Always censor channels and its global-switch override; keep one whitelist. Legacy override values no longer enable censoring when the main switch is off.
- Reduce the main settings page to six entries. Group timing controls under Mute timing and expert/troubleshooting controls under Advanced settings.
- Remove duplicate preset switches and unused raw-word/channel labels from the interface. The word editor remains the single place to manage entries, preserving saved presets and word rules.
- Shorten repeated descriptions and clarify that caption masking follows the selected style.
- Retain all existing word timing, whitelist and user-volume behavior. Update runtime regression checks for the simplified enable/whitelist rules.

## 0.10.0 - channel whitelist alpha

- Add a separate shield action on channel pages using the shared browse and toolbar hooks, following Morphe's Channel search layout. Does not require selecting Channel search or replace its controls.
- Capture the viewed channel's stable ID, show checked state for a whitelist entry, and confirm additions/removals.
- Add a searchable whitelist editor with labels, editable IDs/names, per-row removal, Save/Cancel and legacy-setting compatibility.
- Apply audio exceptions immediately, retain user mute/ducking and keep Never censor priority over Always censor.
- Add 30 channel-model checks, 24 toolbar/editor callback checks, and five immediate-volume regression checks. Native phone UI verification remains pending.

## 0.9.0 - editable word list alpha

- Show the complete active list of default and custom words and phrases in a native editor.
- Add search, per-entry Edit/Remove, Add word or phrase, Save/Cancel and confirmed Restore Defaults.
- Preserve existing additions, exclusions, literal overrides and unchanged default word families without a settings-format migration.
- Move regex and preset switches into Advanced word rules; replace the raw custom-word/exclusion field on the primary screen.
- Keep mute scheduling and caption acquisition behavior unchanged; add 35 matching/migration assertions and 19 editor callback checks. New on-device UI testing remains pending.

## 0.8.1 - public alpha

- Publish the tested v0.8 Java runtime under the name **YouTube Censor**.
- Rename the selectable patch, settings screen and bundle; retain internal preference keys for compatibility.
- Add an Android remote-source feed, installation guide, CI tests, checksums and complete corresponding-source release asset.
- Preserve the upstream Morphe v2.2.0 base and required license/NOTICE.

The v0.8 runtime obtains rich caption timing directly on Android, prefers word offsets over sentence-only captions, and uses bounded fetching with cached fresh player configuration. This release remains experimental; see TESTING.md.
