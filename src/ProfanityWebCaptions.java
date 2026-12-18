/* GPL-3.0-or-later. Android-local YouTube caption acquisition; no external service. */
package app.morphe.extension.youtube.patches;

import org.json.JSONArray;
import org.json.JSONObject;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Fetches public, individual word offsets without loading player JavaScript.
 * Only an anonymous visitor value from this request's public watch page is
 * used. No browser profile, account token, or external service is needed.
 */
final class ProfanityWebCaptions {
    static final String ORIGIN = "https://www.youtube.com";
    private static final String UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) "
            + "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36";
    private static final Pattern VISITOR = Pattern.compile(
            "\"VISITOR_DATA\"\\s*:\\s*(\"(?:\\\\.|[^\"\\\\]){1,4096}\")");
    private static final String CAPTION_CLIENT = "VISIONOS";
    private static final String CLIENT_VERSION = "1.02";
    private static final int MAX_BYTES = 4 * 1024 * 1024;

    record Result(Document document, String language, String vss, int wordOffsets) {}
    interface Transport {
        byte[] request(String url, String body) throws Exception;
    }

    private final Transport transport;

    ProfanityWebCaptions() { this(ProfanityWebCaptions::request); }
    ProfanityWebCaptions(Transport transport) { this.transport = transport; }

    private static String visitorFrom(String page) throws Exception {
        Matcher match = VISITOR.matcher(page);
        if (!match.find()) throw new IOException("No anonymous caption session");
        String id = new JSONArray("[" + match.group(1) + "]").getString(0);
        if (!id.matches("[a-zA-Z0-9%_.=+/~-]{1,4096}"))
            throw new IOException("Invalid caption session");
        return id;
    }

    Result fetch(String video, String language) throws Exception {
        return fetch(video,language,null);
    }

    // Deliver the primary track immediately. A second download cannot
    // delay its use or discard it when creator captions are unavailable.
    Result fetch(String video, String language, Consumer<Result> deliver) throws Exception {
        if (video == null || !video.matches("[A-Za-z0-9_-]{11}"))
            throw new IOException("Invalid video ID");
        String wanted = language == null || language.isEmpty() ? Locale.getDefault().getLanguage() : language;
        String visitor = visitorFrom(text(transport.request(ORIGIN + "/watch?v=" + video, null)));
        JSONObject client = new JSONObject().put("clientName", CAPTION_CLIENT)
                .put("clientVersion", CLIENT_VERSION).put("visitorData", visitor);
        JSONObject request = new JSONObject().put("videoId", video)
                .put("context", new JSONObject().put("client", client));
        JSONObject response = new JSONObject(text(transport.request(
                ORIGIN + "/youtubei/v1/player?prettyPrint=false", request.toString())));
        if (!"OK".equals(response.getJSONObject("playabilityStatus").optString("status"))) return null;
        if (!video.equals(response.getJSONObject("videoDetails").optString("videoId")))
            throw new IOException("Caption video mismatch");
        JSONObject captions = response.optJSONObject("captions");
        JSONObject renderer = captions == null ? null : captions.optJSONObject("playerCaptionsTracklistRenderer");
        if (renderer == null) return null;
        JSONArray tracks = renderer.optJSONArray("captionTracks");
        JSONObject auto = choose(tracks, wanted, true);
        JSONObject creator = choose(tracks, wanted, false);
        if (auto==null && creator==null) return null;
        Result primary;
        try { primary=load(video,auto!=null ? auto : creator); }
        catch (Exception error) {
            if (auto==null || creator==null) throw error;
            primary=null;
        }
        if (primary!=null && deliver!=null) deliver.accept(primary);
        if (auto!=null && creator!=null && (deliver!=null || primary==null)) {
            Result other;
            try { other=load(video,creator); }
            catch (Exception error) {
                if (primary==null) throw error;
                return primary;
            }
            if (other!=null && deliver!=null) deliver.accept(other);
            if (primary==null) primary=other;
        }
        return primary;
    }

    private Result load(String video,JSONObject track) throws Exception {
        URI uri = URI.create(track.getString("baseUrl"));
        if (!allowed(uri) || !"/api/timedtext".equals(uri.getPath())
                || !parameter(uri.getRawQuery(),"tlang").isEmpty()
                || !video.equals(parameter(uri.getRawQuery(), "v")))
            throw new IOException("Invalid caption resource");
        Document document = CaptionXml.read(transport.request(withFormat(uri), null));
        if (document == null) return null;
        String code=track.optString("languageCode"), vss=track.optString("vssId");
        if ("asr".equals(track.optString("kind")) && !vss.startsWith("a.")) vss="a."+code;
        return new Result(document, code, vss,
                wordOffsets(document));
    }

    static int wordOffsets(Document document) {
        NodeList segments = document.getElementsByTagName("s");
        int offsets = 0;
        for (int i = 0; i < segments.getLength(); i++) {
            Element segment = (Element) segments.item(i);
            if (segment.hasAttribute("t") && !segment.getTextContent().isBlank()) offsets++;
        }
        return offsets;
    }

    private static JSONObject choose(JSONArray tracks, String language, boolean automatic) throws Exception {
        if (tracks == null || tracks.length() > 200) return null;
        JSONObject best = null;
        int bestScore = 0;
        for (int i = 0; i < tracks.length(); i++) {
            JSONObject track = tracks.getJSONObject(i);
            String code = track.optString("languageCode");
            int score = code.equalsIgnoreCase(language) ? 4
                    : code.split("-")[0].equalsIgnoreCase(language.split("-")[0]) ? 2 : 0;
            if (score == 0) continue; // Do not substitute a different spoken language.
            String vss=track.optString("vssId");
            if (vss.startsWith("t.") || vss.startsWith("ta.") || track.optBoolean("isTranslated",false)) continue;
            if (automatic!=("asr".equals(track.optString("kind")) || vss.startsWith("a."))) continue;
            if (score > bestScore) { best = track; bestScore = score; }
        }
        return best;
    }

    private static String parameter(String query, String key) throws Exception {
        if (query == null) return "";
        for (String part : query.split("&")) {
            String[] pair = part.split("=", 2);
            if (pair.length == 2 && key.equals(pair[0]))
                return java.net.URLDecoder.decode(pair[1], "UTF-8");
        }
        return "";
    }

    private static String withFormat(URI uri) {
        StringBuilder query = new StringBuilder();
        for (String part : uri.getRawQuery().split("&")) {
            String key = part.split("=", 2)[0];
            if (key.equals("fmt") || key.equals("tlang") || key.equals("xorb")
                    || key.equals("xobt") || key.equals("xovt")) continue;
            if (query.length() > 0) query.append('&');
            query.append(part); // Preserve signed parameter encoding exactly.
        }
        return ORIGIN + "/api/timedtext?" + query + "&fmt=srv3";
    }

    private static boolean allowed(URI uri) {
        return "https".equals(uri.getScheme()) && "www.youtube.com".equals(uri.getHost())
                && uri.getRawUserInfo() == null && uri.getPort() == -1 && uri.getFragment() == null;
    }

    private static String text(byte[] data) throws IOException {
        if (data == null || data.length == 0 || data.length > MAX_BYTES)
            throw new IOException("Empty or oversized caption response");
        return new String(data, StandardCharsets.UTF_8);
    }

    private static byte[] request(String address, String body) throws Exception {
        if (!allowed(URI.create(address))) throw new IOException("Unsupported caption host");
        HttpURLConnection connection = (HttpURLConnection) new URL(address).openConnection();
        connection.setConnectTimeout(7000);
        connection.setReadTimeout(10000);
        connection.setInstanceFollowRedirects(false);
        connection.setUseCaches(false);
        connection.setRequestProperty("User-Agent", UA);
        connection.setRequestProperty("Referer", ORIGIN + "/");
        connection.setRequestProperty("Origin", ORIGIN);
        try {
            if (body != null) {
                byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
                connection.setRequestMethod("POST");
                connection.setDoOutput(true);
                connection.setRequestProperty("Content-Type", "application/json");
                JSONObject client = new JSONObject(body).getJSONObject("context").getJSONObject("client");
                connection.setRequestProperty("X-YouTube-Client-Name", "101");
                connection.setRequestProperty("X-Goog-Visitor-Id", client.getString("visitorData"));
                connection.setRequestProperty("X-YouTube-Client-Version", client.getString("clientVersion"));
                connection.setFixedLengthStreamingMode(bytes.length);
                try (var output = connection.getOutputStream()) { output.write(bytes); }
            }
            if (connection.getResponseCode() != 200) throw new IOException("Caption request unavailable");
            if (connection.getContentLengthLong() > MAX_BYTES) throw new IOException("Caption response too large");
            try (InputStream input = connection.getInputStream();
                 ByteArrayOutputStream output = new ByteArrayOutputStream()) {
                byte[] buffer = new byte[8192];
                for (int count; (count = input.read(buffer)) != -1;) {
                    if (output.size() + count > MAX_BYTES) throw new IOException("Caption response too large");
                    output.write(buffer, 0, count);
                }
                return output.toByteArray();
            }
        } finally { connection.disconnect(); }
    }
}
