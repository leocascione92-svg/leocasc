package it.galaxysensorpro;
import java.util.*;

/** Independent research estimator. No SpO2/BP conversion or proprietary coefficients. */
public final class BeatLab {
    static final int FS=100, N=1401, BINS=40;
    static final long DT=10000000L;
    public static final class Result {
        public double ratio=Double.NaN,madPct=Double.NaN,template=Double.NaN,bpm=Double.NaN,redMod=Double.NaN,irMod=Double.NaN,riseMs=Double.NaN,widthMs=Double.NaN,area=Double.NaN;
        public int accepted,total;public long endNs;
        public String state="Dati insufficienti";
    }
    private static double med(double[] a){if(a.length==0)return Double.NaN;double[] b=a.clone();Arrays.sort(b);return b.length%2==1?b[b.length/2]:(b[b.length/2-1]+b[b.length/2])/2;}
    private static double medList(ArrayList<Double> a){double[] v=new double[a.size()];for(int i=0;i<v.length;i++)v[i]=a.get(i);return med(v);}
    private static double[] resample(long[] t,float[] x,long end){
        if(t.length<2||t.length!=x.length)return null;
        long start=end-(N-1)*DT;
        if(t[0]>start||t[t.length-1]<end)return null;
        for(int i=0;i<t.length;i++){
            if(i>0&&t[i]<=t[i-1])return null;
            if(t[i]>=start-DT&&t[i]<=end+DT&&((Float.isNaN(x[i])||Float.isInfinite(x[i]))||x[i]<=0||x[i]>=524287))return null;
        }
        double[] a=new double[N];int j=0;
        for(int k=0;k<N;k++){
            long now=start+k*DT;while(j+1<t.length-1&&t[j+1]<now)j++;
            long gap=t[j+1]-t[j];if(gap<=0||gap>50000000L)return null;
            a[k]=x[j]+(x[j+1]-x[j])*(now-t[j])/(double)gap;
            if(!Double.isFinite(a[k])||a[k]<=0||a[k]>=524287)return null;
        }
        return a;
    }
    private static double[] avg(double[] x,int radius){
        double[] s=new double[x.length+1],y=new double[x.length];
        for(int i=0;i<x.length;i++)s[i+1]=s[i]+x[i];
        for(int i=0;i<x.length;i++){int a=Math.max(0,i-radius),b=Math.min(x.length,i+radius+1);y[i]=(s[b]-s[a])/(b-a);}
        return y;
    }
    private static double[] filtered(double[] raw){
        double[] y=avg(raw,2),base=avg(y,100);
        for(int i=0;i<y.length;i++)y[i]-=base[i];return y;
    }
    private static double corr(double[] a,double[] b){
        double ma=0,mb=0;for(int i=0;i<a.length;i++){ma+=a[i];mb+=b[i];}ma/=a.length;mb/=a.length;
        double aa=0,bb=0,ab=0;for(int i=0;i<a.length;i++){double x=a[i]-ma,y=b[i]-mb;aa+=x*x;bb+=y*y;ab+=x*y;}
        return aa>0&&bb>0?ab/Math.sqrt(aa*bb):0;
    }
    private static double[] shape(double[] y,int a,int b){
        double[] z=new double[BINS];
        for(int k=0;k<BINS;k++){double t=a+(b-a)*k/(double)(BINS-1);int i=(int)t;z[k]=i>=b?y[b]:y[i]+(y[i+1]-y[i])*(t-i);}
        double lo=Double.POSITIVE_INFINITY,hi=Double.NEGATIVE_INFINITY;for(double v:z){lo=Math.min(lo,v);hi=Math.max(hi,v);}
        if(hi-lo<2)return null;for(int i=0;i<z.length;i++)z[i]=(z[i]-lo)/(hi-lo);return z;
    }
    private static double modulation(double[] raw,double[] wave,int a,int b){
        double[] v=Arrays.copyOfRange(wave,a,b+1);Arrays.sort(v);
        double ac=v[(int)(.95*(v.length-1))]-v[(int)(.05*(v.length-1))],dc=0;
        for(int i=a;i<=b;i++)dc+=raw[i];dc/=b-a+1;
        return dc>0&&ac>2?100*ac/dc:Double.NaN;
    }
    private static class Beat {
        int a,b;double[] r,i;double rm,im,ratio,rise,width,area,score;
    }
    public static Result analyze(long[] tr,float[] xr,long[] ti,float[] xi,double seedBpm){
        Result out=new Result();
        if(tr.length<2||ti.length<2||!Double.isFinite(seedBpm)||seedBpm<30||seedBpm>200)return out;
        long end=Math.min(tr[tr.length-1],ti[ti.length-1]);out.endNs=end;
        if(Math.abs(tr[tr.length-1]-ti[ti.length-1])>50000000L){out.state="Flussi non allineati";return out;}
        double[] red=resample(tr,xr,end),ir=resample(ti,xi,end);
        if(red==null||ir==null){out.state="Campioni saturi, lacune o timestamp errati";return out;}
        double[] r=filtered(red),v=filtered(ir);
        int period=(int)Math.round(60*FS/seedBpm),gap=Math.max(20,(int)(period*.65));
        ArrayList<Integer> troughs=new ArrayList<>();
        for(int i=100;i<N-100;i++)if(v[i]<=v[i-1]&&v[i]<v[i+1]){
            if(troughs.isEmpty()||i-troughs.get(troughs.size()-1)>=gap)troughs.add(i);
            else if(v[i]<v[troughs.get(troughs.size()-1)])troughs.set(troughs.size()-1,i);
        }
        ArrayList<Beat> beats=new ArrayList<>();out.total=Math.max(0,troughs.size()-1);
        for(int k=1;k<troughs.size();k++){
            int a=troughs.get(k-1),b=troughs.get(k),len=b-a;
            if(len<period*.75||len>period*1.25)continue;
            Beat p=new Beat();p.a=a;p.b=b;p.r=shape(r,a,b);p.i=shape(v,a,b);
            if(p.r==null||p.i==null||corr(p.r,p.i)<.80)continue;
            p.rm=modulation(red,r,a,b);p.im=modulation(ir,v,a,b);
            if(!Double.isFinite(p.rm)||!Double.isFinite(p.im)||p.im<.01||p.rm<.01)continue;
            p.ratio=p.rm/p.im;
            int peak=0;for(int j=1;j<BINS;j++)if(p.i[j]>p.i[peak])peak=j;
            if(peak==0||peak==BINS-1)continue;
            double baseline=(p.i[0]+p.i[BINS-1])/2,half=(baseline+1)/2;
            int l=peak,h=peak;while(l>0&&p.i[l]>half)l--;while(h<BINS-1&&p.i[h]>half)h++;
            p.rise=10.0*len*peak/(BINS-1);p.width=10.0*len*(h-l)/(BINS-1);
            double sum=0;for(double z:p.i)sum+=z;p.area=sum/BINS;
            beats.add(p);
        }
        if(beats.size()<5){out.state="Meno di 5 cicli candidati";return out;}
        double[] rt=new double[BINS],it=new double[BINS];
        for(int k=0;k<BINS;k++){
            double[] a=new double[beats.size()],b=new double[beats.size()];
            for(int j=0;j<a.length;j++){a[j]=beats.get(j).r[k];b[j]=beats.get(j).i[k];}
            rt[k]=med(a);it[k]=med(b);
        }
        ArrayList<Double> rr=new ArrayList<>(),rm=new ArrayList<>(),im=new ArrayList<>(),scores=new ArrayList<>(),interval=new ArrayList<>(),rise=new ArrayList<>(),width=new ArrayList<>(),area=new ArrayList<>();
        double[] candidates=new double[beats.size()];for(int j=0;j<candidates.length;j++)candidates[j]=beats.get(j).ratio;
        double center=med(candidates);
        for(Beat p:beats){
            double score=Math.min(corr(p.r,rt),corr(p.i,it));
            if(score<.85||Math.abs(p.ratio-center)>center*.20)continue;
            rr.add(p.ratio);rm.add(p.rm);im.add(p.im);scores.add(score);interval.add(10.0*(p.b-p.a));rise.add(p.rise);width.add(p.width);area.add(p.area);
        }
        out.accepted=rr.size();
        if(out.accepted<5||out.accepted<.70*out.total){out.state="Forma o rapporto non ripetibili";return out;}
        double m=medList(rr);double[] dev=new double[rr.size()];for(int j=0;j<dev.length;j++)dev[j]=Math.abs(rr.get(j)-m);
        out.madPct=100*med(dev)/m;out.template=medList(scores);
        if(out.madPct>10){out.state="Dispersione battito-battito elevata";return out;}
        double bpm=60000/medList(interval);
        if(Math.abs(bpm-seedBpm)>5){out.state="Frequenza battito-battito non concordante";return out;}
        out.ratio=m;out.bpm=bpm;out.redMod=medList(rm);out.irMod=medList(im);
        out.riseMs=medList(rise);out.widthMs=medList(width);out.area=medList(area);
        out.state="Cicli ottici concordanti (ricerca; non SpO2/BP)";return out;
    }
    public static void main(String[] args)throws Exception{
        int n=3200;long[] t=new long[n];float[] r=new float[n],i=new float[n];
        for(int k=0;k<n;k++){t[k]=k*DT;double z=Math.sin(2*Math.PI*1.2*k/FS);r[k]=(float)(300000+800*z);i[k]=(float)(300000+1600*z);}
        Result a=analyze(t,r,t,i,72);
        if(!Double.isFinite(a.ratio)||Math.abs(a.ratio-.5)>.025||Math.abs(a.bpm-72)>2)throw new AssertionError("Synthetic pair "+a.state+" "+a.ratio);
        float[] clipped=r.clone();clipped[n-100]=524287;if(Double.isFinite(analyze(t,clipped,t,i,72).ratio))throw new AssertionError("Clipping accepted");
        float[] flat=r.clone();Arrays.fill(flat,300000);if(Double.isFinite(analyze(t,flat,t,i,72).ratio))throw new AssertionError("Flat accepted");
        long[] bad=t.clone();bad[n-100]=bad[n-101];if(Double.isFinite(analyze(bad,r,t,i,72).ratio))throw new AssertionError("Timestamp accepted");
        float[] other=i.clone();for(int k=0;k<n;k++)other[k]=(float)(300000+1600*Math.sin(2*Math.PI*1.8*k/FS));if(Double.isFinite(analyze(t,r,t,other,72).ratio))throw new AssertionError("Incompatible frequency accepted");
        System.out.println("BeatLab tests PASS: ratio, pulse, clipping, flat, timestamps, discordant channels");
        for(String file:args){
            ArrayList<Long> tr=new ArrayList<>(),ti=new ArrayList<>();ArrayList<Float> xr=new ArrayList<>(),xi=new ArrayList<>();
            try(java.io.BufferedReader in=new java.io.BufferedReader(new java.io.FileReader(file))){in.readLine();String line;while((line=in.readLine())!=null){String[] s=line.split(",");int type=Integer.parseInt(s[2]);if(type!=65571&&type!=65572)continue;(type==65572?tr:ti).add(Long.parseLong(s[0]));(type==65572?xr:xi).add(Float.parseFloat(s[5].split(";")[0]));}}
            long[] rt=new long[tr.size()],it=new long[ti.size()];float[] rv=new float[xr.size()],iv=new float[xi.size()];
            for(int j=0;j<rt.length;j++){rt[j]=tr.get(j);rv[j]=xr.get(j);}for(int j=0;j<it.length;j++){it[j]=ti.get(j);iv[j]=xi.get(j);}
            PulseAnalysis.OpticalPair prior=PulseAnalysis.opticalPair(rt,rv,it,iv);Result b=analyze(rt,rv,it,iv,prior.bpm);
            System.out.printf(Locale.US,"%s oldR=%.6f beatR=%.6f bpm=%.3f accepted=%d/%d MAD%%=%.3f template=%.4f state=%s%n",file,prior.ratio,b.ratio,b.bpm,b.accepted,b.total,b.madPct,b.template,b.state);
        }
    }
}