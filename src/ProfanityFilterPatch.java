/* GPL-3.0-or-later. Experimental caption-synchronised muting for Morphe YouTube. */
package app.morphe.extension.youtube.patches;

import android.os.Handler;
import android.os.Looper;

import androidx.annotation.Nullable;

import org.w3c.dom.Document;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.function.BiConsumer;

import app.morphe.extension.shared.Logger;
import app.morphe.extension.shared.Utils;
import app.morphe.extension.youtube.settings.Settings;

/**
 * Local caption-based profanity filter, independent of stable-caption-block injection.
 * Opt-in. Invalid, absent or late transcripts fail open rather than muting the entire video.
 */
@SuppressWarnings("unused")
public final class ProfanityFilterPatch {
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final Pattern VIDEO_ID = Pattern.compile("[A-Za-z0-9_-]{11}");
    private static final Runnable TICK = () -> {
        tickScheduled = false;
        schedule();
    };
    private static final Pattern XML_TEXT = Pattern.compile(">([^<>]+)<", Pattern.DOTALL);
    private static volatile String currentVideo = "";
    private static volatile TrackStamp selectedTrack;
    private static final ThreadLocal<TrackStamp> parsedTrack = new ThreadLocal<>();
    // Same-signature instrumentation may observe the original timing document.
    // Null in normal use: no caption export, retention, or extra network request.
    @Nullable private static volatile BiConsumer<Document, String> captionObserver;
    private static final ThreadLocal<String> observedTrackUrl = new ThreadLocal<>();
    // Multiple timedtext tracks may be fetched in parallel (for previews and
    // alternate languages). Keep a bounded per-video cache, not a single global
    // transcript which an unrelated video could overwrite.
    private static final Map<String, CaptionData> captionCache =
            Collections.synchronizedMap(new LinkedHashMap<>() {
                @Override protected boolean removeEldestEntry(
                        Map.Entry<String, CaptionData> eldest) {
                    return size() > 5;
                }
            });
    private static String cachedRulesKey;
    private static Pattern cachedRules;
    private static boolean tickScheduled;
    private static long lastPosition = -1;
    private static int repeats;
    private static final ProfanityWebCaptions webCaptions = new ProfanityWebCaptions();
    // Main-thread only. One worker and a bounded cooldown prevent request storms
    // while swiping through videos or receiving repeated playback-clock callbacks.
    private static boolean webFetchRunning;
    private static final Map<String, Long> webAttempts = new LinkedHashMap<>() {
        @Override protected boolean removeEldestEntry(Map.Entry<String, Long> eldest) {
            return size() > 8;
        }
    };

    private record TrackStamp(String video, String vss, String language) {
        boolean automatic() { return vss.startsWith("a.") || vss.startsWith("ta."); }
    }
    private record Window(long start, long end) {}
    private record CaptionData(TrackStamp track, List<Window> windows, int matches, int wordOffsets) {}

    private ProfanityFilterPatch() {}

    /** Channel exceptions use exact channel IDs or names, one per line or comma. */
    private static boolean containsChannel(String entries) {
        return ProfanityChannels.matches(entries,VideoInformation.getChannelId(),VideoInformation.getChannelName());
    }

    public static boolean isEnabled() {
        return Settings.PROFANITY_FILTER.get() && !containsChannel(Settings.PROFANITY_NEVER_CHANNELS.get());
    }

    /** Apply channel exceptions immediately while preserving user mute/ducking. */
    public static void channelRulesChanged() {
        Utils.runOnMainThreadNowOrLater(() -> {
            schedule(); maybeFetchWordTiming();
        });
    }

    private static long muteBufferMs() {
        try {
            return Math.max(0, Math.min(500,
                    Long.parseLong(Settings.PROFANITY_MUTE_BUFFER.get().strip())));
        } catch (RuntimeException ignored) {
            return 150;
        }
    }

    private static long muteDurationMs() {
        try {
            return Math.max(100, Math.min(5000,
                    Long.parseLong(Settings.PROFANITY_MUTE_DURATION.get().strip())));
        } catch (RuntimeException ignored) {
            return 1500;
        }
    }

