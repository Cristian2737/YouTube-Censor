package app.morphe.extension.youtube.patches;

import android.media.AudioTrack;
import android.os.Handler;
import app.morphe.extension.youtube.settings.Settings;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import javax.xml.parsers.DocumentBuilderFactory;
import org.xml.sax.InputSource;

/** Host integration checks. No VideoState double: the overlay is deliberately absent. */
public final class ProfanityRuntimeTest {
    private static int checks;
    private static AudioTrack track = new AudioTrack();
    private static void volume(float expected, String message) {
        checks++;
        if (Math.abs(track.volume - expected) > .00001f)
            throw new AssertionError(message + ": " + track.volume + " != " + expected);
    }
    private static void at(long time) {
        VideoInformation.time = time;
        ProfanityFilterPatch.videoTimeChanged(time);
    }
    private record Track(String video) implements AutoTranslateCaptionsPatch.CaptionTrackInterface {
        public String patch_getUrl() { return "https://www.youtube.com/api/timedtext?v=" + video; }
        public String patch_getVssId() { return "a.en"; }
        public String patch_getLanguageCode() { return "en"; }
    }
    private record Creator(String video,String language) implements AutoTranslateCaptionsPatch.CaptionTrackInterface {
        public String patch_getUrl(){return "https://www.youtube.com/api/timedtext?v="+video;}
        public String patch_getVssId(){return "."+language;}
        public String patch_getLanguageCode(){return language;}
    }
    private static void capture(String video) throws Exception {
        ProfanityFilterPatch.setParsedTrack(new Track(video));
        var parser = DocumentBuilderFactory.newInstance().newDocumentBuilder();
        ProfanityFilterPatch.captureCaptionDocument(parser.parse(new InputSource(new StringReader(
            "<timedtext><body><p t=\"1000\" d=\"2000\"><s t=\"0\">well </s>"
            + "<s t=\"500\">shit </s><s t=\"900\">okay</s></p></body></timedtext>"))));
    }
    public static void main(String[] args) throws Exception {
        var coldAudio=java.nio.ByteBuffer.wrap(new byte[256]);
        if(ProfanityAudio.accept(coldAudio,163000000) || coldAudio.position()!=0)
            throw new AssertionError("early packet consumed");
        checks++;
        if(!ProfanityAudio.waitForFirst(5999,true) || ProfanityAudio.waitForFirst(6000,true))
            throw new AssertionError("initial caption deadline");
        checks++;
        if(!ProfanityAudio.accept(coldAudio,163000000) || coldAudio.position()!=0)
            throw new AssertionError("renderer retry was not released");
        checks++;
        if(ProfanityAudio.waitForFirst(7000,true)) throw new AssertionError("later playback held");
        checks++;

        // Exercise the optional estimate/padding mode first.
        Settings.PROFANITY_SHORT_ESTIMATES.save(false);
        PlayerVolumePatch.getAudioMultiplier(.42f);
        PlayerVolumePatch.setAudioTrack(track);
        ProfanityFilterPatch.onVideoId(VideoInformation.video);
        capture(VideoInformation.video);
        at(1309); volume(.42f, "normal volume before ASR lead-in");
        at(1310); volume(0, "mute at exact start without any control-overlay VideoState");
        at(1974); volume(0, "mute through the short ASR tail");
        at(1975); volume(.42f, "restore at exclusive end");
        for (float speed : new float[]{.5f, 1f, 1.5f, 2f, 3f}) {
            VideoInformation.speed = speed;
            at(0);
            long wall = 0;
            int calls = 0;
            while (Handler.pending != null && calls++ < 200) {
                long delay = Handler.delay;
                long start = VideoInformation.time;
                wall += delay;
                VideoInformation.time = (long) (wall * speed);
                Handler.fire();
                long now = VideoInformation.time;
                if ((start < 1310 && now >= 1310) || (start < 1975 && now >= 1975)) {
                    long edge = start < 1310 ? 1310 : 1975;
                    checks++;
                    if (now - edge > 4 * speed + 1) throw new AssertionError("late edge " + now);
                }
                volume(now >= 1310 && now < 1975 ? 0f : .42f, "timer at speed " + speed);
            }
            checks++;
            if (Handler.pending != null || wall * speed < 1975) throw new AssertionError("timer completion");
        }
        VideoInformation.speed = 1;
        at(1309); Handler.fire(); volume(.42f, "a stalled clock cannot advance into a mute");
        for (int i=0; i<5; i++) Handler.fire();
        checks++; if (Handler.delay < 32) throw new AssertionError("stalled timer must back off");
        at(1500); Handler.fire(); volume(0, "a stalled clock cannot release a mute");
        at(100); VideoInformation.time=1600; Handler.fire(); volume(0, "seek between player callbacks");
        at(100); VideoInformation.time=2200; Handler.fire(); volume(.42f, "stale timer after seek beyond word");
        at(1500); volume(0, "backward seek into profanity");
        track.state=2; at(1500); volume(.42f, "paused audio cannot leave filter latched");
        track.state=3; at(1500); volume(0, "resume inside a word remutes");
        at(100); volume(.42f, "seek outside window restores");
        PlayerVolumePatch.setMuted(true);
        at(1500); at(2000); volume(0, "finishing a filter window preserves user mute");
        PlayerVolumePatch.setMuted(false); volume(.42f, "user unmute restores original base volume");
        PlayerVolumePatch.setDuckMultiplier(.3f);
        at(1500); volume(0, "filter takes priority over ducking");
        at(2000); volume(.126f, "restores ducked volume after profanity");
        PlayerVolumePatch.clearDuckMultiplier();
        VideoInformation.video="lmnopqrstuv";
        ProfanityFilterPatch.onVideoId(VideoInformation.video);
        at(1500); volume(.42f, "new video cannot inherit previous transcript");
        capture("abcdefghijk"); at(1500); volume(.42f, "background captions cannot mute current video");
        capture(VideoInformation.video); at(1500); volume(0, "current video captions activate");
        Settings.PROFANITY_NEVER_CHANNELS.save("channel-1");
        ProfanityFilterPatch.channelRulesChanged(); volume(.42f,"whitelisting immediately releases a current censor mute");
        Settings.PROFANITY_NEVER_CHANNELS.save("");
        ProfanityFilterPatch.channelRulesChanged(); volume(0,"removing whitelist immediately reapplies cached timing");
        PlayerVolumePatch.setMuted(true);
        Settings.PROFANITY_NEVER_CHANNELS.save("channel-1");
        ProfanityFilterPatch.channelRulesChanged(); volume(0,"whitelist change preserves user mute");
        PlayerVolumePatch.setMuted(false); volume(.42f,"whitelisted playback restores user-selected volume");
        Settings.PROFANITY_NEVER_CHANNELS.save("");
        ProfanityFilterPatch.channelRulesChanged(); volume(0,"filter resumes after unwhitelisting");
        Settings.PROFANITY_NEVER_CHANNELS.save("ibz");
        at(1500); volume(.42f, "whitelisted channel stays audible");
        Settings.PROFANITY_ALWAYS_CHANNELS.save("channel-1");
        at(1500); volume(.42f, "obsolete channel override cannot defeat whitelist");
        Settings.PROFANITY_NEVER_CHANNELS.save("");
        Settings.PROFANITY_FILTER.save(false);
        at(1500); volume(.42f, "obsolete always-censor value cannot override global off");
        Settings.PROFANITY_ALWAYS_CHANNELS.save("");
        at(1500); volume(.42f, "global off immediately releases filter mute");
        Settings.PROFANITY_FILTER.save(true);
        VideoInformation.video="wxyzABCDEFG";
        ProfanityFilterPatch.onVideoId(VideoInformation.video);
        Settings.PROFANITY_TEST_AUDIO.save(true);
        at(1000); volume(0, "audio self-test works without captions or control-overlay state");
        at(5000); volume(.42f, "self-test restores at five seconds");
        track.state=1; at(1000); volume(.42f, "stopped track cannot start filter mute");
        track.state=3;
        Settings.PROFANITY_TEST_AUDIO.save(false);
        byte[] source="<p title=\"shit\">shit</p>".getBytes(StandardCharsets.UTF_8);
        String masked=new String(ProfanityFilterPatch.censorCaptionBytes(source), StandardCharsets.UTF_8);
        checks++;
        if (!masked.equals("<p title=\"shit\">****</p>")) throw new AssertionError("mask text, preserve XML attributes");
        var observerField = ProfanityFilterPatch.class.getDeclaredField("captionObserver");
        observerField.setAccessible(true);
        int[] observed = {0};
        observerField.set(null, (java.util.function.BiConsumer<org.w3c.dom.Document,String>)(document, url) -> {
            if (!document.getDocumentElement().getTextContent().contains("shit")
                    || url == null || !url.endsWith(VideoInformation.video)) throw new AssertionError("original caption observation");
            observed[0]++;
        });
        capture(VideoInformation.video);
        checks++;
        if (observed[0] != 1) throw new AssertionError("observer must receive original document once");
        ProfanityFilterPatch.captureCaptionDocument(null);
        observerField.set(null, null);
        checks++;
        if (observed[0] != 1) throw new AssertionError("observer request state must be cleared");
        // New acquisition is independent of CC selection, bounded, and cannot
        // apply a completed request to a different foreground video.
        var background = app.morphe.extension.shared.Utils.background;
        background.clear();
        var running = ProfanityFilterPatch.class.getDeclaredField("webFetchRunning");
        running.setAccessible(true); running.setBoolean(null, false);
        VideoInformation.video="webcaption1";
        var parser = DocumentBuilderFactory.newInstance().newDocumentBuilder();
        var rich = parser.parse(new InputSource(new StringReader(
            "<timedtext><body><p t=\"1000\" d=\"2000\"><s t=\"0\">well </s>"
            + "<s t=\"500\">shit </s><s t=\"900\">okay</s></p></body></timedtext>")));
        ProfanityWebCaptions.result = new ProfanityWebCaptions.Result(rich,"en","a.en",3);
        ProfanityFilterPatch.onVideoId(VideoInformation.video);
        for (int i=0;i<20;i++) at(1500);
        checks++; if (background.size()!=1) throw new AssertionError("only one caption acquisition worker");
        background.remove(0).run();
        at(1500); volume(0,"web caption acquisition works with CC never selected");
        ProfanityFilterPatch.setParsedTrack(new Track(VideoInformation.video));
        ProfanityFilterPatch.captureCaptionDocument(parser.parse(new InputSource(new StringReader(
            "<timedtext><body><p t=\"8000\" d=\"2000\">shit safe words</p></body></timedtext>"))));
        at(8100); volume(.42f,"sentence-only native response cannot overwrite richer timing");
        at(1500); volume(0,"richer schedule retained after native response");
        checks++; if (!background.isEmpty()) throw new AssertionError("warm timed captions must not refetch");
        VideoInformation.video="webcaption2";
        ProfanityFilterPatch.onVideoId(VideoInformation.video);
        VideoInformation.video="webcaption3";
        ProfanityFilterPatch.onVideoId(VideoInformation.video);
        background.remove(0).run();
        at(1500); volume(.42f,"late web result cannot mute the next video");
        checks++; if (background.size()!=1) throw new AssertionError("only latest video follows completed fetch");
        Settings.PROFANITY_WEB_TIMING.save(false);
        background.remove(0).run();
        at(1500); volume(.42f,"turning web timing off rejects its in-flight result");
        Settings.PROFANITY_WEB_TIMING.save(true);
        Settings.PROFANITY_NEVER_CHANNELS.save("ibz");
        VideoInformation.video="webcaption4";
        ProfanityFilterPatch.onVideoId(VideoInformation.video);
        checks++; if (!background.isEmpty()) throw new AssertionError("whitelisted channel makes no web request");
        Settings.PROFANITY_NEVER_CHANNELS.save("");
        Settings.PROFANITY_WEB_TIMING.save(false);
        VideoInformation.video="lateword123";
        ProfanityFilterPatch.onVideoId(VideoInformation.video);
        ProfanityFilterPatch.setParsedTrack(new Track(VideoInformation.video));
        ProfanityFilterPatch.captureCaptionDocument(parser.parse(new InputSource(new StringReader(
            "<timedtext><body><p t=\"5610000\" d=\"6700\"><s>&gt;&gt; [\u00a0__\u00a0]</s>"
            + "<s t=\"240\"> next</s><s t=\"520\"> one</s></p></body></timedtext>"))));
        at(0);
        checks++; if (Handler.delay!=250) throw new AssertionError("distant window should sleep");
        VideoInformation.speed=2f;
        at(5609790);
        checks++; if (Handler.delay!=10) throw new AssertionError("speed change must move deadline");
        VideoInformation.time=5609810;
        Handler.fire(); volume(0,"timer after mid-stream speed change");
        VideoInformation.speed=.5f;
        at(5610310);
        checks++; if (Handler.delay!=10) throw new AssertionError("slower release deadline");
        VideoInformation.time=5610315;
        Handler.fire(); volume(.42f,"speed change preserves the exclusive end");
        checks++; if (Handler.pending!=null) throw new AssertionError("idle beyond final word");
        at(5610000); volume(0,"backward seek restarts timer after last word");
        track.state=2;
        Handler.fire(); volume(.42f,"pause detected by timer alone");
        checks++; if (Handler.pending!=null) throw new AssertionError("paused timer must stop");
        track.state=3;
        at(5610000); volume(0,"resume at 93 minutes");
        VideoInformation.video="newvideo123";
        Handler.fire(); volume(.42f,"interrupted playback cannot mute the next video");
        checks++; if (Handler.pending!=null) throw new AssertionError("new video timer must stop");
        Settings.PROFANITY_WEB_TIMING.save(true);
        ProfanityFilterPatch.setParsedTrack(new Track(VideoInformation.video));
        ProfanityFilterPatch.captureCaptionDocument(parser.parse(new InputSource(new StringReader(
            "<timedtext><body><p t=\"0\" d=\"7000\"><s t=\"0\">well </s>"
            + "<s t=\"0\">shit okay</s></p></body></timedtext>"))));
        at(1500);
        checks++; if (background.size()!=1) throw new AssertionError("zero offsets cannot block timing fetch");
        background.remove(0).run();
        at(1500); volume(0,"real timing replaces duplicate zero offsets");
        Settings.PROFANITY_WEB_TIMING.save(false);
        Settings.PROFANITY_SHORT_ESTIMATES.save(true);
        VideoInformation.video="dialogue123";
        ProfanityFilterPatch.onVideoId(VideoInformation.video);
        ProfanityFilterPatch.setParsedTrack(new Track(VideoInformation.video));
        ProfanityFilterPatch.captureCaptionDocument(parser.parse(new InputSource(new StringReader(
            "<timedtext><body><p t=\"1000\" d=\"2000\">well shit okay</p></body></timedtext>"))));
        at(1860); volume(.42f,"no blind mute in a whole line");
        capture(VideoInformation.video);
        at(1499); volume(.42f,"preserve preceding word");
        at(1500); volume(0,"mute the exact word");
        at(1899); volume(0,"no early release");
        at(1900); volume(.42f,"first millisecond of following word restored");
        var original = new ProfanitySchedule.Window(2000,2340);
        var following = new ProfanitySchedule.Window(2400,2630);
        var rows = ProfanityWordTimings.parse(new String[]{
            "abcdefghijk,2000,2340,1970,2310","abcdefghijk,2400,2630,2200,2850",
            "abcdefghijk,2450,2750,100,3000","malformed"});
        var changed = ProfanityWordTimings.apply(rows.get("abcdefghijk"),java.util.List.of(original,following));
        checks++;
        if (!changed.equals(java.util.List.of(new ProfanitySchedule.Window(1970,2310),following)))
            throw new AssertionError("local timing must not swallow intervening speech");
        checks++;
        if (!ProfanityWordTimings.apply(rows.get("abcdefghijk"),java.util.List.of(following, new ProfanitySchedule.Window(3000,3300)))
                .get(1).equals(new ProfanitySchedule.Window(3000,3300))) throw new AssertionError("unknown timing changed");
        // Send a non-zero-position, read-only decoder buffer through the real
        // write hook in partial writes. Compare every byte on both channels.
        for (int rate : new int[]{16000,44100,48000}) {
            for (int channels : new int[]{1,2}) {
                var sink = new android.media.AudioTrack();
                sink.rate=rate; sink.channels=channels; sink.maxWrite=59*channels*2;
                var plan = new ProfanityAudio.Plan(java.util.List.of(
                    new ProfanitySchedule.Window(1012,1021),
                    new ProfanitySchedule.Window(1027,1032)), new long[0]);
                ProfanityAudio.use(plan,1000);
                byte[] pcmSource=new byte[8+rate/20*2*channels];
                java.util.Arrays.fill(pcmSource,(byte)57);
                var pcm=java.nio.ByteBuffer.wrap(pcmSource).asReadOnlyBuffer();
                pcm.position(8);
                do {
                    int oldPos=pcm.position();
                    ProfanityAudio.input(pcm,1000001000000L);
                    int result=ProfanityAudio.write(sink,pcm,pcm.remaining(),1);
                    if (pcm.position()!=oldPos+result) throw new AssertionError("short write");
                    for(int j=0;j<result;j++) {
                        int frame=(oldPos+j-8)/(2*channels);
                        long at=frame*1000L/rate;
                        int expected=(at>=12 && at<21 || at>=27 && at<32) ? 0 : 57;
                        if (sink.output[j]!=expected || pcmSource[oldPos+j]!=57)
                            throw new AssertionError("bad sample at "+frame+" rate "+rate);
                    }
                } while(pcm.hasRemaining());
                if(!ProfanityAudio.use(plan,1010)) throw new AssertionError("PCM unrecognized");
                checks++;
                for(int type:new int[]{1,2,3,4}) {
                    var a=java.nio.ByteBuffer.wrap(pcmSource);
                    ProfanityAudio.input(a,type==1 ? 20000000 : 1012000);
                    sink.format=type==2 ? 4 : 2;
                    if (type==3) a=a.duplicate();
                    if (type==4) ProfanityAudio.use(null,0);
                    ProfanityAudio.write(sink,a,a.remaining(),1);
                    for(byte v:sink.output) if(v!=57) throw new AssertionError("unsupported buffer edited");
                    checks++;
                }
            }
        }
        ProfanityAudio.use(null,0);
        var fixed=new ProfanityAudio.Plan(java.util.List.of(
                new ProfanitySchedule.Window(1200,1300),new ProfanitySchedule.Window(1800,1900)),
                new long[0],java.util.List.of(new ProfanitySchedule.Window(1150,1250),
                new ProfanitySchedule.Window(1800,1900)));
        fixed.shift=35;
        ProfanityAudio.use(fixed,1000);
        var outTrack=new android.media.AudioTrack();
        outTrack.rate=16000;outTrack.channels=1;
        byte[] inputBytes=new byte[32000];
        java.util.Arrays.fill(inputBytes,(byte)77);
        var inputBuffer=java.nio.ByteBuffer.wrap(inputBytes);
        ProfanityAudio.input(inputBuffer,1000000);
        ProfanityAudio.write(outTrack,inputBuffer,inputBytes.length,1);
        for (int i=0;i<inputBytes.length;i++){
            int ms=i/32;
            boolean silent=ms>=200 && ms<300 || ms>=835 && ms<935;
            if(outTrack.output[i]!=(silent?0:77)) throw new AssertionError("per-cut shift at "+ms);
        }
        checks++;
        ProfanityAudio.use(null,0);
        // Native track arrival in either order, stale workers and language fences.
        Settings.PROFANITY_WEB_TIMING.save(false);
        Settings.PROFANITY_SHORT_ESTIMATES.save(true);
        var manual=parser.parse(new InputSource(new StringReader(
                "<timedtext><body><p t='8000' d='2000'>we will take the damn train home later now</p></body></timedtext>")));
        var asr=parser.parse(new InputSource(new StringReader(
                "<timedtext><body><p t='1000' d='1800'><s>we</s><s t='200'> will</s>"
                +"<s t='400'> take</s><s t='600'> the</s><s t='800'> dam</s>"
                +"<s t='1000'> train</s><s t='1200'> home</s><s t='1400'> later</s><s t='1600'> now</s></p></body></timedtext>")));
        for(int flight=0;flight<4;flight++){
            background.clear();
            String id="testpaired"+flight;
            VideoInformation.video=id;ProfanityFilterPatch.onVideoId(id);
            for(int step=0;step<2;step++) {
                boolean automatic=(flight+step)%2==0;
                ProfanityFilterPatch.setParsedTrack(automatic?new Track(id):new Creator(id,flight==2?"fr":"en"));
                ProfanityFilterPatch.captureCaptionDocument(automatic?asr:manual);
            }
            if(flight==3){
                VideoInformation.video="movedaway12";
                ProfanityFilterPatch.onVideoId(VideoInformation.video);
            }
            if(background.size()!=(flight==2?0:1))throw new AssertionError("unexpected alignment workers "+flight+" "+background.size());
            checks++;
            while(!background.isEmpty())background.remove(0).run();
            at(1799);volume(.42f,"before recovered substitution");
            at(1800);volume(flight<2?0:.42f,"paired timing with video and language guard "+flight);
            at(2000);volume(.42f,"next word survives paired timing");
            at(8900);volume(.42f,"never mute at uncorrected creator time");
        }
        System.out.println("PASS: " + checks + " runtime lifecycle and volume checks (host doubles, not a device test)");
    }
}
