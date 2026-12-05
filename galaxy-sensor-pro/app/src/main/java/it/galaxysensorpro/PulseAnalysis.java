package it.galaxysensorpro;

import java.util.ArrayList;
import java.util.Arrays;

/** Experimental optical pulse analysis, no medical calibration. */
public final class PulseAnalysis {
    public static final int FS=50;
    public static final class Result {
        public float[] waveform=new float[0];
        public double bpm=Double.NaN, interval=Double.NaN, rmssd=Double.NaN, perfusion=Double.NaN;
        public double correlation=Double.NaN, hz=Double.NaN;
        public int beats;
        public long windowStartNs,windowEndNs;
        public String state="Dati insufficienti";
    }
    public static Result analyze(long[] ts,float[] raw) {
        Result best=new Result();
        int n=Math.min(ts.length,raw.length);
        if(n<100)return best;
        long end=ts[n-1];
        // Evaluate recent 10–16 s windows independently; no stitching across contact changes.
        // Search latest 24 seconds, prefer recent coherent windows.
        for(int offset=0;offset<=4;offset+=2){
            long b=end-offset*1_000_000_000L;
            int stop=n;while(stop>0&&ts[stop-1]>b)stop--;
            for(int seconds:new int[]{12,10,16,24}){
                long a=b-seconds*1_000_000_000L;
                int start=0;while(start<stop&&ts[start]<a)start++;
                if(stop-start<100||ts[stop-1]-ts[start]<9_900_000_000L)continue;
                Result candidate=analyzeWindow(Arrays.copyOfRange(ts,start,stop),Arrays.copyOfRange(raw,start,stop));
                if(offset==0&&best.waveform.length==0)best=candidate;
                if(Double.isFinite(candidate.bpm)){
                    candidate.windowEndNs=ts[stop-1];
                    candidate.windowStartNs=ts[start];
                    if(!Double.isFinite(best.bpm)||candidate.correlation-offset*.025>best.correlation-(end-best.windowEndNs)/1e9*.025)best=candidate;
                }
            }
        }
        if(!Double.isFinite(best.bpm)&&best.waveform.length==0)best=analyzeWindow(ts,raw);
        if(!Double.isFinite(best.bpm)){
            int a=0;while(a<n-1&&end-ts[a]>14_000_000_000L)a++;
            Result candidate=analyzeWindow(Arrays.copyOfRange(ts,a,n),Arrays.copyOfRange(raw,a,n));
            Result spectral=spectralFallback(candidate);
            if(Double.isFinite(spectral.bpm))best=spectral;
        }
        return best;
    }
    private static Result analyzeWindow(long[] ts,float[] raw) {
        Result r=new Result();
        int n=Math.min(ts.length,raw.length);
        if(n<100)return r;
        for(int i=1;i<n;i++)if(ts[i]<=ts[i-1]){r.state="Timestamp non monotoni";return r;}
        double duration=(ts[n-1]-ts[0])/1e9;
        if(duration<=0)return r;
        r.hz=(n-1)/duration;
        if(r.hz<15){r.state="Campionamento insufficiente";return r;}
        int start=0;
        while(start<n-1 && ts[n-1]-ts[start]>30_000_000_000L)start++;
        int len=(int)((ts[n-1]-ts[start])/(1e9/FS))+1;
        if(len<FS*9.9)return r;
        double[] x=new double[len];
        int j=start;long maxgap=0;double dc=0;int clipped=0;
        for(int k=0;k<len;k++){
            long t=ts[start]+k*20_000_000L;
            while(j+1<n-1&&ts[j+1]<t)j++;
            long gap=ts[j+1]-ts[j];maxgap=Math.max(maxgap,gap);
            if(Float.isNaN(raw[j])||Float.isInfinite(raw[j])||Float.isNaN(raw[j+1])||Float.isInfinite(raw[j+1])){r.state="Campioni non validi";return r;}
            double a=(t-ts[j])/(double)gap;
            x[k]=raw[j]+a*(raw[j+1]-raw[j]);dc+=x[k];
            if(x[k]<=0||x[k]>=524287)clipped++;
        }
        dc/=len;
        r.windowStartNs=ts[start];r.windowEndNs=ts[n-1];
        double[] sortedRaw=x.clone();Arrays.sort(sortedRaw);
        double median=sortedRaw[len/2];
        if(median<100||clipped>0){r.state="Contatto assente o saturazione";return r;}
        for(int k=1;k<len;k++)if(Math.abs(x[k]-x[k-1])>Math.max(1500,median*.018)){
            r.state="Contatto instabile (salto ottico)";return r;
        }
        if(maxgap>200_000_000L||clipped>len*.05){r.state="Interruzioni o saturazione ottica";return r;}
        // Centered moving average subtracts baseline; short average attenuates noise.
        double[] sum=new double[len+1],y=new double[len],z=new double[len];
        for(int i=0;i<len;i++)sum[i+1]=sum[i]+x[i];
        for(int i=0;i<len;i++){int a=Math.max(0,i-50),b=Math.min(len,i+51);y[i]=x[i]-(sum[b]-sum[a])/(b-a);}
        double ss=0;
        r.waveform=new float[len];
        for(int i=0;i<len;i++){
            int a=Math.max(0,i-2),b=Math.min(len-1,i+2);double q=0;
            for(int k=a;k<=b;k++)q+=y[k];
            z[i]=q/(b-a+1);r.waveform[i]=(float)z[i];ss+=z[i]*z[i];
        }
        double rms=Math.sqrt(ss/len);
        if(rms<2||Math.abs(dc)<1){r.state="Segnale piatto";return r;}
        int lo=15,hi=100,trim=30;
        double[] ac=new double[hi+1];double best=-1;int lag=0;
        for(int l=lo;l<=hi;l++){
            double ab=0,aa=0,bb=0;
            for(int i=trim;i<len-trim-l;i++){double a=z[i],b=z[i+l];ab+=a*b;aa+=a*a;bb+=b*b;}
            ac[l]=aa>0&&bb>0?ab/Math.sqrt(aa*bb):0;
            if(l>lo&&ac[l-1]>=ac[l]&&(l==lo+1||ac[l-1]>=ac[l-2])&&l-1>lo&&ac[l-1]>best){best=ac[l-1];lag=l-1;}
        }
        // Prefer earliest strong local maximum to avoid a multiple of the pulse period.
        for(int l=lo+1;l<hi;l++)if(ac[l]>=ac[l-1]&&ac[l]>=ac[l+1]&&ac[l]>=Math.max(.48,best*.86)){lag=l;break;}
        if(lag==0){r.state="Nessun massimo periodico";return r;}
        r.correlation=ac[lag];
        if(r.correlation<.48||lag==lo||lag==hi){r.state="Periodicità debole o fuori intervallo";return r;}
        double refined=lag;
        double den=ac[lag-1]-2*ac[lag]+ac[lag+1];
        if(Math.abs(den)>1e-8)refined+=Math.max(-.5,Math.min(.5,.5*(ac[lag-1]-ac[lag+1])/den));
        // Peak-to-peak intervals must agree with the correlation estimate.
        ArrayList<Integer> peaks=new ArrayList<>();
        int refractory=Math.max(10,(int)(lag*.55));
        for(int i=trim+1;i<len-trim-1;i++){
            if(z[i]<.15*rms||z[i]<z[i-1]||z[i]<=z[i+1])continue;
            if(peaks.isEmpty()||i-peaks.get(peaks.size()-1)>=refractory)peaks.add(i);
            else if(z[i]>z[peaks.get(peaks.size()-1)])peaks.set(peaks.size()-1,i);
        }
        ArrayList<Double> intervals=new ArrayList<>();int bad=0;
        for(int i=1;i<peaks.size();i++){
            int d=peaks.get(i)-peaks.get(i-1);
            if(d>=.75*refined&&d<=1.25*refined)intervals.add(d*1000.0/FS);else bad++;
        }
        if(intervals.size()<4 || bad>Math.max(1,intervals.size()/3)){r.state="Picchi non coerenti";return r;}
        double[] v=new double[intervals.size()];for(int i=0;i<v.length;i++)v[i]=intervals.get(i);
        double[] sorted=v.clone();Arrays.sort(sorted);double med=sorted[sorted.length/2];
        double estimate=60*FS/refined;
        if(Math.abs(60000/med-estimate)>estimate*.12){r.state="Stima non coerente";return r;}
        r.bpm=estimate;r.interval=1000*refined/FS;r.beats=peaks.size();
        // PRV only if all intervals accepted and at least 20 seconds of usable signal.
        if(bad==0&&duration>=20&&v.length>=10){
            double sq=0;for(int i=1;i<v.length;i++){double d=v[i]-v[i-1];sq+=d*d;}
            r.rmssd=Math.sqrt(sq/(v.length-1));
        }
        r.perfusion=100*rms/Math.abs(dc);
        r.state="Periodicità ottica rilevata";
        return r;
    }