    private static synchronized Pattern rules() {
        String key = Settings.PROFANITY_DEFAULT_WORDS.get() + "|"
                + Settings.PROFANITY_REVERENT_PHRASES.get() + "|"
                + Settings.PROFANITY_CUSTOM_WORDS.get() + "|"
                + Settings.PROFANITY_CUSTOM_REGEX.get() + "|"
                + Settings.PROFANITY_WORD_BOUNDARY.get();
        if (cachedRules == null || !key.equals(cachedRulesKey)) {
            cachedRulesKey = key;
            cachedRules = ProfanityRules.compile(Settings.PROFANITY_DEFAULT_WORDS.get(),
                    Settings.PROFANITY_REVERENT_PHRASES.get(), Settings.PROFANITY_CUSTOM_WORDS.get(),
                    Settings.PROFANITY_CUSTOM_REGEX.get(), Settings.PROFANITY_WORD_BOUNDARY.get());
        }
        return cachedRules;
    }

    @Nullable
    private static TrackStamp stamp(@Nullable Object candidate) {
        if (!(candidate instanceof AutoTranslateCaptionsPatch.CaptionTrackInterface track)) return null;
        try {
            Map<String,String> params = AutoTranslateCaptionsPatch.captionParameters(track.patch_getUrl());
            if (params == null) return null;
            String video = params.get("v"), vss = track.patch_getVssId();
            if (video == null || !VIDEO_ID.matcher(video).matches() || vss == null
                    || vss.isEmpty()) return null;
            String language = track.patch_getLanguageCode();
            return new TrackStamp(video, vss, language == null ? "" : language);
        } catch (RuntimeException | LinkageError error) {
            Logger.printException(() -> "Profanity caption metadata not available", error);
            return null;
        }
    }

    /** Called from preferred-caption native selection hooks. */
    public static void onCaptionSelected(@Nullable Object candidate) {
        if (!isEnabled()) return;
        TrackStamp next = stamp(candidate);
        Utils.runOnMainThreadNowOrLater(() -> {
            if (next != null && next.equals(selectedTrack)) return;
            selectedTrack = next;
            if (next != null && !next.language().isEmpty()) {
                CaptionData existing = captionCache.get(next.video());
                if (existing != null && !sameLanguage(existing.track().language(), next.language()))
                    captionCache.remove(next.video());
            }
            // Native selection and caption parse callbacks can arrive in either order.
            // The schedule is looked up by player video ID, not by caption-track equality.
            schedule();
            maybeFetchWordTiming();
        });
    }

    /** Called by the source video ID hook. */
    public static void onVideoId(@Nullable String id) {
        Utils.runOnMainThreadNowOrLater(() -> {
            String video = id == null ? "" : id;
            if (video.equals(currentVideo)) return;
            currentVideo = video;
            if (selectedTrack != null && !video.equals(selectedTrack.video())) selectedTrack = null;
            schedule();
            maybeFetchWordTiming();
        });
    }

    /** Capture the current parser thread's request before reading its caption bytes. */
    public static void setParsedTrack(@Nullable Object candidate) {
        parsedTrack.remove();
        observedTrackUrl.remove();
        if (isEnabled()) {
            TrackStamp stamp = stamp(candidate);
            if (stamp != null) parsedTrack.set(stamp);
            if (stamp != null && captionObserver != null
                    && candidate instanceof AutoTranslateCaptionsPatch.CaptionTrackInterface track) {
                observedTrackUrl.set(track.patch_getUrl());
            }
        }
    }

    /** Invoked after safe XML parsing, before optional subtitle-text edits. */
    public static void captureCaptionDocument(@Nullable Document document) {
        TrackStamp stamp = parsedTrack.get();
        parsedTrack.remove();
        String sourceUrl = observedTrackUrl.get();
        observedTrackUrl.remove();
        if (!isEnabled() || stamp == null || document == null) return;
        BiConsumer<Document, String> observer = captionObserver;
        if (observer != null) {
            try { observer.accept(document, sourceUrl); }
            catch (RuntimeException error) {
                Logger.printException(() -> "Caption timing observer failed", error);
            }
        }
        storeCaption(document, stamp, false);
    }

