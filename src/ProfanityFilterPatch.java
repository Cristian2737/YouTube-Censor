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

    private record TrackStamp(String video, String vss, String language, boolean translated) {
        boolean automatic() { return vss.startsWith("a.") || vss.startsWith("ta."); }
    }
    private record Window(long start, long end) {}
    // Only the current video keeps the compact word lists needed for pairing.
    // Do not hold XML, URLs or captions for every item in the schedule cache.
    private record Candidate(TrackStamp stamp, ProfanitySchedule.Scan scan,
                             ProfanityAlignment.Track words, boolean web, Pattern rules) {}
    private static Candidate creator,automatic;
    private static void resetPair() {creator=null;automatic=null;}

    private record CaptionData(TrackStamp track, List<Window> windows, int matches,
                               int wordOffsets, int words, int timed, int skipped, boolean web, int recovered, ProfanityAudio.Plan plan) {}

    private ProfanityFilterPatch() {}

    private static boolean preferCached(CaptionData prior, CaptionData next) {
        if (prior == null || !sameLanguage(prior.track().language(), next.track().language())) return false;
        boolean dense = prior.wordOffsets() > 0;
        if (dense != (next.wordOffsets() > 0)) return dense;
        if (dense && prior.web() != next.web()) return prior.web();
        if (prior.wordOffsets() != next.wordOffsets()) return prior.wordOffsets() > next.wordOffsets();
        if (prior.timed() != next.timed()) return prior.timed() > next.timed();
        // A repeated preview of the same automatic track must not drop
        // previously confirmed matches while a new comparison is pending.
        if (prior.track().equals(next.track()) && prior.recovered()>0 && next.recovered()==0
                && prior.matches()-prior.recovered()==next.matches()) return true;
        return prior.matches() > 0 && next.matches() == 0;
    }

    // Only read atomic setting values from the initial renderer callback.
    // The main-thread scheduler handles exceptions and track selection.
    static boolean primeAudio() {
        return Settings.PROFANITY_FILTER.get() && Settings.PROFANITY_SHORT_ESTIMATES.get()
                && Settings.PROFANITY_WEB_TIMING.get() && !Settings.PROFANITY_TEST_AUDIO.get();
    }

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
            return new TrackStamp(video, vss, language == null ? "" : language, params.containsKey("tlang"));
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
            if (next!=null && !next.language().isEmpty() && (
                    creator!=null && !sameLanguage(creator.stamp().language(),next.language())
                    || automatic!=null && !sameLanguage(automatic.stamp().language(),next.language()))) resetPair();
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
            resetPair();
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
            boolean protectDialogue = Settings.PROFANITY_SHORT_ESTIMATES.get();
            Pattern pattern=rules();
            ProfanityAlignment.Track words = stamp.translated() || stamp.language().isEmpty() || stamp.vss().startsWith("ta.")
                    || stamp.vss().startsWith("t.") ? null : new ProfanityAlignment.Track();
            ProfanitySchedule.Scan scanned = ProfanitySchedule.scan(
                    document, pattern, muteBufferMs(), muteDurationMs(),
                    true, stamp.automatic(), protectDialogue, words);
            install(stamp,webResult,scanned,protectDialogue,words,pattern,null,null,0);
        } catch (RuntimeException error) {
            Logger.printException(() -> "Profanity caption timing failed", error);
        }
    }

    private static void pair(Candidate incoming) {
        boolean asr=incoming.stamp().automatic();
        if (asr && !incoming.scan().dense()) return;
        Candidate old=asr?automatic:creator;
        if(old!=null && old.stamp().video().equals(incoming.stamp().video())
                && sameLanguage(old.stamp().language(),incoming.stamp().language())
                && old.rules()==incoming.rules() && (old.words().size()>incoming.words().size()
                    || (old.words().size()==incoming.words().size() && old.web() && !incoming.web())))return;
        if(asr)automatic=incoming;
        else creator=incoming;
        Candidate a=automatic,c=creator;
        if(a==null || c==null || !c.words().hasTargets() || a.rules()!=c.rules()
                || !a.stamp().video().equals(c.stamp().video())
                || !sameLanguage(a.stamp().language(),c.stamp().language()))return;
        Utils.runOnBackgroundThread(()->{
            try {
                var aligned=ProfanityAlignment.reconcile(c.words(),a.words(),a.scan().windows());
                if (aligned.added()==0) return;
                var s=a.scan();
                var merged=new ProfanitySchedule.Scan(aligned.windows(),s.captionCount(),s.segmentCount(),
                        s.matchCount()+aligned.added(),s.timedTransitions(),s.words(),s.timedWords(),s.skipped(),s.anchors());
                install(a.stamp(),a.web()||c.web(),merged,Settings.PROFANITY_SHORT_ESTIMATES.get(),
                        null,a.rules(),c,a,aligned.added());
            } catch (RuntimeException error) {
                Logger.printException(()->"Caption alignment failed",error);
            }
        });
    }

    private static void install(TrackStamp stamp,boolean webResult,ProfanitySchedule.Scan scanned,
                                boolean protectDialogue,ProfanityAlignment.Track words,Pattern pattern,
                                Candidate expectedCreator,Candidate expectedAuto,int recovered) {
        List<Window> extracted = new ArrayList<>();
        List<ProfanitySchedule.Window> windows = scanned.windows();
        if (protectDialogue && scanned.dense() && stamp.automatic()
                && sameLanguage(stamp.language(), "en"))
            windows = ProfanityWordTimings.aligned(stamp.video(), windows);
        for (ProfanitySchedule.Window w : windows) {
            extracted.add(new Window(w.start(), w.end()));
        }
        extracted = Collections.unmodifiableList(extracted);
        final List<Window> compiledWindows = extracted;
        final ProfanityAudio.Plan plan = protectDialogue && !windows.isEmpty()
                ? new ProfanityAudio.Plan(windows, scanned.dense() ? scanned.anchors()
                    : new long[0], scanned.windows()) : null;
        // A repeated t=0 at every sentence, blank spans or a handful
        // of offsets in a long transcript must not block better timing.
        final int wordOffsets = scanned.dense() ? scanned.timedTransitions() : 0;
        Utils.runOnMainThreadNowOrLater(() -> {
            if (!isEnabled() || rules()!=pattern || protectDialogue!=Settings.PROFANITY_SHORT_ESTIMATES.get()) return;
            if (recovered>0 && (creator!=expectedCreator || automatic!=expectedAuto
                    || !stamp.video().equals(VideoInformation.getVideoId())))return;
            if (selectedTrack != null && stamp.video().equals(selectedTrack.video())
                    && !selectedTrack.language().isEmpty()
                    && !sameLanguage(stamp.language(), selectedTrack.language())) return;
            if (webResult && (!Settings.PROFANITY_WEB_TIMING.get()
                    || !stamp.video().equals(VideoInformation.getVideoId()))) return;
            // When YouTube happens to provide both tracks, retain the more
            // accurate automatic caption timing instead of replacing it with
            // a manual caption transcript or a zero-match preview.
            CaptionData next = new CaptionData(stamp, compiledWindows, scanned.matchCount(),
                    wordOffsets, scanned.words(), scanned.timedWords(), scanned.skipped(), webResult, recovered, plan);
            CaptionData prior = captionCache.get(stamp.video());
            // Dense full tracks supersede previews, formatting-only
            // segments and approximate native caption lines.
            boolean preferPrior = preferCached(prior, next);
            if (words!=null && words.viable() && stamp.video().equals(VideoInformation.getVideoId()))
                pair(new Candidate(stamp,scanned,words,webResult,pattern));
            if (!preferPrior) captionCache.put(stamp.video(), next);
            boolean playingVideo = stamp.video().equals(currentVideo)
                    || stamp.video().equals(VideoInformation.getVideoId());
            if (!playingVideo) return;
            schedule();
            if (Settings.PROFANITY_DIAGNOSTICS.get()) {
                CaptionData active = captionCache.get(stamp.video());
                if (active != null && !preferPrior)
                    Utils.showToastShort("Filter " + (active.web() ? "online" : "player")
                            + " · " + active.timed() + "/" + active.words() + " timed words"
                            + " · " + active.windows().size() + " mutes"
                            + " · " + active.skipped() + " uncertain matches skipped"
                            + (recovered>0 ? " · "+recovered+" from paired captions" : ""));
            }
        });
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
        if (prior != null && prior.wordOffsets() > 0 && prior.web()
                && sameLanguage(prior.track().language(), language)) return;
        String key = video + ":" + language;
        Long nextAttempt = webAttempts.get(key);
        long now = android.os.SystemClock.elapsedRealtime();
        if (nextAttempt != null && now < nextAttempt) return;
        // A single transient failure should not disable the first five minutes.
        boolean firstAttempt = nextAttempt == null;
        webAttempts.put(key, now + 300000);
        webFetchRunning = true;
        Utils.runOnBackgroundThread(() -> {
            boolean transientFailure = false;
            try {
                webCaptions.fetch(video,language,result -> storeCaption(result.document(),
                        new TrackStamp(video, result.vss(), result.language(), false), true));
            }
            catch (Exception ignored) {
                transientFailure = true;
                // Never expose a signed URL in a log message or a toast.
            }
            boolean failed = transientFailure;
            Utils.runOnMainThreadNowOrLater(() -> {
                if (video.equals(VideoInformation.getVideoId())) ProfanityAudio.finished();
                webFetchRunning = false;
                if (failed && firstAttempt)
                    webAttempts.put(key, android.os.SystemClock.elapsedRealtime() + 15000);
                if (failed && Settings.PROFANITY_DIAGNOSTICS.get() && isEnabled()
                        && video.equals(VideoInformation.getVideoId()))
                    Utils.showToastShort("Word timing unavailable. Using available player captions.");
                // Follow only the latest video, without queueing skipped videos.
                maybeFetchWordTiming();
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
        if (!isEnabled() || video == null || video.isEmpty()) {
            if (video!=null && !video.isEmpty() && !isEnabled()) ProfanityAudio.finished();
            ProfanityAudio.use(null,0);
            PlayerVolumePatch.setProfanityMuted(false);
            return;
        }
        CaptionData data = captionCache.get(video);
        boolean testing = Settings.PROFANITY_TEST_AUDIO.get();
        if (testing || (data!=null && data.windows().isEmpty() && data.wordOffsets()>0))
            ProfanityAudio.finished();
        if (!testing && (data == null || data.windows().isEmpty())) {
            ProfanityAudio.use(null,0);
            PlayerVolumePatch.setProfanityMuted(false);
            return;
        }
        long time = VideoInformation.getVideoTime();
        if (time < 0) {
            ProfanityAudio.use(testing || data==null ? null : data.plan(),0);
            PlayerVolumePatch.setProfanityMuted(false);
            return;
        }
        boolean pcm = ProfanityAudio.use(testing || data==null ? null : data.plan(),time);
        if (!PlayerVolumePatch.isAudioPlaying()) {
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
        applyUntil(inside && !pcm, (inside ? next.end() : next.start()) - time);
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