    private static double[] spectrum(float[] x,int start,int end){
        int n=end-start;double[] p=new double[65];if(n<200)return p;
        double mean=0;for(int i=start;i<end;i++)mean+=x[i];mean/=n;
        double[] a=new double[n];
        for(int i=0;i<n;i++)a[i]=(x[start+i]-mean)*(.5-.5*Math.cos(2*Math.PI*i/(n-1)));
        for(int k=0;k<p.length;k++){
            double f=.5+.05*k,theta=2*Math.PI*f/FS,co=2*Math.cos(theta),q0=0,q1=0,q2=0;
            for(double v:a){q0=v+co*q1-q2;q2=q1;q1=q0;}
            p[k]=Math.max(0,q1*q1+q2*q2-co*q1*q2);
        }return p;
    }
    private static int strongest(double[] p){int k=0;for(int i=1;i<p.length;i++)if(p[i]>p[k])k=i;return k;}
    private static Result spectralFallback(Result r){
        if(Double.isFinite(r.bpm)||r.waveform.length<600||"Segnale piatto".equals(r.state))return r;
        float[] z=r.waveform;int begin=25,end=z.length-25,mid=(begin+end)/2;
        double[] p=spectrum(z,begin,end);int k=strongest(p);
        if(k<2||k>=p.length-2)return r;
        double total=0,local=0;for(int i=0;i<p.length;i++){total+=p[i];if(Math.abs(i-k)<=2)local+=p[i];}
        if(total<=0||local/total<.65)return r;
        int k1=strongest(spectrum(z,begin,mid)),k2=strongest(spectrum(z,mid,end));
        if(Math.abs(k1-k)>2||Math.abs(k2-k)>2)return r;
        double den=p[k-1]-2*p[k]+p[k+1],fraction=0;
        if(Math.abs(den)>1e-12)fraction=Math.max(-.5,Math.min(.5,.5*(p[k-1]-p[k+1])/den));
        double hz=.5+.05*(k+fraction);int lag=(int)Math.round(FS/hz);
        double ab=0,aa=0,bb=0;for(int i=begin;i<end-lag;i++){double a=z[i],b=z[i+lag];ab+=a*b;aa+=a*a;bb+=b*b;}
        double corr=aa>0&&bb>0?ab/Math.sqrt(aa*bb):0;
        if(corr<.65)return r;
        r.bpm=60*hz;r.interval=1000/hz;r.correlation=corr;r.state="Stima spettrale concordante (sperimentale)";
        // No peak-derived RMSSD or ratio-of-ratios from this fallback.
        r.rmssd=Double.NaN;r.perfusion=Double.NaN;return r;
    }

