/* GPL-3.0-or-later. Local, monotone reconciliation of two same-language tracks. */
package app.morphe.extension.youtube.patches;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import app.morphe.extension.youtube.patches.ProfanitySchedule.Window;

/**
 * Automatic speech recognition supplies the clock. Creator text can recover
 * missed matches, but cannot lengthen a timed cut into the following word.
 * No DOMs, request URLs, credentials or audio are kept here.
 */
final class ProfanityAlignment {
    private ProfanityAlignment() {}
    private static final int LIMIT = 60000;
    private static final long BLOCK = 30000, MAX_SHIFT = 60000, SLACK = 2200;
    private static final Pattern TOKEN = Pattern.compile(
            "\\[[^\\]\\r\\n]{1,100}\\]|[\\p{L}\\p{N}][\\p{L}\\p{N}\\p{M}'’]*");
    private static final Pattern REDACTION = Pattern.compile("\\[[\\s\\p{Z}]*_{2,}[\\s\\p{Z}]*\\]");
    private record Word(String key, int left, int right, long time, long start, long end, boolean timed) {}
    private record Span(int first,int last) {}
    record Result(List<Window> windows,int matches,int added) {}

    static final class Track {
        private final ArrayList<Word> words = new ArrayList<>();
        private final ArrayList<Span> targets = new ArrayList<>();
        private boolean invalid;

        void read(CharSequence text, List<ProfanitySchedule.Piece> pieces) {
            int part=0;
            Matcher m=TOKEN.matcher(text);
            while (m.find()) {
                if(words.size()>=LIMIT || m.end()-m.start()>160) {invalid=true;return;}
                while(part<pieces.size() && pieces.get(part).charEnd()<=m.start()) part++;
                if(part==pieces.size()) break;
                var p=pieces.get(part);
                String raw=m.group();
                boolean bracket=raw.startsWith("[");
                String key=bracket ? (REDACTION.matcher(raw).matches() ? "_" : "") :
                        Normalizer.normalize(raw,Normalizer.Form.NFKC).toLowerCase(Locale.ROOT)
                                .replace("'","").replace("’","");
                boolean timed=p.anchoredWord() && m.end()<=p.charEnd() && p.timeEnd()>p.timeStart();
                long time=p.timeStart();
                // This estimate only narrows the search. Never mute on it.
                if(!timed) time+=Math.min(12000L,p.timeEnd()-time)*(m.start()-p.charStart())
                        /Math.max(1,p.charEnd()-p.charStart());
                if(time<0 || time>604800000L || (!words.isEmpty() && time<words.get(words.size()-1).time()-2200))
                    {invalid=true;return;}
                words.add(new Word(key,m.start(),m.end(),time,p.timeStart(),p.timeEnd(),timed));
            }
        }

        void target(CharSequence text,int a,int b) {
            if(invalid || words.isEmpty()) return;
            int lo=0,hi=words.size();
            while(lo<hi) {
                int m=(lo+hi)>>>1;
                if(words.get(m).right()<=a) lo=m+1; else hi=m;
            }
            if(lo>=words.size() || words.get(lo).left()>=b) return;
            int end=lo;
            while(end+1<words.size() && words.get(end+1).left()<b) end++;
            if(end-lo>12) return;
            Word first=words.get(lo),last=words.get(end);
            if(a>first.left() && !ProfanitySchedule.decoration(text,first.left(),a)) return;
            if(b<last.right() && !ProfanitySchedule.decoration(text,b,last.right())) return;
            targets.add(new Span(lo,end));
        }

        boolean viable(){ return !invalid && words.size()>=6; }
        boolean hasTargets(){return !targets.isEmpty();}
        int size(){return words.size();}
    }

    private static boolean spoken(Word w) {return !w.key().isEmpty() && !w.key().equals("_");}

    // Unique phrases vote for the offset in each 30-second block. Use the
    // median of the surrounding blocks so a cut or clock drift can be local.
    private record Phrase(String a,String b,String c) {}
    private static Phrase phrase(List<Word> w,int i) {
        if(i==0 || i+1>=w.size() || !spoken(w.get(i-1)) || !spoken(w.get(i)) || !spoken(w.get(i+1)))
            return null;
        return new Phrase(w.get(i-1).key(),w.get(i).key(),w.get(i+1).key());
    }
    private static Map<Integer,Long> shifts(List<Word> written,List<Word> audio) {
        Map<Phrase,Integer> index=new HashMap<>();
        for(int j=1;j<audio.size()-1;j++) {
            Phrase key=phrase(audio,j);
            if(key!=null) index.merge(key,j,(a,b)->-1);
        }
        Map<Integer,List<Long>> votes=new HashMap<>();
        for(int i=1;i<written.size()-1;i++) {
            Integer j=index.get(phrase(written,i));
            if(j==null || j<0)continue;
            long t=written.get(i).time(), lag=audio.get(j).time()-t;
            if(Math.abs(lag)>MAX_SHIFT)continue;
            int bin=(int)(t/BLOCK);
            for(int b=bin-1;b<=bin+1;b++) votes.computeIfAbsent(b,k->new ArrayList<>()).add(lag);
        }
        Map<Integer,Long> result=new HashMap<>();
        for(var e:votes.entrySet()){
            List<Long> list=e.getValue();
            if(list.size()<3)continue;
            Collections.sort(list);
            long mid=list.get(list.size()/2);
            if(list.get(3*list.size()/4)-list.get(list.size()/4)<=2400)
                result.put(e.getKey(),mid);
        }
        return result;
    }

