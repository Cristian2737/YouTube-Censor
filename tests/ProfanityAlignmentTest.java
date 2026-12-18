/* GPL-3.0-or-later. Deterministic two-track tests, no network or episodes. */
package app.morphe.extension.youtube.patches;

import java.io.StringReader;
import java.util.List;
import java.util.regex.Pattern;
import javax.xml.parsers.DocumentBuilderFactory;
import org.xml.sax.InputSource;
import app.morphe.extension.youtube.patches.ProfanitySchedule.Window;

public final class ProfanityAlignmentTest {
    private static int checks;
    private static final Pattern RULES=ProfanityRules.compile(true,false,"","",true);
    private static final String TRANSCRIPT="today we meet the damn little green dragons in the garden";
    private static final String SPEECH="today we meet the dam little green dragons in the garden";

    static void check(boolean ok,String label){
        checks++;if(!ok)throw new AssertionError(label);
    }
    static String manual(String text,int t){
        return "<p t=\""+t+"\" d=\"2200\">"+text+"</p>";
    }
    static String asr(String text,int t){
        String[] w=text.split(" ");
        StringBuilder b=new StringBuilder("<p t=\""+t+"\" d=\""+w.length*200+"\">");
        for(int i=0;i<w.length;i++) b.append("<s t=\"").append(i*200).append("\">").append(i==0?"":" ").append(w[i]).append("</s>");
        return b.append("</p>").toString();
    }
    static ProfanitySchedule.Scan capture(String xml,boolean auto,ProfanityAlignment.Track words)throws Exception{
        var b=DocumentBuilderFactory.newInstance().newDocumentBuilder();
        var doc=b.parse(new InputSource(new StringReader("<timedtext><body>"+xml+"</body></timedtext>")));
        return ProfanitySchedule.scan(doc,RULES,150,1500,true,auto,true,words);
    }
    static ProfanityAlignment.Result pair(String manual,String auto)throws Exception {
        var a=new ProfanityAlignment.Track();var b=new ProfanityAlignment.Track();
        capture(manual,false,a);
        var scan=capture(auto,true,b);
        return ProfanityAlignment.reconcile(a,b,scan.windows());
    }
    public static void main(String[] args)throws Exception{
        var text=manual(TRANSCRIPT,3000);
        var audio=asr(SPEECH,17000);
        var shifted=pair(text,audio);
        check(shifted.matches()==10 && shifted.added()==1,"one substitution found despite 14 second delay");
        check(shifted.windows().equals(List.of(new Window(17800,18000))),"exact ASR interval");
        check(pair(manual(TRANSCRIPT,32000),audio).windows().equals(shifted.windows()),"clock in opposite direction");
        check(pair(manual(TRANSCRIPT.replace("damn","[ __ ]"),3000),audio).windows().equals(shifted.windows()),
                "creator redaction");
        check(pair(text,asr(TRANSCRIPT,17000)).added()==0,"no duplicate");
        var altered=pair(text,asr(SPEECH.replace("dam ",""),17000));
        check(altered.added()==0,"no slot for omitted word");
        check(pair(text,asr(SPEECH.replace("dam ","dam other "),17000)).added()==0,"no guess over two words");
        check(pair(text,asr(SPEECH.replace("dam ","dam dam "),17000)).added()==0,"ambiguous repetition");
        check(pair(text,asr(SPEECH.replace("dam ","[music] "),17000)).added()==0,"nonverbal cue");
        check(pair(text,asr(SPEECH.replace("dam ","a "),17000)).added()==0,"do not mute a clean short article");
        check(pair(text,asr("far from meet the test little green other things different now",17000)).added()==0,"unrelated captions");
        check(pair(text,asr(SPEECH,100000)).added()==0,"outside offset limit");
        check(pair(text,manual(SPEECH,17000)).added()==0,"no second clock");
        check(pair(text,asr(SPEECH,17000).replace("<s t=\"800\"> dam","<s t=\"800\"> dam today")).added()==0,
                "reject grouped slot");
        var keep=pair(manual(TRANSCRIPT+" but hell broke loose",3000),asr(SPEECH+" but hell broke loose",17000));
        check(keep.windows().equals(List.of(new Window(17800,18000),new Window(19400,19600))),"preserve original ASR match");
        var parts=pair(text+manual("come along find that shit below four wooden tables at night",128000),
                audio+asr("come along find that ship below four wooden tables at night",116000));
        check(parts.added()==2 && parts.windows().get(1).equals(new Window(116800,117000)),"local drift at edit point");
        check(pair(manual("hello we saw the damn dam here by a tree",18000),
                asr("hello we saw the dam dam here by a tree",18000)).added()==0,"repeated homophones");
        check(pair(manual("wow just stop damn it",0),asr("wow just stop dam it",0)).added()==0,"insufficient context");
        check(pair(manual("today we meet the damn little green dragons in the garden",17000),
                asr("today we meet the tomato little green dragons in the garden",17000)).added()==0,"contradictory ordinary word");
        System.out.println("PASS: "+checks+" paired-caption checks");
    }
}
