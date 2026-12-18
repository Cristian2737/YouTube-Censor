/* GPL-3.0-or-later. Sample domain protection for individually timed words. */
package app.morphe.extension.youtube.patches;

import android.media.AudioTrack;
import android.os.SystemClock;
import java.nio.ByteBuffer;
import java.util.List;

/** Only handle the player's own PCM16 buffer when its presentation time, format
 * and position are known. No recording permission, storage, or I/O. */
public final class ProfanityAudio {
    private ProfanityAudio() {}
    private static volatile Plan active;
    // The first audio input can precede both the video-ID hook and the
    // caption request. Wait at the input boundary once per cold process,
    // with a hard deadline, without blocking the renderer or UI thread.
    private static volatile boolean firstLookupDone;
    private static volatile long coldDeadline;
    static void finished() { firstLookupDone=true; }
    static boolean waitForFirst(long now, boolean enabled) {
        if (firstLookupDone || active!=null) return false;
        if (!enabled) { finished(); return false; }
        if (coldDeadline==0) coldDeadline=now+5000;
        if (now>=coldDeadline) { finished(); return false; }
        return true;
    }
    public static boolean accept(ByteBuffer data,long us) {
        if (data!=null && data.hasRemaining() && us>=0 && !firstLookupDone) {
            try {
                if (waitForFirst(SystemClock.elapsedRealtime(),
                        coldDeadline!=0 || ProfanityFilterPatch.primeAudio())) return false;
            } catch (RuntimeException ignored) { finished(); }
            finished();
        }
        input(data,us);
        return true;
    }
    private static final ThreadLocal<Sink> THREAD = ThreadLocal.withInitial(Sink::new);

    static final class Plan {
        final long[] edges;
        final long[] anchors;
        final boolean[] measured;
        volatile long clockMs;
        volatile long goodUntil;
        volatile long observedAt;
        volatile int shift;
        Plan(List<ProfanitySchedule.Window> cuts, long[] anchors) {
            this(cuts,anchors,cuts);
        }
        Plan(List<ProfanitySchedule.Window> cuts, long[] anchors,
             List<ProfanitySchedule.Window> original) {
            measured = cuts==original ? null : new boolean[cuts.size()];
            edges = new long[cuts.size()*2];
            this.anchors = anchors;
            int i=0;
            for (ProfanitySchedule.Window w:cuts) {
                if (measured!=null) measured[i/2]=!w.equals(original.get(i/2));
                edges[i++]=w.start();
                edges[i++]=w.end();
            }
        }
    }

    static boolean use(Plan p, long clock) {
        active=p;
        if (p==null) return false;
        finished();
        long now=SystemClock.elapsedRealtime();
        if (clock+80<p.clockMs || clock>p.clockMs+1800) p.goodUntil=0;
        p.clockMs=clock;
        p.observedAt=now;
        return now<p.goodUntil;
    }

    // Only the current input buffer may lend its timestamp to an output write.
    public static void input(ByteBuffer data, long us) {
        Plan p=active;
        if (data==null || p==null) return;
        Sink s=THREAD.get();
        if (s.plan!=p || s.data!=data || s.pts!=us) {
            if (s.plan!=p) s.reset(p);
            s.data=data;
            s.pos=data.position();
            s.pts=us;
        }
    }

    public static int write(AudioTrack track, ByteBuffer data, int size, int mode) {
        Plan p=active;
        if (p==null) return track.write(data,size,mode);
        Sink s=THREAD.get();
        ByteBuffer out=data;
        try {
            out=s.prepare(p,track,data,size);
        } catch (RuntimeException ignored) {
            p.goodUntil=0;
        }
        // Never retry the device call. Preserve partial writes and the exact
        // return value, and don't touch the player's original PCM samples.
        int n=track.write(out,size,mode);
        if (n>0 && data.remaining()==(out==data ? 0 : n)) s.data=null;
        if (out!=data && n>0) data.position(data.position()+n);
        return n;
    }

    static int lower(long[] a, long x) {
        int l=0,h=a.length;
        while(l<h) { int m=(l+h)>>>1; if(a[m]<x) l=m+1; else h=m; }
        return l;
    }
    private static final class Sink {
        Plan plan;
        ByteBuffer data, scratch;
        int pos;
        long pts;
        final Sync sync=new Sync();
        int reported=-1;
        void reset(Plan p) { plan=p; data=null; sync.clear(); reported=-1; }
        void status(int code) {
            if (reported!=code) {
                if (reported<0 || code==1)
                    android.util.Log.i("YTC-Audio","PCM path "+code);
                reported=code;
            }
        }