    private static void storeCaption(Document document, TrackStamp stamp, boolean webResult) {
        try {
            ProfanitySchedule.Scan scanned = ProfanitySchedule.scan(
                    document, rules(), muteBufferMs(), muteDurationMs(),
                    Settings.PROFANITY_SHORT_ESTIMATES.get(), stamp.automatic());
            List<Window> extracted = new ArrayList<>();
            for (ProfanitySchedule.Window w : scanned.windows()) {
                extracted.add(new Window(w.start(), w.end()));
            }
            extracted = Collections.unmodifiableList(extracted);
            final List<Window> compiledWindows = extracted;
            // A repeated t=0 at every sentence, blank spans or a handful
            // of offsets in a long transcript must not block better timing.
            final int wordOffsets = scanned.timedTransitions() < Math.max(1, scanned.captionCount() / 8)
                    ? 0 : scanned.timedTransitions();
            Utils.runOnMainThreadNowOrLater(() -> {
                if (!isEnabled()) return;
                if (selectedTrack != null && stamp.video().equals(selectedTrack.video())
                        && !selectedTrack.language().isEmpty()
                        && !sameLanguage(stamp.language(), selectedTrack.language())) return;
                if (webResult && (!Settings.PROFANITY_WEB_TIMING.get()
                        || !stamp.video().equals(VideoInformation.getVideoId()))) return;
                // When YouTube happens to provide both tracks, retain the more
                // accurate automatic caption timing instead of replacing it with
                // a manual caption transcript or a zero-match preview.
                CaptionData next = new CaptionData(stamp, compiledWindows, scanned.matchCount(),
                        wordOffsets);
                CaptionData prior = captionCache.get(stamp.video());
                boolean preferPrior = prior != null && (
                        prior.wordOffsets() > next.wordOffsets()
                        || prior.wordOffsets() == next.wordOffsets() && (
                            prior.track().automatic() && !next.track().automatic()
                            || prior.matches() > 0 && next.matches() == 0));
                if (!preferPrior) captionCache.put(stamp.video(), next);
                boolean playingVideo = stamp.video().equals(currentVideo)
                        || stamp.video().equals(VideoInformation.getVideoId());
                if (!playingVideo) return;
                schedule();
                if (Settings.PROFANITY_DIAGNOSTICS.get()) {
                    CaptionData active = captionCache.get(stamp.video());
                    Utils.showToastShort("Filter: " + (active == null ? 0 : active.matches())
                            + " matches / " + (active == null ? 0 : active.windows().size())
                            + " windows; scanned " + scanned.captionCount()
                            + " captions, " + scanned.segmentCount() + " segments");
                }
            });
        } catch (RuntimeException error) {
            Logger.printException(() -> "Profanity caption timing failed", error);
        }
    }

    private static boolean sameLanguage(String first, String second) {
        int a = first.indexOf('-'), b = second.indexOf('-');
        int length = a < 0 ? first.length() : a;
        return length == (b < 0 ? second.length() : b)
                && first.regionMatches(true, 0, second, 0, length);
    }

    /** Acquisition works with CC hidden; all network requests originate on Android. */
    private static void maybeFetchWordTiming() {
        if (webFetchRunning || !isEnabled() || !Settings.PROFANITY_WEB_TIMING.get()) return;
        String video = VideoInformation.getVideoId();
        if (video == null || !VIDEO_ID.matcher(video).matches()) return;
        String language = selectedTrack != null && video.equals(selectedTrack.video())
                ? selectedTrack.language() : java.util.Locale.getDefault().getLanguage();
        CaptionData prior = captionCache.get(video);
        if (prior != null && prior.wordOffsets() > 0
                && sameLanguage(prior.track().language(), language)) return;
        String key = video + ":" + language;
        Long attempted = webAttempts.get(key);
        long now = android.os.SystemClock.elapsedRealtime();
        if (attempted != null && now - attempted < 300000) return;
        webAttempts.put(key, now);
        webFetchRunning = true;
        Utils.runOnBackgroundThread(() -> {
            try {
                ProfanityWebCaptions.Result result = webCaptions.fetch(video, language);
                if (result != null) storeCaption(result.document(),
                        new TrackStamp(video, result.vss(), result.language()), true);
            }
            catch (Exception ignored) {
                // Network errors can include signed URLs. Never put those in logs.
            }
            Utils.runOnMainThreadNowOrLater(() -> {
                webFetchRunning = false;
                // Follow only the latest video, without queueing skipped videos.
                if (!video.equals(VideoInformation.getVideoId())) maybeFetchWordTiming();
            });
        });
    }

