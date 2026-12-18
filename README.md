# YouTube Censor

Mute profanity in the Android YouTube app using caption word timing. Runs on your phone, works with automatic and creator captions, and lets you customize words, regular expressions, caption masking, and channel exceptions.

**0.14.0 · paired captions.** Where YouTube has both creator and automatic captions in the same language, the filter checks the creator’s wording against individual word times. On compatible players it also uses the audio stream’s timestamps to compensate for early or late captions. The Manager feed supplies published versions. Local imports need a fresh bundle for each update.

## Install a local bundle on Android

1. Copy one .mpp file to the phone. In Morphe Manager open **Sources → + → Local** and select it. Use that source for YouTube so that duplicate versions of the same patch are not mixed.
2. Use a clean, supported YouTube APK and keep your existing package name, signing key and desired patch selection. Include **YouTube Censor**. The compatibility check uses YouTube 21.30.216.
3. Build and install through Manager. In YouTube open **Settings → Morphe → Player → YouTube Censor → Mute timing**. Enable **Fetch word timing on this device** and **Protect surrounding dialogue**. Leave the five-second audio test off. Restart after changing timing settings.

## How timing works

The automatic track starts working first. If a creator track is available, a background comparison uses matching phrases to locate the corresponding words. For example, if the speaker says “damn” and the automatic caption says “dam”, the patch looks for two matching words on each side, a single plausible substitution and a distinct time slot. It uses the automatic word’s time. The creator line’s entire duration is never used as a replacement for that slot.

The comparison can recover a missed word. It cannot correct an inaccurate word boundary when both captions are wrong. If only automatic captions are available, the same audio timing as in 0.13.3 applies. With diagnostics enabled, a count of mutes from paired captions appears when the comparison adds matches.

On a cold launch the first audio packet can wait for caption timing for up to five seconds. The player retries the untouched packet when timing arrives or the deadline expires. Later videos in the same process do not wait. On slow connections a word can still play before its timing arrives.

With **Protect surrounding dialogue** enabled, the player matches each output buffer to its input presentation time. When the same mono or stereo 16-bit PCM buffer reaches the Android audio output, the filter zeros just the matching samples in a temporary copy. If the player converts the buffer, transcodes the audio or lacks these hooks, playback falls back to the video clock and player volume.

On dense automatic captions the filter compares many word starts with changes in sound level. It needs at least 36 timestamps before it can estimate a shift. Both edges move together. It never applies a different shift halfway through a word. Individual caption errors, early playback before captions load, seeking and overlapping voices can still cause audible misses. A single mute affects every speaker in that instant.

## What changes in dialogue mode

The patch uses individual word timestamps, with no automatic extra lead or tail. A match that only has a position within a sentence stays audible. The caption text can still be masked. Open **Advanced settings → Show filter diagnostics** to check how many words have usable timestamps and how many matches were skipped.

Turn off **Protect surrounding dialogue** to allow approximate timing with padding. The older **Short mutes for sentence-only captions** switch shares this setting, so explicitly check it after updating. The fallback timing controls apply when protection is off.

Automatic captions can be early, late or missing. Muting a mixed soundtrack affects everyone speaking during the same instant. The general bundle uses no recording-specific timing data. The optional private build can refine an existing match from an offline timing sheet only if its video and source boundaries agree. See [Testing](TESTING.md).

### Updating an existing patched YouTube app

Save your patch selection/options and **back up your Manager signing key before changing anything**. Repatch a clean original APK with the desired patches from this bundle. To update the installed app in place and retain its data, use the same package name and signing key as the existing installation. Android rejects an update signed with a different key. This repository has no access to your key. See [Manager backups and keystore](https://github.com/MorpheApp/morphe-manager/blob/main/docs/backup-and-keystore.md).

## Editing the censored word list

Open **Settings > Morphe > Player > YouTube Censor > Censored words and phrases**. The list shows active defaults together with your existing custom words; previously excluded defaults remain excluded.

- Search to find an entry. Tap **Edit** to change it or **Remove** to stop censoring it.
- Tap **Add word or phrase** for a new entry. Type ordinary text; regex punctuation is treated literally.
- **Save** commits the list; **Cancel** discards the whole draft. Restart YouTube after saving so already-loaded caption schedules use your changes.
- **Restore defaults** stages the full common-word and irreverent-expression presets. It takes effect only when you Save. Regex and channel settings are retained.

Unchanged built-in entries retain their existing related-word matching, identified in the editor. Newly added words and phrases are literal entries. YouTube's `[ __ ]` caption markers are always filtered, even with an empty word list. Optional regex rules are separate under **Advanced settings**; they can still match words you removed from the ordinary list.

## Whitelisting channels

On a channel page, tap the **shield +** button beside the toolbar search actions, then **Whitelist**. It uses the channel you are viewing, even if a different channel's video is playing. An optional label helps identify the entry in settings; new channel-page entries use a stable channel ID. A **checked shield** means the channel is whitelisted; tap it to remove that exception. Channel search remains available and is not required for this button to work.

Open **Settings > Morphe > Player > YouTube Censor > Whitelisted channels** to search, add, edit or remove entries. You can change a readable label without changing its channel ID. **Save** applies the draft; **Cancel** discards it. Manual additions accept a channel ID, a YouTube `/channel/…` URL, or an exact display name. `@handles` are not resolved. Older name-based exceptions remain supported.

Whitelist changes immediately refresh the censor's audio-mute decision. The main Enable switch controls all other channels; the obsolete Always censor override has been removed. They preserve your own mute and volume settings. Already-rendered masked caption text may require reopening the video to refresh. Labels are stored locally; adding a channel does not make a new network request.

## Features

- Full editable word list, default matching families, optional advanced regex rules and word boundaries.
- Individual word timing by default. An optional fallback estimates positions within a sentence.
- Optional caption masking: asterisks, replacement text, hidden words or blocks.
- Channel-page whitelist button and editable channel list; stable IDs with readable labels. The main Enable switch controls all non-whitelisted channels.
- Word timing fetched directly on Android, including when on-screen captions are hidden. No desktop export, companion server, AI model, subscription or paid API.

## Limits and privacy

Captions must contain usable timing and text. Missing, inaccurate, already-redacted or inaccessible captions can cause missed words or imperfect timing. Videos without usable captions cannot be filtered. The patch measures changes in audio level. It cannot identify a spoken word by sound, separate simultaneous speakers or guarantee a child-safe video. Ads, live streams and Shorts are not validated by the current release.

The patch requests public video/player configuration and caption data **directly from YouTube**. It adds no analytics or third-party relay. YouTube still receives those requests, and other selected patches retain their own behavior. Diagnostics are optional. See [PRIVACY.md](PRIVACY.md).

## Source, testing and support

- [Release downloads and checksums](https://github.com/Cristian2737/YouTube-Censor/releases)
- [Build from source](BUILDING.md) - [Testing evidence and limitations](TESTING.md) - [Changelog](CHANGELOG.md)
- [Report a problem](https://github.com/Cristian2737/YouTube-Censor/issues): include Android/YouTube/Manager versions, video link, timestamp, caption language, settings and what happened. Do not post cookies, account tokens, signing keys or full device logs.

Independent project maintained by Cristian2737, derived from [Morphe patches v2.2.0](https://github.com/MorpheApp/morphe-patches/tree/44031c561ea048c8f196877f30a49c13bfd6afb6). Not an official Morphe, YouTube or ContentAngel release. ContentAngel was a behavior/timing reference; no ContentAngel extension code is included. Licensed under [GPLv3](LICENSE) with the preserved [Morphe NOTICE](NOTICE). No affiliation or trademark rights are claimed.