        ByteBuffer prepare(Plan p,AudioTrack track,ByteBuffer src,int bytes) {
            long now=SystemClock.elapsedRealtime();
            if (plan!=p || pts<0 || src==null || bytes<=0 || bytes>src.remaining()
                    || bytes>524288 || now-p.observedAt>1500) return src;
            int channels=track.getChannelCount(), rate=track.getSampleRate();
            int stride=2*channels;
            if (channels<1 || channels>2 || rate<8000 || rate>96000
                    || track.getAudioFormat()!=2 || bytes%stride!=0) {
                p.goodUntil=0; status(2); return src;
            }
            if (src!=data || src.position()<pos || (src.position()-pos)%stride!=0) {
                p.goodUntil=0; status(3); return src;
            }
            // Round the offset up to the first integer microsecond at or
            // after this frame. A retry must land on the same sample as a
            // single full write even at 44.1 kHz.
            long us=pts+((src.position()-pos)/stride*1000000L+rate-1)/rate;
            // Some ExoPlayer releases start the renderer clock at 10^12 us.
            if (us>=1000000000000L) us-=1000000000000L;
            long diff=us/1000-p.clockMs;
            if ((diff< -150 || diff>2400) && !(p.clockMs==0 && coldDeadline!=0
                    && now<coldDeadline+1200 && us<86400000000L)) {
                p.goodUntil=0; status(diff<0 ? 4 : 5); return src;
            }
            status(1);
            p.goodUntil=now+350;
            int frames=bytes/stride;
            sync.observe(p,src,us,rate,stride,frames);
            // An acoustic correction is already in presentation time. The
            // live shift applies only to other cues. Stop at a measured
            // neighbor instead of encroaching on its reserved clean gap.
            long shifted=us-1000L*p.shift;
            int first=lower(p.edges,Math.floorDiv(Math.min(us,shifted),1000)+1)/2*2;
            long stop=Math.max(us,shifted)+(frames*1000000L+rate-1)/rate;
            if (first>=p.edges.length || 1000*p.edges[first]>=stop) return src;
            if (scratch==null || scratch.capacity()<bytes)
                scratch=ByteBuffer.allocateDirect(Math.max(bytes,16384));
            scratch.clear();
            ByteBuffer read=src.duplicate();
            read.limit(read.position()+bytes);
            scratch.put(read);
            scratch.flip();
            for(int i=first;i<p.edges.length && 1000*p.edges[i]<stop;i+=2) {
                long clock=shifted;
                if (p.measured!=null) {
                    int k=i/2;
                    if (p.measured[k] || (p.shift<0 && k>0 && p.measured[k-1])
                            || (p.shift>0 && k+1<p.measured.length && p.measured[k+1]))
                        clock=us;
                }
                int a=(int)Math.max(0,Math.min(frames,((1000*p.edges[i]-clock)*rate+999999)/1000000));
                int b=(int)Math.max(0,Math.min(frames,((1000*p.edges[i+1]-clock)*rate+999999)/1000000));
                for(int j=a*stride;j<b*stride;j++) scratch.put(j,(byte)0);
            }
            return scratch;
        }
    }

    // Keep only a short history of aggregate amplitude, never a recording.
    // Aggregate onsets over many independently timestamped words. A peak
    // inside a single word cannot expand that word's mute or move its edges.
    private static final class Sync {
        private final double[] rise=new double[41], recent=new double[64];
        private long bin=-1, sum, lastUs=-1;
        private int samples, count;
        void clear() {
            java.util.Arrays.fill(rise,0);
            bin=lastUs=-1; settled=0; count=0; samples=0; sum=0;
        }
        void observe(Plan p,ByteBuffer src,long us,int rate,int stride,int frames) {
            if (p.anchors.length==0) return;
            if (lastUs>=0 && (us<lastUs-40000 || us>lastUs+75000)) {
                clear(); p.shift=0;
            }
            long end=us+frames*1000000L/rate;
            if (end<=lastUs) return;
            int step=Math.max(1,rate/4000);
            for(int i=(int)Math.max(0,(lastUs-us)*rate/1000000);i<frames;i+=step) {
                long t=(us+i*1000000L/rate)/10000;
                if (t!=bin) {
                    if (samples>0) finish(p,bin);
                    bin=t; sum=0; samples=0;
                }
                int j=src.position()+i*stride;
                sum+=Math.abs((src.get(j)&255)+(src.get(j+1)<<8));
                samples++;
            }
            lastUs=end;
        }
        private long settled;
        void finish(Plan p,long b) {
            recent[(int)b&63]=20*Math.log10(10+sum/(double)samples);
            if (settled==0) settled=b+50;
            if (b<settled) return;
            long at=(b-23)*10;
            int k=lower(p.anchors,at);
            if(k>=p.anchors.length || p.anchors[k]>=at+10) return;
            for(int i=0;i<rise.length;i++) {
                double delta=recent[(int)(b-40+i)&63]-recent[(int)(b-46+i)&63];
                rise[i]=rise[i]*0.996+Math.max(-22,Math.min(22,delta));
            }
            if (++count<36 || count%12!=0) return;
            int best=0;
            double peak=0, other=0;
            for(int i=2;i<rise.length-2;i++) {
                double score=(rise[i-1]+rise[i]*2+rise[i+1])/4;
                if (score>peak) { peak=score; best=i; }
            }
            for(int i=2;i<rise.length-2;i++) if(Math.abs(i-best)>6)
                other=Math.max(other,(rise[i-1]+rise[i]*2+rise[i+1])/4);
            if (count<84 && (other>peak*.6 || peak<1.8*count)) return;
            if (peak<1.1*Math.min(count,180) || other>peak*.85 || best<6 || best>36) return;
            int shift=Math.max(-140,Math.min(140,(best-20)*10-45));
            // Freeze the estimate during a cut so its width never changes.
            int edge=lower(p.edges,b*10-220);
            if ((edge&1)==0 && (edge==p.edges.length || p.edges[edge]>b*10+220))
                p.shift=count<=60 ? shift : p.shift+Math.max(-10,Math.min(10,shift-p.shift));
        }
    }
}