    public static final class OpticalPair {
        public double ratio=Double.NaN,redACDC=Double.NaN,irACDC=Double.NaN,coherence=Double.NaN,bpm=Double.NaN;
        public long endNs;public float[] redWave=new float[0],irWave=new float[0];
        public String state="Dati sincronizzati insufficienti";
    }
    private static float[] interpolate(long[] t,float[] x,long[] grid){
        if(t.length<2||t.length!=x.length||t[0]>grid[0]||t[t.length-1]<grid[grid.length-1])return null;
        for(int i=1;i<t.length;i++)if(t[i]<=t[i-1])return null;
        for(int i=0;i<t.length;i++)if(t[i]>=grid[0]&&t[i]<=grid[grid.length-1]&&(x[i]<=0||x[i]>=524287||Float.isNaN(x[i])||Float.isInfinite(x[i])))return null;
        float[] out=new float[grid.length];int j=0;
        for(int i=0;i<grid.length;i++){
            while(j+1<t.length-1&&t[j+1]<grid[i])j++;
            long gap=t[j+1]-t[j];
            if(gap<=0||gap>200_000_000L||Float.isNaN(x[j])||Float.isNaN(x[j+1])||Float.isInfinite(x[j])||Float.isInfinite(x[j+1]))return null;
            out[i]=(float)(x[j]+(x[j+1]-x[j])*(grid[i]-t[j])/(double)gap);
        }
        return out;
    }
    private static double acdc(float[] raw,float[] wave){
        double dc=0,s=0;for(float x:raw)dc+=x;for(float x:wave)s+=x*x;
        return dc>0&&wave.length>0?100*Math.sqrt(s/wave.length)/(dc/raw.length):Double.NaN;
    }
    public static OpticalPair opticalPair(long[] tr,float[] xr,long[] ti,float[] xi){
        OpticalPair p=new OpticalPair();
        if(tr.length<2||ti.length<2)return p;
        long end=Math.min(tr[tr.length-1],ti[ti.length-1]);p.endNs=end;
        if(Math.abs(tr[tr.length-1]-ti[ti.length-1])>200_000_000L){p.state="Flussi non contemporanei o fermi";return p;}
        long start=end-14_000_000_000L;
        if(Math.max(tr[0],ti[0])>start)return p;
        long[] grid=new long[701];for(int i=0;i<grid.length;i++)grid[i]=start+i*20_000_000L;
        float[] red=interpolate(tr,xr,grid),ir=interpolate(ti,xi,grid);
        if(red==null||ir==null){p.state="Timestamp o continuità non coerenti";return p;}
        Result a=spectralFallback(analyzeWindow(grid,red)),b=spectralFallback(analyzeWindow(grid,ir));
        if(!Double.isFinite(a.bpm)||!Double.isFinite(b.bpm)||Math.abs(a.bpm-b.bpm)>5||a.waveform.length!=b.waveform.length){p.state="Periodicità RED/IR non concordante";return p;}
        double ab=0,aa=0,bb=0;for(int i=50;i<a.waveform.length-50;i++){double x=a.waveform[i],y=b.waveform[i];ab+=x*y;aa+=x*x;bb+=y*y;}
        p.coherence=aa>0&&bb>0?ab/Math.sqrt(aa*bb):Double.NaN;
        if(!Double.isFinite(p.coherence)||p.coherence<.65){p.state="Forme d'onda RED/IR poco coerenti";return p;}
        p.redACDC=acdc(red,a.waveform);p.irACDC=acdc(ir,b.waveform);
        if(!Double.isFinite(p.redACDC)||!Double.isFinite(p.irACDC)||p.irACDC<=0){p.state="Rapporto non calcolabile";return p;}
        p.ratio=p.redACDC/p.irACDC;p.bpm=(a.bpm+b.bpm)/2;p.redWave=a.waveform;p.irWave=b.waveform;p.state="Rapporto ottico su finestra comune, non SpO2";return p;
    }


