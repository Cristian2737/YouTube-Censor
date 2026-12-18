/* Standalone JVM smoke tests: no Android SDK needed. */
package app.morphe.extension.youtube.patches;

import java.io.StringReader;
import java.util.regex.Pattern;
import javax.xml.parsers.DocumentBuilderFactory;
import org.w3c.dom.Document;
import org.xml.sax.InputSource;

public final class ProfanityScheduleTest {
    private static int checks;

    private static void check(boolean condition, String label) {
        checks++;
        if (!condition) throw new AssertionError(label);
    }

    private static Document doc(String inner) throws Exception {
        var parser = DocumentBuilderFactory.newInstance().newDocumentBuilder();
        return parser.parse(new InputSource(
                new StringReader("<timedtext format=\"3\"><body>" + inner + "</body></timedtext>")));
    }

    public static void main(String[] args) throws Exception {
        Pattern all = ProfanityRules.compile(true, true, "", "", true);
        check(ProfanityRules.contains("the dog was barking", all) == false,
                "ordinary speech must not be censored");
        check(ProfanityRules.contains("oh my God", all), "faith-friendly expression");
        check(ProfanityRules.contains("what the hell", all), "matching ContentAngel common list");
        check(ProfanityRules.contains("fucking", all), "inflection of common profanity");
        check(ProfanityRules.contains("he said [ __ ] again", all), "YouTube sanitization marker");
        check(!ProfanityRules.contains("hello world", all), "word boundary");
        Pattern excluding = ProfanityRules.compile(true, false, "-hell", "", true);
        check(!ProfanityRules.contains("hell", excluding), "literal exclusions");
        check(ProfanityRules.contains("and [ __ ]", excluding), "marker cannot be excluded");
        Pattern regex = ProfanityRules.compile(false, false, "", "ble+p", true);
        check(ProfanityRules.contains("bleep", regex), "custom regex");
        check(ProfanityRules.contains("[ __ ]", regex), "marker even with no defaults");

        var wordTimed = ProfanitySchedule.scan(doc(
                "<p t=\"1000\" d=\"2500\"><s t=\"0\">well </s><s t=\"850\">shit </s>"
                + "<s t=\"1250\">nope</s></p>"), all, 150, 1500);
        check(wordTimed.matchCount() == 1, "one detected profanity word");
        check(wordTimed.windows().size() == 1, "one mute window");
        check(wordTimed.windows().get(0).start() <= 1850, "muting begins before word");
        check(wordTimed.windows().get(0).end() == 2250, "trailing space does not steal speech time");

        var terminal = ProfanitySchedule.scan(doc(
                "<p t=\"1000\" d=\"12000\"><s>well </s><s t=\"300\">shit</s></p>"
                + "<p t=\"1900\" d=\"900\">clean word</p>"), all, 150, 1500);
        check(terminal.windows().get(0).start() == 1150, "last word has no extra sentence lead-in");
        check(terminal.windows().get(0).end() == 1900, "rolling line cannot mute the following line");
        var lonely = ProfanitySchedule.scan(doc("<p t=\"1000\" d=\"12000\"><s>shit</s></p>"), all, 150, 1500);
        check(lonely.windows().get(0).end() == 2500, "single word respects fallback without end padding");
        var censoredToken = ProfanitySchedule.scan(doc(
                "<p t=\"1000\" d=\"12000\"><s t=\"0\">[ __ ]</s></p>"), all, 150, 500);
        check(censoredToken.windows().get(0).end() == 1500, "placeholder is one word despite its spaces");
        var timedPhrase = ProfanitySchedule.scan(doc(
                "<p t=\"1000\" d=\"4000\"><s t=\"0\">well shit </s>"
                + "<s t=\"1000\">clean words</s></p>"), all, 150, 1500);
        check(timedPhrase.windows().get(0).start() == 1350, "timed phrase uses character location");
        check(timedPhrase.windows().get(0).end() == 1900, "timed phrase has no sentence-wide margin");
        var formatted = ProfanitySchedule.scan(doc(
                "<p t=\"1000\" d=\"3000\"><s>well </s><s>shit</s></p>"), all, 150, 1500);
        check(formatted.windows().get(0).start() > 1000, "format-only segments are not fake zero-offset words");
        var blankLine = ProfanitySchedule.scan(doc(
                "<p t=\"1000\" d=\"9000\"><s t=\"0\">shit</s></p>"
                + "<p t=\"1200\" d=\"1000\"> </p><p t=\"2000\" d=\"1000\">clean</p>"), all, 150, 1500);
        check(blankLine.windows().get(0).end() == 2000, "empty rendering events are not word-end anchors");
        var partialPattern = ProfanityRules.compile(false, false, "fuck", "", false);
        var partial = ProfanitySchedule.scan(doc(
                "<p t=\"1000\" d=\"3000\"><s t=\"0\">fucking</s><s t=\"700\">clean</s></p>"),
                partialPattern, 0, 1500);
        check(partial.windows().get(0).end() == 1400, "partial match uses only matched character times");

        var betweenLines = ProfanitySchedule.scan(doc(
                "<p t=\"1000\" d=\"600\">oh my</p>"
                + "<p t=\"1800\" d=\"600\">God</p>"), all, 150, 1500);
        check(betweenLines.matchCount() > 0, "phrase spanning caption paragraphs");
        check(betweenLines.windows().get(0).end() > 1800,
                "phrase window extends into second paragraph");

        var marker = ProfanitySchedule.scan(doc(
                "<p t=\"3000\" d=\"900\"><s t=\"0\">something </s>"
                + "<s t=\"400\">[ __ ]</s></p>"), all, 150, 1500);
        check(marker.matchCount() == 1, "caption's censored-word marker");
        var empty = ProfanitySchedule.scan(doc("<p t=\"5000\" d=\"1500\">ordinary speech</p>"),
                all, 150, 1500);
        check(empty.windows().isEmpty(), "no false positive silence");

        check(ProfanityRules.contains("[\u00a0__\u00a0]", all), "native nonbreaking-space censor token");
        check(ProfanityRules.contains("[\u202f__\u202f]", all), "narrow nonbreaking-space censor token");
        var sentence = doc("<p t=\"1000\" d=\"4000\">hello shit clean</p>");
        var compact = ProfanitySchedule.scan(sentence, all, 150, 1500, true);
        var broad = ProfanitySchedule.scan(sentence, all, 150, 1500, false);
        check(compact.windows().get(0).start() == 2350, "short estimate keeps only configured lead-in");
        check(compact.windows().get(0).end() == 3500, "short estimate ends before following clean text");
        check(compact.windows().get(0).end()-compact.windows().get(0).start()
                < broad.windows().get(0).end()-broad.windows().get(0).start(), "short option reduces collateral silence");
        check(ProfanitySchedule.scan(doc("<p t=\"1000\" d=\"4000\">ordinary clean speech</p>"),
                all, 150, 1500, true).windows().isEmpty(), "short option does not mute clean captions");
        var exactDoc = doc("<p t=\"1000\" d=\"4000\"><s t=\"0\">shit </s><s t=\"400\">clean</s></p>");
        check(ProfanitySchedule.scan(exactDoc,all,150,1500,true).windows().equals(
                ProfanitySchedule.scan(exactDoc,all,150,1500,false).windows()), "sentence option preserves measured word timings");
        var unicodeToken=ProfanitySchedule.scan(doc("<p t=\"1000\" d=\"12000\">[\u00a0__\u00a0]</p>"),all,150,500,true);
        check(unicodeToken.windows().get(0).end()==1500,"native placeholder counted as one word");

        var fast = doc("<p t=\"5600000\" d=\"8000\"><s>it</s>"
                + "<s t=\"200\"> [\u00a0__\u00a0]!</s><s t=\"440\"> is</s><s t=\"600\"> over</s></p>");
        check(ProfanitySchedule.scan(fast,all,0,1500,true,true).windows().equals(
                java.util.List.of(new ProfanitySchedule.Window(5600200,5600440))),
                "preserve the complete long-form timestamp at zero buffer");
        check(ProfanitySchedule.scan(fast,all,150,1500,true,true).windows().equals(
                java.util.List.of(new ProfanitySchedule.Window(5600010,5600515))),
                "ASR protects both edges of a fast marker");
        check(ProfanitySchedule.scan(fast,all,150,1500,true,false).windows().equals(
                java.util.List.of(new ProfanitySchedule.Window(5600050,5600440))),
                "manual timed captions retain the requested lead");
        var spaced = doc("<p t=\"1000\" d=\"4000\"><s>shit</s><s t=\"300\"> a</s>"
                + "<s t=\"400\"> shit</s><s t=\"700\"> yes</s></p>");
        check(ProfanitySchedule.scan(spaced,all,0,1500,true,true).windows().size()==2,
                "preserve 100 ms of clean speech between intervals");
        var split = doc("<p t=\"3000\" d=\"8000\"><s>fine</s><s t=\"400\"> sh</s>"
                + "<s>i</s><s t=\"400\">t</s><s t=\"430\"> </s><s t=\"690\">fine</s></p>");
        check(ProfanitySchedule.scan(split,all,0,1500,true).windows().equals(
                java.util.List.of(new ProfanitySchedule.Window(3400,3690))),
                "untimed, repeated and blank formatting spans use the next spoken anchor");
        var adjacent = doc("<p t=\"0\" d=\"1000\"><s>shit</s><s t=\"200\"> shit</s>"
                + "<s t=\"400\"> good</s></p>");
        check(ProfanitySchedule.scan(adjacent,all,150,1500,true,true).windows().equals(
                java.util.List.of(new ProfanitySchedule.Window(0,475))),
                "two rapid detections stay muted without a volume blip");
        var speaker = doc("<p t=\"4600000\" d=\"3000\"><s>&gt;&gt; [\u00a0__\u00a0]</s>"
                + "<s t=\"440\"> the</s><s t=\"560\"> rest</s></p>");
        check(ProfanitySchedule.scan(speaker,all,150,1500,true,true).windows().equals(
                java.util.List.of(new ProfanitySchedule.Window(4599810,4600500))),
                "speaker arrows are silent and leave at least half the next 120 ms word");
        check(ProfanitySchedule.scan(speaker,all,0,1500,true,true).timedTransitions()==2,
                "count distinct spoken transitions during scan");
        var zero = doc("<p t=\"3500\" d=\"3000\"><s t=\"0\">hello</s><s t=\"0\"> there</s></p>");
        check(ProfanitySchedule.scan(zero,all,0,1500,true,true).timedTransitions()==0,
                "sentence-only zero offsets cannot block word timing");
        var clean = ProfanitySchedule.scan(spaced,all,150,1500,true,true,true);
        check(clean.windows().equals(java.util.List.of(new ProfanitySchedule.Window(1000,1300),
                new ProfanitySchedule.Window(1400,1700))), "protect the 100 ms clean word between two targets");
        check(clean.dense() && clean.skipped()==0, "count individual words");
        var unsure=ProfanitySchedule.scan(sentence,all,150,1500,true,true,true);
        check(!unsure.dense() && unsure.windows().isEmpty() && unsure.skipped()==1,
                "never sacrifice clean speech when individual timing is absent");
        var sparse=ProfanitySchedule.scan(doc("<p t=\"1000\" d=\"3000\"><s>hello a b c d e</s>"
                + "<s t=\"950\"> shit</s><s t=\"1210\"> now</s></p>"),all,150,1500,true,true,true);
        check(!sparse.dense() && sparse.timedWords()==2 && sparse.words()==8,
                "two genuine offsets in a sentence do not make a word-timed track");
        check(sparse.windows().equals(java.util.List.of(new ProfanitySchedule.Window(1950,2210))),
                "preserve a measured word inside a sparse transcript");
        var middle = ProfanitySchedule.scan(doc("<p t=\"1000\" d=\"1600\"><s>Jesus</s>"
                + "<s t=\"400\"> and</s><s t=\"650\"> Christ</s><s t=\"1200\"> today</s></p>"),
                all,0,1500,true,true,true);
        check(middle.windows().equals(java.util.List.of(new ProfanitySchedule.Window(1000,1400),
                new ProfanitySchedule.Window(1650,2200))),"keep ordinary words inside separated matches");
        for (String label: new String[]{"[snorts]", "[laughter]", "it", "[ __ ]", "[snorts] we"}) {
            var audioTag=ProfanitySchedule.scan(doc("<p t=\"2000\" d=\"1000\"><s>okay</s>"
                    + "<s t=\"240\"> damn</s><s t=\"260\"> "+label+"</s><s t=\"320\"> we</s></p>"),
                    ProfanityRules.compile(true,false,"","",true),0,1500,true,true,true);
            long stop=audioTag.windows().get(0).end();
            check(stop==(label.equals("it") || label.equals("[snorts] we") ? 2260 : 2320),
                    "sound annotation must never consume following speech "+label);
        }
        System.out.println("PASS: " + checks + " profanity-rule and timing checks");
    }
}
