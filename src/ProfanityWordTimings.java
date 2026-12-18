/* GPL-3.0-or-later. Optional, offline-reviewed cue boundaries. */
package app.morphe.extension.youtube.patches;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import app.morphe.extension.youtube.patches.ProfanitySchedule.Window;

/**
 * A local build may include a timing sheet. It can only adjust an exact
 * existing word window, never add matches or enable a rule. The standard
 * build has no media-specific data. No file access on the playback thread.
 */
final class ProfanityWordTimings {
    private ProfanityWordTimings() {}

    // Optional private build input. Rows are video, original start/end,
    // audio-aligned start/end. No audio, captions, URLs or account data.
    private static final String[] SHEET = {};
    private static final Map<String, Map<Window, Window>> BY_VIDEO = parse(SHEET);

    static Map<String, Map<Window, Window>> parse(String[] rows) {
        var data = new HashMap<String, Map<Window, Window>>();
        for (String row : rows) {
            String[] fields = row.split(",");
            if (fields.length != 5 || !fields[0].matches("[A-Za-z0-9_-]{11}")) continue;
            try {
                int a = Integer.parseInt(fields[1]), b = Integer.parseInt(fields[2]);
                int x = Integer.parseInt(fields[3]), y = Integer.parseInt(fields[4]);
                if (a < 0 || x < 0 || a >= b || x >= y || y - x > 1500
                        || Math.abs(x-a) > 350 || Math.abs(y-b) > 1500
                        || y <= a || b <= x) continue;
                data.computeIfAbsent(fields[0], id -> new HashMap<>())
                        .put(new Window(a, b), new Window(x, y));
            } catch (NumberFormatException ignored) {
                // Ignore the row, leaving the normal schedule in place.
            }
        }
        return data;
    }

    static List<Window> aligned(String video, List<Window> words) {
        return apply(BY_VIDEO.get(video), words);
    }

    static List<Window> apply(Map<Window, Window> corrections, List<Window> words) {
        if (corrections == null || corrections.isEmpty()) return words;
        var adjusted = new ArrayList<Window>(words.size());
        for (int i = 0; i < words.size(); i++) {
            Window w = words.get(i);
            Window next = corrections.get(w);
            if (next == null || i > 0 && next.start() <= adjusted.get(i-1).end()
                    || i+1 < words.size() && next.end() >= words.get(i+1).start()) {
                adjusted.add(w);
            } else {
                adjusted.add(next);
            }
        }
        return Collections.unmodifiableList(adjusted);
    }
}
