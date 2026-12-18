package app.morphe.extension.youtube.patches;

import org.json.JSONObject;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/** Protocol contracts use invented captions and fake transport, never browser exports. */
public final class ProfanityWebCaptionsTest {
    private static int checks;
    private static final String VIDEO = "abcdefghijk";
    private static final String XML = "<timedtext format=\"3\"><body><p t=\"1000\" d=\"2000\">"
            + "<s>well </s><s t=\"500\">shit </s><s t=\"900\">okay</s></p></body></timedtext>";
    private static void check(boolean value, String message) {
        checks++;
        if (!value) throw new AssertionError(message);
    }
    private static class Fake implements ProfanityWebCaptions.Transport {
        final List<String> urls = new ArrayList<>();
        String video = VIDEO, host = "https://www.youtube.com", status = "OK";
        String xml = XML, page = "{\"VISITOR_DATA\":\"fixture-visitor\"}";
        boolean captions = true, failSecond, failPrimary, invalidSecond;
        String second="";
        public byte[] request(String url, String body) throws Exception {
            urls.add(url);
            String result;
            if (url.contains("/watch?")) {
                result = page;
            } else if (url.contains("/player?")) {
                JSONObject request = new JSONObject(body);
                check(request.getString("videoId").equals(VIDEO), "current video only");
                check(!request.has("playbackContext"), "no timestamp-dependent player context");
                check(request.getJSONObject("context").getJSONObject("client").getString("clientName")
                        .equals("VISIONOS"), "word timing client");
                check(request.getJSONObject("context").getJSONObject("client").getString("visitorData")
                        .equals("fixture-visitor"), "same-request visitor supplied");
                result = "{\"playabilityStatus\":{\"status\":\"" + status + "\"},"
                        + "\"videoDetails\":{\"videoId\":\"" + video + "\"}"
                        + (captions ? ",\"captions\":{\"playerCaptionsTracklistRenderer\":{\"captionTracks\":["
                        + "{\"baseUrl\":\"" + host + "/api/timedtext?v=" + VIDEO
                        + "&signature=fake%2Bsignature&fmt=json3\",\"languageCode\":\"en\","
                        + "\"vssId\":\"a.en\",\"kind\":\"asr\"}"+second+"]}}" : "") + "}";
            } else if (url.contains("/api/timedtext?")) {
                check(url.contains("signature=fake%2Bsignature"), "signed parameter bytes preserved");
                check(url.contains("fmt=srv3") && !url.contains("fmt=json3"), "single SRV3 format");
                boolean creator=url.contains("manual=1");
                if((creator && failSecond)||(!creator && failPrimary))throw new java.io.IOException("test failure");
                result=creator ? (invalidSecond ? "<timedtext/>" :
                        "<timedtext format='3'><body><p t='200' d='1000'>creator line</p></body></timedtext>") : xml;
            } else throw new AssertionError("Unexpected fixture request");
            return result.getBytes(StandardCharsets.UTF_8);
        }
    }
    private static void fails(Fake transport, String message) throws Exception {
        try { new ProfanityWebCaptions(transport).fetch(VIDEO, "en"); }
        catch (Exception expected) { check(true, message); return; }
        throw new AssertionError(message);
    }
    public static void main(String[] args) throws Exception {
        if (args.length == 1 && args[0].equals("--live")) {
            var result = new ProfanityWebCaptions().fetch("8_vTxsB3IYA", "en");
            check(result != null && result.wordOffsets() > 1000, "live word timing must exist");
            var scan = ProfanitySchedule.scan(result.document(), ProfanityRules.compile(true,true,"","",true),150,1500,true);
            System.out.println("LIVE HOST ONLY: offsets=" + result.wordOffsets() + ", segments="
                    + scan.segmentCount() + ", matches=" + scan.matchCount() + ", windows=" + scan.windows().size());
            return;
        }
        Fake fake = new Fake();
        var provider = new ProfanityWebCaptions(fake);
        var result = provider.fetch(VIDEO, "en");
        check(result != null && result.wordOffsets() == 2, "relative word offsets retained");
        check(result.document().getElementsByTagName("s").item(1).getTextContent().equals("shit "),
                "caption text retained without AI or transformation");
        provider.fetch(VIDEO, "en");
        check(fake.urls.stream().noneMatch(u -> u.contains("/s/player/")), "no player script");
        check(fake.urls.size() == 6, "three requests per video");
        fake = new Fake(); fake.video = "lmnopqrstuv"; fails(fake,"reject a different returned video");
        check(fake.urls.stream().noneMatch(u -> u.contains("/api/timedtext?")), "mismatch never fetches caption URL");
        fake = new Fake(); fake.host = "https://example.invalid"; fails(fake,"reject third-party caption URL");
        fake = new Fake(); fake.captions = false;
        check(new ProfanityWebCaptions(fake).fetch(VIDEO,"en") == null,"no-caption video fails open");
        fake = new Fake();
        check(new ProfanityWebCaptions(fake).fetch(VIDEO,"fr") == null,"do not filter wrong caption language");
        fake = new Fake(); fake.status = "UNPLAYABLE";
        check(new ProfanityWebCaptions(fake).fetch(VIDEO,"en") == null,"unplayable fails open");
        check(fake.urls.size() == 2,"refused playback stops");
        fake = new Fake(); fake.page = "no visitor"; fails(fake,"no visitor data");
        check(fake.urls.size()==1, "missing session stops before player request");
        fake = new Fake(); fake.page="{\"VISITOR_DATA\":\"x\\r\\ny\"}"; fails(fake,"no header injection");
        fake = new Fake(); fake.xml = "<!DOCTYPE a [<!ENTITY x SYSTEM 'file:///private'>]><timedtext format=\"3\"/>";
        check(new ProfanityWebCaptions(fake).fetch(VIDEO,"en") == null,"reject caption external entities");
        fake = new Fake();
        try { new ProfanityWebCaptions(fake).fetch("bad/id", "en"); throw new AssertionError("bad ID accepted"); }
        catch (java.io.IOException expected) { check(fake.urls.isEmpty(),"invalid ID makes zero requests"); }
        String another=",{\"baseUrl\":\"https://www.youtube.com/api/timedtext?v="+VIDEO+
            "&manual=1&signature=fake%2Bsignature&fmt=json3\",\"languageCode\":\"en\",\"vssId\":\".en\"}";
        var paired=new Fake();paired.second=another;
        var records=new ArrayList<ProfanityWebCaptions.Result>();
        new ProfanityWebCaptions(paired).fetch(VIDEO,"en",records::add);
        check(records.size()==2 && records.get(0).vss().equals("a.en") && records.get(1).vss().equals(".en"),
                "primary available before secondary");
        check(paired.urls.size()==4,"one metadata request serves both tracks");
        for(String other:new String[]{another.replace("\"en\"","\"fr\""),another.replace(".en\"","t.en\""),
                another.replace("manual=1","manual=1&tlang=es"),another.replace(VIDEO,"abcdefghijl"),
                another.replace("www.youtube.com","example.com")}){
            paired=new Fake();paired.second=other;records.clear();
            new ProfanityWebCaptions(paired).fetch(VIDEO,"en",records::add);
            check(paired.urls.size()==3 && records.size()==1 && records.get(0).wordOffsets()>0,
                    "no cross-video or translated or off-site secondary request");
        }
        paired=new Fake();paired.second=another;paired.failSecond=true;records.clear();
        new ProfanityWebCaptions(paired).fetch(VIDEO,"en",records::add);
        check(records.size()==1 && records.get(0).wordOffsets()>0,"failed secondary leaves primary usable");
        paired=new Fake();paired.second=another;paired.invalidSecond=true;records.clear();
        new ProfanityWebCaptions(paired).fetch(VIDEO,"en",records::add);
        check(records.size()==1 && records.get(0).wordOffsets()>0,"invalid secondary leaves primary usable");
        paired=new Fake();paired.second=another;paired.failPrimary=true;records.clear();
        new ProfanityWebCaptions(paired).fetch(VIDEO,"en",records::add);
        check(records.size()==1 && records.get(0).vss().equals(".en"),"creator fallback after primary failure");
        System.out.println("PASS: " + checks + " web-caption acquisition contracts (host, no device playback)");
    }
}
