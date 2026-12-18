/*
 * GPL-3.0-or-later. Independent caption time-window planner for Morphe YouTube.
 * The planner only processes local timedtext XML and never accesses the network.
 */
package app.morphe.extension.youtube.patches;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class ProfanitySchedule {
    private static final int MAX_CAPTIONS = 30000;
    private static final int MAX_SEGMENTS = 100000;
    private static final int MAX_TEXT_CHARS = 500000;
    private static final int MAX_MATCHES = 20000;
    private static final long MAX_PHRASE_GAP_MS = 3000;
    // Speaker arrows, quotation marks and punctuation are not separate words.
    private static final Pattern CAPTION_WORD = Pattern.compile(
            "\\[[\\s\\p{Z}]*_+[\\s\\p{Z}]*\\]|[\\p{L}\\p{N}_][^\\s\\p{Z}]*");

    private static final Pattern SOUND = Pattern.compile(
            "(?iu)\\s*\\[\\s*(?:snorts?|laughs?|laughter|applause|music|sighs?|gasps?|breathes?|chuckles?|coughs?|cheering|clears throat)\\s*\\]\\s*");

    record Window(long start, long end) {}
    record Scan(List<Window> windows, int captionCount, int segmentCount, int matchCount, int timedTransitions,
                int words, int timedWords, int skipped, long[] anchors) {
        Scan(List<Window> w, int c, int s, int m, int t, int n, int a, int k) {
            this(w,c,s,m,t,n,a,k,new long[0]);
        }
        boolean dense() {
            return timedTransitions > 0 && words > 0 && 5L * timedWords >= 4L * words;
        }
    }
    record Piece(int charStart, int charEnd, long timeStart, long timeEnd,
                         boolean approximate, boolean anchoredWord) {}

    private ProfanitySchedule() {}

    private static long numeric(Element e, String key, long fallback) {
        String value = e.getAttribute(key);
        if (value.isEmpty()) return fallback;
        try { return Long.parseLong(value); }
        catch (NumberFormatException ignored) { return fallback; }
    }

    private static void append(StringBuilder text, List<Piece> pieces, String part,
                               long begin, long end, boolean approximate, boolean anchored) {
        if (part == null || part.isEmpty()) return;
        int from = text.length();
        text.append(part);
        pieces.add(new Piece(from, text.length(), begin, end, approximate, anchored && singleWord(part)));
    }

    private static int words(String text) {
        int count = 0;
        Matcher tokens = CAPTION_WORD.matcher(text);
        while (tokens.find()) count++;
        return count;
    }

    private static boolean singleWord(String text) {
        Matcher tokens = CAPTION_WORD.matcher(text);
        return tokens.find() && !tokens.find();
    }

    // Test only the unmatched prefix or suffix. Whitespace, quotes and
    // punctuation in a timestamped word cost no speech time. A deliberately
    // partial match inside a word still uses character interpolation.
    static boolean decoration(CharSequence text, int begin, int end) {
        for (int i = begin; i < end;) {
            int c = Character.codePointAt(text, i);
            if (Character.isLetterOrDigit(c) || c == '_') return false;
            i += Character.charCount(c);
        }
        return true;
    }

    private static long nextLineAfter(long[] starts, long time, long fallback) {
        int low = 0, high = starts.length;
        while (low < high) {
            int mid = (low + high) >>> 1;
            if (starts[mid] <= time) low = mid + 1;
            else high = mid;
        }
        return low < starts.length ? Math.min(fallback, starts[low]) : fallback;
    }

    private static long characterTime(Piece p, int character) {
        double fraction = (double)(character - p.charStart()) / Math.max(1, p.charEnd() - p.charStart());
        return p.timeStart() + Math.round((p.timeEnd() - p.timeStart()) * fraction);
    }

    private static List<Element> segments(Element caption) {
        List<Element> result = new ArrayList<>();
        for (Node n = caption.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (n instanceof Element e && "s".equals(e.getTagName())) result.add(e);
        }
        return result;
    }

    private static Piece locate(List<Piece> pieces, int character) {
        int low = 0, high = pieces.size() - 1;
        while (low <= high) {
            int mid = (low + high) >>> 1;
            Piece item = pieces.get(mid);
            if (character < item.charStart()) high = mid - 1;
            else if (character >= item.charEnd()) low = mid + 1;
            else return item;
        }
        return null;
    }

    /** Estimate the speech location inside an entire subtitle line if word times are absent. */
    private static long approximateStart(Piece p, int character, boolean shortEstimates) {
        if (!p.approximate() || shortEstimates || p.anchoredWord()) return characterTime(p, character);
        long span = Math.max(1, p.timeEnd() - p.timeStart());
        double ratio = (double) (character - p.charStart()) /
                Math.max(1, p.charEnd() - p.charStart());
        long estimate = p.timeStart() + Math.round(span * ratio);
        long margin = Math.max(600, Math.round(span * 0.35));
        return Math.max(Math.max(0, p.timeStart() - 500), estimate - margin);
    }

    private static long approximateEnd(Piece p, int character, boolean shortEstimates) {
        if (!p.approximate() || shortEstimates || p.anchoredWord()) return characterTime(p, character);
        long span = Math.max(1, p.timeEnd() - p.timeStart());
        double ratio = (double) (character - p.charStart()) /
                Math.max(1, p.charEnd() - p.charStart());
        long estimate = p.timeStart() + Math.round(span * ratio);
        long margin = Math.max(600, Math.round(span * 0.35));
        return Math.min(p.timeEnd(), estimate + margin);
    }

    /** Output is strictly sorted, with overlapping or adjacent windows merged. */
    static Scan scan(Document document, Pattern words, long beforeMs, long fallbackDurationMs) {
        return scan(document, words, beforeMs, fallbackDurationMs, false);
    }

    /** Short estimates interpolate within a sentence without broad safety margins.
     * They are not measured speech boundaries and may miss misaligned speech. */
    static Scan scan(Document document, Pattern words, long beforeMs, long fallbackDurationMs,
                     boolean shortEstimates) {
        return scan(document, words, beforeMs, fallbackDurationMs, shortEstimates, false);
    }

    static Scan scan(Document document, Pattern words, long beforeMs, long fallbackDurationMs,
                     boolean shortEstimates, boolean automatic) {
        return scan(document, words, beforeMs, fallbackDurationMs, shortEstimates, automatic, false);
    }

    /** In dialogue mode only use individually delimited words. A missing
     * timestamp is not evidence that a whole sentence should be silenced. */
    static Scan scan(Document document, Pattern words, long beforeMs, long fallbackDurationMs,
                     boolean shortEstimates, boolean automatic, boolean dialogue) {
        return scan(document,words,beforeMs,fallbackDurationMs,shortEstimates,automatic,dialogue,null);
    }

    static Scan scan(Document document, Pattern words, long beforeMs, long fallbackDurationMs,
                     boolean shortEstimates, boolean automatic, boolean dialogue, ProfanityAlignment.Track track) {
        if (dialogue) {
            beforeMs = 0;
            fallbackDurationMs = 1500;
        }
        if (document == null || words == null) {
            return new Scan(Collections.emptyList(), 0, 0, 0, 0, 0, 0, 0);
        }
        beforeMs = Math.max(0, Math.min(500, beforeMs));
        fallbackDurationMs = Math.max(100, Math.min(5000, fallbackDurationMs));

        NodeList captions = document.getElementsByTagName("p");
        if (captions.getLength() > MAX_CAPTIONS) {
            return new Scan(Collections.emptyList(), 0, 0, 0, 0, 0, 0, 0);
        }
        // Rolling captions remain visible after the next line starts. Their
        // display duration must not be treated as the last word's speech duration.
        ArrayList<Long> starts = new ArrayList<>();
        for (int k = 0; k < captions.getLength(); k++) {
            if (!(captions.item(k) instanceof Element p) || p.getTextContent().isBlank()) continue;
            long t = numeric(p, "t", -1), d = numeric(p, "d", -1);
            if (t >= 0 && d > 0 && d <= 600000 && t <= Long.MAX_VALUE - d) starts.add(t);
        }
        long[] lineStarts = starts.stream().mapToLong(Long::longValue).sorted().distinct().toArray();
        StringBuilder fullText = new StringBuilder();
        ArrayList<Piece> pieces = new ArrayList<>();
        int parsedCaptions = 0, parsedSegments = 0, timedTransitions = 0;
        long previousEnd = -1;
        for (int k = 0; k < captions.getLength(); k++) {
            if (!(captions.item(k) instanceof Element paragraph)) continue;
            long start = numeric(paragraph, "t", -1), duration = numeric(paragraph, "d", -1);
            if (start < 0 || duration <= 0 || duration > 600000
                    || start > Long.MAX_VALUE - duration) continue;
            long end = start + duration;
            List<Element> children = segments(paragraph);
            if (children.size() + parsedSegments > MAX_SEGMENTS) break;
            if (previousEnd >= 0 && fullText.length() > 0) fullText.append(' ');
            previousEnd = end;
            parsedCaptions++;
            parsedSegments += children.size();

            boolean timedChildren = children.stream().anyMatch(e -> e.hasAttribute("t"));
            if (children.isEmpty() || !timedChildren) {
                String text = paragraph.getTextContent();
                long limit = singleWord(text) ? start + Math.min(duration, fallbackDurationMs) : end;
                append(fullText, pieces, text,
                        start, nextLineAfter(lineStarts, start, limit), true, true);
            } else {
                // Coalesce formatting fragments with missing, equal or out-of-order
                // offsets. Split only at the next strictly later spoken anchor.
                StringBuilder group = new StringBuilder();
                long offset = 0;
                boolean haveSpeech = false;
                for (Element segment : children) {
                    String part = segment.getTextContent();
                    long next = numeric(segment, "t", -1);
                    if (next >= duration) continue;
                    boolean speech = !part.isBlank();
                    if (speech && next > offset) {
                        if (haveSpeech) {
                            append(fullText, pieces, group.toString(), start + offset,
                                    start + next, false, true);
                            timedTransitions++;
                            group.setLength(0);
                        }
                        offset = next;
                    }
                    group.append(part);
                    haveSpeech |= speech;
                }
                long wordStart = start + offset;
                long stop = nextLineAfter(lineStarts, wordStart,
                        wordStart + Math.min(end - wordStart, fallbackDurationMs));
                append(fullText, pieces, group.toString(), wordStart, stop, true, true);
            }
            if (fullText.length() > MAX_TEXT_CHARS) {
                return new Scan(Collections.emptyList(), parsedCaptions, parsedSegments, 0, 0, 0, 0, 0);
            }
        }

        int totalWords = 0, timedWords = 0, skipped = 0;
        for (Piece p : pieces) {
            int size = p.anchoredWord() ? 1 : words(fullText.substring(p.charStart(), p.charEnd()));
            totalWords += size;
            if (p.anchoredWord()) timedWords++;
        }

        if (track!=null) track.read(fullText,pieces);
        ArrayList<Window> found = new ArrayList<>();
        Matcher match = words.matcher(fullText);
        int matchCount = 0;
        while (match.find() && matchCount < MAX_MATCHES) {
            if (match.start() == match.end()) continue;
            if (track!=null && !automatic) track.target(fullText,match.start(),match.end());
            Piece first = locate(pieces, match.start());
            Piece last = locate(pieces, match.end() - 1);
            if (first == null || last == null
                    || last.timeStart() < first.timeStart()
                    || last.timeStart() - first.timeEnd() > MAX_PHRASE_GAP_MS) continue;
            boolean wholeStart = first.anchoredWord()
                    && decoration(fullText, first.charStart(), match.start());
            boolean wholeEnd = last.anchoredWord()
                    && decoration(fullText, match.end(), last.charEnd());
            if (dialogue) {
                // Reject an estimated line, partial match or a regex spanning
                // unanchored speech. Consecutive matches stay separate whenever
                // there is any intervening clean speech.
                boolean bounded = wholeStart && wholeEnd;
                if (bounded && first != last) {
                    int index = Collections.binarySearch(pieces, first, Comparator.comparingInt(Piece::charStart));
                    for (; index < pieces.size() && pieces.get(index).charStart() <= last.charStart(); index++) {
                        Piece p = pieces.get(index);
                        if (!p.anchoredWord() && !decoration(fullText,p.charStart(),p.charEnd())) {
                            bounded = false;
                            break;
                        }
                    }
                }
                if (!bounded || last.timeEnd() <= first.timeStart()) {
                    skipped++;
                    matchCount++;
                    continue;
                }
            }
            long start = wholeStart ? first.timeStart()
                    : approximateStart(first, match.start(), shortEstimates);
            long to = wholeEnd ? last.timeEnd() : approximateEnd(last, match.end(), shortEstimates);
            // A nonverbal cue can interrupt the timestamp of an extremely
            // short last word. Borrow only from a known sound annotation,
            // never from another spoken word or a redaction placeholder.
            if (dialogue && automatic && wholeEnd && to-last.timeStart()<70) {
                Piece sound = locate(pieces,last.charEnd());
                if (sound!=null && sound.timeStart()==to && sound.timeEnd()>to
                        && SOUND.matcher(fullText).region(sound.charStart(),sound.charEnd()).matches()) {
                    to=Math.min(sound.timeEnd(),last.timeStart()+90);
                }
            }
            // A single global offset cannot correct both early and late
            // automatic captions. Allow one 40 ms ASR step before the normal
            // lead, plus a short tail that tapers to zero across long gaps.
            // A zero buffer disables both guards. Never expand a partial
            // regex, sentence estimate or manual caption this way.
            long guard = automatic && wholeStart && wholeEnd ? Math.min(80, beforeMs / 2) : 0;
            long from = Math.max(0, start - Math.min(500, beforeMs + Math.min(40, guard)));
            long tail = Math.min(guard, Math.max(0, (560 - (to - last.timeStart())) / 2));
            if (tail > 0 && to <= Long.MAX_VALUE - tail) {
                Piece following = locate(pieces, last.charEnd());
                if (following != null && following.timeStart() == to)
                    tail = Math.min(tail, (following.timeEnd() - to) / 2);
                to += tail;
            }
            if (to <= from) to = from + 100;
            if (to - from > 15000) to = from + 15000;
            found.add(new Window(from, to));
            matchCount++;
        }
        if (found.isEmpty()) {
            return new Scan(Collections.emptyList(), parsedCaptions, parsedSegments, matchCount, timedTransitions, totalWords, timedWords, skipped);
        }
        found.sort(Comparator.comparingLong(Window::start));
        ArrayList<Window> merged = new ArrayList<>();
        Window previous = found.get(0);
        for (int j = 1; j < found.size(); j++) {
            Window current = found.get(j);
            if (current.start() <= previous.end()) {
                previous = new Window(previous.start(),
                        Math.max(previous.end(), current.end()));
            } else {
                merged.add(previous);
                previous = current;
            }
        }
        merged.add(previous);
        long[] anchors=dialogue && automatic ? pieces.stream().filter(Piece::anchoredWord)
                .mapToLong(Piece::timeStart).sorted().distinct().toArray() : new long[0];
        return new Scan(Collections.unmodifiableList(merged),
                parsedCaptions, parsedSegments, matchCount, timedTransitions, totalWords, timedWords, skipped, anchors);
    }
}