    private static boolean equal(List<Word> a,int i,List<Word> b,int j) {
        return i>=0 && j>=0 && i<a.size() && j<b.size() && spoken(a.get(i))
                && a.get(i).key().equals(b.get(j).key());
    }
    // Prefer nearby context over raw clock distance. Tied repeats are left
    // unresolved unless the sequence between two anchors has a unique fit.
    private static int choose(List<Word> a,int i,List<Word> b,int from,long predicted) {
        int best=-1,score=-1,seen=0;
        for(int j=from;j<b.size() && b.get(j).time()<=predicted+SLACK && seen++<96;j++){
            if(!equal(a,i,b,j) || Math.abs(b.get(j).time()-predicted)>SLACK)continue;
            int s=0;
            for(int d=1;d<=2;d++){
                if(equal(a,i-d,b,j-d)) s+=3-d;
                if(equal(a,i+d,b,j+d)) s+=3-d;
            }
            if(s>score){best=j;score=s;}
            else if(s==score)best=-1;
        }
        return best;
    }
    private static boolean repeated(List<Word> a,int i) {
        for(int k=1;k<=3;k++) if(equal(a,i,a,i-k) || equal(a,i,a,i+k))return true;
        return false;
    }
    // A single aligned gap may also be an edit or paraphrase. Require a
    // near spelling (dam/damn, ship/shit) or an explicit YouTube mask.
    private static boolean plausible(String written,String heard) {
        if (written.equals("_") || heard.equals("_")) return true;
        int n=written.length(),m=heard.length();
        if (Math.min(n,m)<3 || Math.max(n,m)>40) return false;
        int limit=Math.min(n,m)>=6 ? 2 : 1;
        if(Math.abs(n-m)>limit || (written.charAt(0)!=heard.charAt(0)
                && written.charAt(n-1)!=heard.charAt(m-1)))return false;
        int[] row=new int[m+1];
        for(int j=0;j<=m;j++)row[j]=j;
        for(int i=1;i<=n;i++){
            int diagonal=row[0];
            row[0]=i;
            for(int j=1;j<=m;j++){
                int old=row[j];
                row[j]=Math.min(Math.min(old,row[j-1])+1,diagonal+
                        (written.charAt(i-1)==heard.charAt(j-1)?0:1));
                diagonal=old;
            }
        }
        return row[m]<=limit;
    }

    private static boolean supported(int[] map,int i,int j) {
        return i>=2 && i+2<map.length && j>=2 && map[i-2]==j-2 && map[i-1]==j-1
                && map[i+1]==j+1 && map[i+2]==j+2;
    }
    static Result reconcile(Track creator,Track automatic,List<Window> original) {
        Result none=new Result(original,0,0);
        if(creator==null || automatic==null || !creator.viable() || !automatic.viable())return none;
        List<Word> a=creator.words,b=automatic.words;
        if(Math.min(a.size(),b.size())*5L<3L*Math.max(a.size(),b.size()))return none;
        Map<Integer,Long> lag=shifts(a,b);
        int[] map=new int[a.size()];
        Arrays.fill(map,-1);
        int matched=0,last=-1;
        for(int i=0;i<a.size();i++) {
            Word w=a.get(i);
            if(!spoken(w))continue;
            long predicted=w.time()+lag.getOrDefault((int)(w.time()/BLOCK),0L);
            int lo=last+1,hi=b.size();
            while(lo<hi){
                int m=(lo+hi)>>>1;
                if(b.get(m).time()<predicted-SLACK) lo=m+1; else hi=m;
            }
            int j=choose(a,i,b,lo,predicted);
            if(j<0)continue;
            if((repeated(a,i) || repeated(b,j)) &&
                    !(equal(a,i-1,b,j-1) && equal(a,i+1,b,j+1)))continue;
            map[i]=j;last=j;matched++;
        }
        if(matched<5 || matched*5L<3L*Math.max(a.size(),b.size()))return none;
        ArrayList<Window> extra=new ArrayList<>();
        for(Span target:creator.targets) {
            int first=-1,lastIndex=-1;
            boolean safe=true;
            for(int i=target.first();i<=target.last();i++){
                int j=map[i];
                if(j<0) {
                    // One ASR substitution, bounded by two verbatim words
                    // on each side. Never guess across an insertion or repeat.
                    j=i==0 ? -1 : map[i-1]+1;
                    if(!supported(map,i,j) || j>=b.size() || repeated(a,i) || repeated(b,j)
                            || a.get(i).key().isEmpty() || b.get(j).key().isEmpty()
                            || !plausible(a.get(i).key(),b.get(j).key())
                            || b.get(j).end()-b.get(j).start()>900
                            || b.get(j+1).start()-b.get(j-1).end()>1000
                            || b.get(j).start()<b.get(j-1).end()
                            || b.get(j).end()>b.get(j+1).start()) { safe=false; break; }
                }
                Word slot=b.get(j);
                if(!slot.timed() || slot.key().isEmpty() || (lastIndex>=0 && (j!=lastIndex+1
                        || slot.start()!=b.get(lastIndex).end()))) {safe=false;break;}
                if(first<0)first=j;
                lastIndex=j;
            }
            if(!safe || first<0)continue;
            long x=b.get(first).start(),y=b.get(lastIndex).end();
            if(x>=y || y-x>3000)continue;
            int lo=0,hi=original.size();
            while(lo<hi){
                int m=(lo+hi)>>>1;
                if(original.get(m).end()<=x)lo=m+1;else hi=m;
            }
            if(lo<original.size() && original.get(lo).start()<y)continue;
            if(!extra.isEmpty() && extra.get(extra.size()-1).end()>x)continue;
            extra.add(new Window(x,y));
        }
        if(extra.isEmpty())return new Result(original,matched,0);
        var merged=new ArrayList<>(original);
        merged.addAll(extra);
        merged.sort(Comparator.comparingLong(Window::start));
        return new Result(Collections.unmodifiableList(merged),matched,extra.size());
    }
}