    /**
     * Replacement rendering for the native YouTube subtitle XML.
     * Android's native caption renderer has no general blur span hook;
     * the "blocks" option obscures letters without pretending to be a true blur.
     */
    private static String captionReplacement(String text, Pattern pattern, String style) {
        Matcher matcher = pattern.matcher(text);
        StringBuilder out = new StringBuilder(text.length());
        int from = 0;
        while (matcher.find()) {
            if (matcher.start() == matcher.end()) continue;
            out.append(text, from, matcher.start());
            String word = matcher.group();
            switch (style) {
                case "brackets" -> out.append("[censored]");
                case "hide" -> { /* remove only matched text */ }
                case "blocks" -> {
                    for (int i = 0; i < word.length(); i++) out.append('█');
                }
                default -> {
                    for (int i = 0; i < word.length(); i++) out.append('*');
                }
            }
            from = matcher.end();
        }
        out.append(text, from, text.length());
        return out.toString();
    }

    /** Reuse existing XML validation, avoid editing markup/attributes. */
    public static byte[] censorCaptionBytes(byte[] original) {
        if (!isEnabled() || !Settings.PROFANITY_CENSOR_CAPTIONS.get() || original == null) return original;
        String xml = new String(original, StandardCharsets.UTF_8);
        Pattern pattern = rules();
        Matcher matcher = XML_TEXT.matcher(xml);
        StringBuilder out = null;
        int from = 0;
        while (matcher.find()) {
            String before = matcher.group(1);
            String after = captionReplacement(
                    before, pattern, Settings.PROFANITY_CENSOR_STYLE.get());
            if (before.equals(after)) continue;
            if (out == null) out = new StringBuilder(xml.length() + 64);
            out.append(xml, from, matcher.start(1)).append(after);
            from = matcher.end(1);
        }
        if (out == null) return original;
        return out.append(xml, from, xml.length()).toString().getBytes(StandardCharsets.UTF_8);
    }

    /** Player notifications cover seeks, speed changes and playback resuming. */
    public static void videoTimeChanged(long timeMs) {
        Utils.runOnMainThreadNowOrLater(() -> {
            schedule();
            maybeFetchWordTiming();
        });
    }

    // Only the main thread owns the pending timer. A wakeup is an invitation
    // to re-read the player, never permission to toggle volume from wall time.
    private static void schedule() {
        if (tickScheduled) {
            MAIN.removeCallbacks(TICK);
            tickScheduled = false;
        }
        String video = VideoInformation.getVideoId();
        if (!isEnabled() || video == null || video.isEmpty() || !PlayerVolumePatch.isAudioPlaying()) {
            PlayerVolumePatch.setProfanityMuted(false);
            return;
        }
        CaptionData data = captionCache.get(video);
        boolean testing = Settings.PROFANITY_TEST_AUDIO.get();
        if (!testing && (data == null || data.windows().isEmpty())) {
            PlayerVolumePatch.setProfanityMuted(false);
            return;
        }
        long time = VideoInformation.getVideoTime();
        if (time < 0) {
            PlayerVolumePatch.setProfanityMuted(false);
            return;
        }
        repeats = time == lastPosition ? Math.min(8, repeats + 1) : 0;
        lastPosition = time;
        if (testing && time < 5000) {
            applyUntil(true, 5000 - time);
            return;
        }
        List<Window> windows = data == null ? Collections.emptyList() : data.windows();
        // First interval whose exclusive end has not yet passed.
        int low = 0, high = windows.size();
        while (low < high) {
            int mid = (low + high) >>> 1;
            if (windows.get(mid).end() <= time) low = mid + 1;
            else high = mid;
        }
        if (low == windows.size()) {
            PlayerVolumePatch.setProfanityMuted(false);
            return;
        }
        Window next = windows.get(low);
        boolean inside = time >= next.start();
        applyUntil(inside, (inside ? next.end() : next.start()) - time);
    }

    private static void applyUntil(boolean mute, long remainingMs) {
        PlayerVolumePatch.setProfanityMuted(mute);
        float speed = VideoInformation.getPlaybackSpeed();
        if (!(speed > 0 && speed <= 16)) speed = 1;
        long wallMs = (long) (remainingMs / (double) speed);
        // Check periodically to notice speed/track changes. Tighten the
        // interval near an edge; avoid a busy loop on a stalled player.
        long delay = wallMs > 32 ? Math.min(mute ? 32 : 250, wallMs - 16)
                : Math.max(4, Math.min(12, wallMs));
        if (repeats >= 3) delay = Math.max(delay, 32);
        tickScheduled = MAIN.postDelayed(TICK, delay);
    }
}