    public static final class PairTrend {
        public OpticalPair latest;
        public double medianR=Double.NaN,spreadPct=Double.NaN;
        public int accepted,available;
        public boolean stable;
        public String state="Dati insufficienti";
    }
    private static int before(long[] a,long end){int lo=0,hi=a.length;while(lo<hi){int m=(lo+hi)/2;if(a[m]<=end)lo=m+1;else hi=m;}return lo;}
    public static PairTrend pairTrend(long[] tr,float[] xr,long[] ti,float[] xi){
        PairTrend s=new PairTrend();s.latest=opticalPair(tr,xr,ti,xi);s.state=s.latest.state;
        if(!Double.isFinite(s.latest.ratio))return s; // Never hide a newly failed window.
        long end=s.latest.endNs;
        double[] ratios=new double[4];
        for(int k=0;k<4;k++){
            long e=end-k*4_000_000_000L;int nr=before(tr,e),ni=before(ti,e);
            if(nr<2||ni<2||e-Math.max(tr[0],ti[0])<14_000_000_000L)continue;
            s.available++;
            OpticalPair p=k==0?s.latest:opticalPair(Arrays.copyOf(tr,nr),Arrays.copyOf(xr,nr),Arrays.copyOf(ti,ni),Arrays.copyOf(xi,ni));
            if(!Double.isFinite(p.ratio)||p.coherence<.85)continue;
            ratios[s.accepted++]=p.ratio;
        }
        if(s.accepted==0){s.state="Coerenza insufficiente per confronto";return s;}
        Arrays.sort(ratios,0,s.accepted);
        s.medianR=s.accepted%2==1?ratios[s.accepted/2]:(ratios[s.accepted/2]+ratios[s.accepted/2-1])/2;
        s.spreadPct=100*(ratios[s.accepted-1]-ratios[0])/s.medianR;
        s.stable=s.accepted>=3&&s.accepted==s.available&&s.spreadPct<=15&&s.latest.coherence>=.85;
        s.state=s.stable?"Rapporto ottico stabile (criterio sperimentale)":"Rapporto provvisorio; attendi finestre coerenti";
        return s;
    }
    public static final class Shape {
        public double riseMs=Double.NaN,widthMs=Double.NaN,amplitude=Double.NaN;
        public int cycles;
    }
    // Descriptors of the FILTERED optical waveform, not vascular transit time or pressure.
    public static Shape shape(float[] x,double bpm){
        Shape out=new Shape();if(x.length<500||!Double.isFinite(bpm)||bpm<30||bpm>200)return out;
        int period=(int)Math.round(60*FS/bpm);int minGap=(int)(period*.65);
        ArrayList<Integer> peaks=new ArrayList<>();
        for(int i=50;i<x.length-50;i++)if(x[i]>x[i-1]&&x[i]>=x[i+1]){
            if(peaks.isEmpty()||i-peaks.get(peaks.size()-1)>=minGap)peaks.add(i);
            else if(x[i]>x[peaks.get(peaks.size()-1)])peaks.set(peaks.size()-1,i);
        }
        ArrayList<Double> rise=new ArrayList<>(),width=new ArrayList<>(),amp=new ArrayList<>();
        for(int i=1;i<peaks.size()-1;i++){
            int p=peaks.get(i),prev=peaks.get(i-1),next=peaks.get(i+1);
            if(p-prev<period*.75||p-prev>period*1.25||next-p<period*.75||next-p>period*1.25)continue;
            int lo=prev,hi=p;for(int k=prev;k<p;k++)if(x[k]<x[lo])lo=k;
            int right=p;for(int k=p;k<next;k++)if(x[k]<x[right])right=k;
            double amplitude=x[p]-x[lo];if(amplitude<=2||right<=p)continue;
            double half=x[lo]+amplitude/2;
            while(hi>lo&&x[hi]>half)hi--;
            int end=p;while(end<right&&x[end]>half)end++;
            if(end==right&&x[end]>half)continue;
            rise.add((p-lo)*1000.0/FS);width.add((end-hi)*1000.0/FS);amp.add(amplitude);
        }
        out.cycles=rise.size();if(out.cycles>=5){out.riseMs=median(rise);out.widthMs=median(width);out.amplitude=median(amp);}
        return out;
    }
    private static double median(ArrayList<Double> values){java.util.Collections.sort(values);int n=values.size();return n%2==1?values.get(n/2):(values.get(n/2-1)+values.get(n/2))/2;}
    public static void main(String[] args) throws Exception {
        int n=1500;long[] t=new long[n];float[] x=new float[n];
        for(int i=0;i<n;i++){t[i]=i*20_000_000L;x[i]=(float)(300000+900*Math.sin(2*Math.PI*1.2*i/50.0)+i*.3);}
        Result r=analyze(t,x);
        if(!Double.isFinite(r.bpm)||Math.abs(r.bpm-72)>2)throw new AssertionError("Synthetic pulse: "+r.bpm+" "+r.state);
        float[] ir=new float[n];for(int i=0;i<n;i++)ir[i]=x[i]*.5f+150000;
        OpticalPair pair=opticalPair(t,x,t,ir);
        if(!Double.isFinite(pair.ratio)||Math.abs(pair.ratio-2)>0.08)throw new AssertionError("Optical ratio synthetic "+pair.ratio+" "+pair.state);
        PairTrend trend=pairTrend(t,x,t,ir);
        if(!trend.stable||Math.abs(trend.medianR-2)>0.08)throw new AssertionError("Trend "+trend.state+" "+trend.medianR);
        Shape shape=shape(pair.irWave,pair.bpm);if(shape.cycles<5||!Double.isFinite(shape.riseMs))throw new AssertionError("Shape synthetic");
        float[] clipped=x.clone();clipped[n-10]=524287;if(Double.isFinite(pairTrend(t,clipped,t,ir).latest.ratio))throw new AssertionError("Clipping accepted");
        Arrays.fill(x,300000);if(Double.isFinite(analyze(t,x).bpm))throw new AssertionError("Flat signal accepted");
        if(Double.isFinite(opticalPair(t,x,t,ir).ratio))throw new AssertionError("Flat optical pair accepted");
        t[500]=t[499];if(Double.isFinite(analyze(t,x).bpm))throw new AssertionError("Invalid timestamp accepted");
        System.out.println("PulseAnalysis synthetic tests PASS (72 bpm, flat, timestamp, optical pair, trend, shape, clipping)");
        for(String filename:args){
            ArrayList<Long> tl=new ArrayList<>();ArrayList<Float> xl=new ArrayList<>();
            try(java.io.BufferedReader in=new java.io.BufferedReader(new java.io.FileReader(filename))){
                in.readLine();String line;while((line=in.readLine())!=null){String[] s=line.split(",");tl.add(Long.parseLong(s[0]));xl.add(Float.parseFloat(s[5].split(";")[0]));}
            }
            long[] tt=new long[tl.size()];float[] xx=new float[xl.size()];for(int i=0;i<tt.length;i++){tt[i]=tl.get(i);xx[i]=xl.get(i);}
            Result a=analyze(tt,xx);System.out.println(filename+" n="+tt.length+" hz="+a.hz+" bpm="+a.bpm+" corr="+a.correlation+" rmssd="+a.rmssd+" state="+a.state);
        }
    }
}