package it.galaxysensorpro;
import android.Manifest;
import android.app.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.graphics.*;
import android.hardware.*;
import android.os.*;
import android.view.*;
import android.widget.*;
import java.util.*;
import java.io.*;

/** Foreground optical acquisitions. Channels are not assumed synchronized. */
public final class BioActivity extends Activity implements SensorEventListener {
    private static final int[] TYPES={65572,65573,65574,65571};
    private static final int NATIVE=21;
    private double nativeSum=0,nativeMin=Double.POSITIVE_INFINITY,nativeMax=Double.NEGATIVE_INFINITY;private long nativeCount=0;private double nativeBpm=Double.NaN;private long nativeLast=0;private int nativeValid=0,nativeAccuracy=0;
    private static final String[] NAMES={"Rosso","Verde","Blu","Infrarosso"};
    private static final int[] COLORS={0xfff16c73,0xff75d49a,0xff72b7ff,0xffc7a0ff};
    private final Map<Integer,Channel> channels=new LinkedHashMap<>();
    private final Handler timer=new Handler();
    private SensorManager manager;
    private Spinner mode,duration;
    private TextView metrics,detail;
    private Button start;
    private Wave wave;
    private long started,limit,sessionStartWall;
    private boolean running;
    private BufferedWriter writer,features;
    private PulseAnalysis.PairTrend trend;private BeatLab.Result beats=new BeatLab.Result();private long featureLast=Long.MIN_VALUE;
    private int validWindows,stableWindows;
    private File file,exportFile;
    private String issue="";
    private static final class Channel {
        final long[] t=new long[3200];final float[] x=new float[3200];
        int head,n;long count,first,last;PulseAnalysis.Result result;
        void push(long ts,float v){if(count>0&&ts<=last)return;if(count==0)first=ts;last=ts;
            t[head]=ts;x[head]=v;head=(head+1)%t.length;if(n<t.length)n++;count++;}
        long[] times(){long[] a=new long[n];for(int i=0;i<n;i++)a[i]=t[(head-n+t.length+i)%t.length];return a;}
        float[] vals(){float[] a=new float[n];for(int i=0;i<n;i++)a[i]=x[(head-n+x.length+i)%x.length];return a;}
    }
    private final Runnable tick=new Runnable(){public void run(){
        if(!running)return;render();
        if(limit>0&&SystemClock.elapsedRealtime()-started>=limit){stop("Durata completata");return;}
        timer.postDelayed(this,1000);
    }};
    @Override public void onCreate(Bundle b){
        super.onCreate(b);manager=(SensorManager)getSystemService(SENSOR_SERVICE);
        if(b!=null&&b.getString("export")!=null)exportFile=new File(dir(),new File(b.getString("export")).getName());
        ScrollView scroll=new ScrollView(this);LinearLayout root=new LinearLayout(this);
        root.setOrientation(1);root.setPadding(dp(16),dp(10),dp(16),dp(12));root.setBackgroundColor(0xff10191e);
        scroll.addView(root);setContentView(scroll);
        root.addView(label("BIO LAB  /  0.2.2",22,0xff76d7c8));
        root.addView(label("Polso, pulsossimetria e morfologia PPG • non dispositivo medico",13,Color.LTGRAY));
        mode=new Spinner(this);mode.setAdapter(new ArrayAdapter<String>(this,android.R.layout.simple_spinner_dropdown_item,
            new String[]{"Battito nativo Samsung","Rosso PPG","Verde PPG","Blu PPG","Infrarosso PPG","Pulsossimetria RED + IR (ricerca)","Tutti e quattro (test simultaneo)","Nativo + rosso (test concorrenza)"}));
        duration=new Spinner(this);duration.setAdapter(new ArrayAdapter<String>(this,android.R.layout.simple_spinner_dropdown_item,
            new String[]{"60 secondi","30 secondi","120 secondi","Fino a STOP"}));
        root.addView(mode);root.addView(duration);
        metrics=label("— bpm",32,0xfff16c73);root.addView(metrics);
        detail=label("Appoggia il dito sul sensore posteriore, senza premere troppo.",14,Color.WHITE);root.addView(detail);
        wave=new Wave(this);root.addView(wave,new LinearLayout.LayoutParams(-1,dp(180)));
        start=button(root,"AVVIA",new View.OnClickListener(){public void onClick(View v){if(running)stop("Arresto manuale");else begin();}});
        button(root,"STORICO / ESPORTA CSV",new View.OnClickListener(){public void onClick(View v){history();}});
        button(root,"SpO₂ / PRESSIONE — RIFERIMENTI",new View.OnClickListener(){public void onClick(View v){referenceMenu();}});
        button(root,"CALIBRAZIONE — VERIFICA DATI",new View.OnClickListener(){public void onClick(View v){calibrationReport();}});
        button(root,"ESPORTA INDICI OTTICI / MORFOLOGIA",new View.OnClickListener(){public void onClick(View v){exportFeatures();}});
        button(root,"TORNA AL LABORATORIO",new View.OnClickListener(){public void onClick(View v){finish();}});
        root.addView(label("SpO₂ e pressione: modalità ricerca e confronto con strumenti esterni; non stime cliniche. Il BPM nativo non è validato clinicamente. PRV ottica indicativa, non HRV ECG. Perfusione: rapporto RMS/DC relativo al segnale, non indice clinico.",12,Color.LTGRAY));
    }
    private int dp(int n){return Math.round(n*getResources().getDisplayMetrics().density);}
    private TextView label(String t,int sp,int color){TextView v=new TextView(this);v.setText(t);v.setTextSize(sp);v.setTextColor(color);v.setPadding(0,dp(5),0,dp(5));return v;}
    private Button button(LinearLayout l,String t,View.OnClickListener cb){Button b=new Button(this);b.setText(t);b.setOnClickListener(cb);l.addView(b);return b;}
    private File dir(){File d=new File(getFilesDir(),"bio");d.mkdirs();return d;}
    private Sensor find(int type){for(Sensor s:manager.getSensorList(Sensor.TYPE_ALL))if(s.getType()==type)return s;return null;}
    private void begin(){
        if(checkSelfPermission(Manifest.permission.BODY_SENSORS)!=PackageManager.PERMISSION_GRANTED){
            requestPermissions(new String[]{Manifest.permission.BODY_SENSORS},201);return;
        }
        channels.clear();issue="";file=null;trend=null;beats=new BeatLab.Result();featureLast=Long.MIN_VALUE;validWindows=0;stableWindows=0;nativeBpm=Double.NaN;nativeLast=0;nativeValid=0;nativeAccuracy=0;nativeCount=0;nativeSum=0;nativeMin=Double.POSITIVE_INFINITY;nativeMax=Double.NEGATIVE_INFINITY;metrics.setText("— bpm");wave.invalidate();
        int m=mode.getSelectedItemPosition();
        int[] wanted=m==0?new int[]{NATIVE}:m<=4?new int[]{TYPES[m-1]}:m==5?new int[]{65572,65571}:m==6?TYPES:new int[]{NATIVE,65572};
        sessionStartWall=System.currentTimeMillis();
        try{file=File.createTempFile("bio_"+sessionStartWall+"_",".csv",dir());
            writer=new BufferedWriter(new OutputStreamWriter(new FileOutputStream(file),"UTF-8"),32768);
            writer.write("timestamp_ns,elapsed_ns,sensor_type,accuracy,channel_count,values_semicolon_separated\n");
            features=new BufferedWriter(new OutputStreamWriter(new FileOutputStream(new File(dir(),file.getName()+".features.tsv")),"UTF-8"));
            features.write("end_sensor_ns\twall_epoch_ms\tR_latest\tR_median\tspread_pct\tcoherence\tred_acdc_pct\tir_acdc_pct\tbpm_ppg\tvalid_windows\tavailable_windows\tstable\trise_ms_filtered\twidth_half_ms_filtered\tamplitude_filtered\tcycles\tstate\tbeat_R_v022\tbeat_mad_pct\tbeat_template_corr\tbeat_bpm\tred_mod_pct\tir_mod_pct\tbeat_rise_ms\tbeat_width_ms\tbeat_normalized_area\tbeat_accepted\tbeat_total\tbeat_state\n");
        }catch(IOException e){closeWriter();detail.setText("Archivio non disponibile: "+e);return;}
        for(int t:wanted){try{
            Sensor s=find(t);
            if(s==null||!manager.registerListener(this,s,t==NATIVE?1000000:10000)){issue+=name(t)+": rifiutato/non esposto\n";continue;}
            channels.put(t,new Channel());
        }catch(RuntimeException e){issue+=name(t)+": "+e.getClass().getSimpleName()+"\n";}}
        if(channels.isEmpty()){closeWriter();if(file!=null)file.delete();detail.setText(issue);return;}
        running=true;started=SystemClock.elapsedRealtime();int d=duration.getSelectedItemPosition();
        limit=d==0?60000:d==1?30000:d==2?120000:0;
        mode.setEnabled(false);duration.setEnabled(false);start.setText("STOP");
        detail.setText("Acquisizione reale • attendi la stabilizzazione (il nativo può richiedere 30 s o più)\n"+issue);timer.postDelayed(tick,1000);
    }
    @Override public void onRequestPermissionsResult(int code,String[] p,int[] r){
        super.onRequestPermissionsResult(code,p,r);if(code==201){if(r.length>0&&r[0]==PackageManager.PERMISSION_GRANTED)begin();else detail.setText("Permesso sensori corporei non concesso.");}
    }
    @Override public void onSensorChanged(SensorEvent e){
        if(!running||e.values.length==0)return;
        Channel c=channels.get(e.sensor.getType());if(c==null)return;
        if(!Float.isFinite(e.values[0])||c.count>0&&e.timestamp<=c.last)return;
        c.push(e.timestamp,e.values[0]);
        if(e.sensor.getType()==NATIVE){nativeAccuracy=e.accuracy; if(e.values[0]>0 && e.accuracy>=1){nativeBpm=e.values[0];nativeLast=e.timestamp;nativeValid++;nativeCount++;nativeSum+=nativeBpm;nativeMin=Math.min(nativeMin,nativeBpm);nativeMax=Math.max(nativeMax,nativeBpm);}else{nativeBpm=Double.NaN;nativeValid=0;}}
        if(writer!=null)try{
            StringBuilder b=new StringBuilder();b.append(e.timestamp).append(',').append(e.timestamp-c.first).append(',').append(e.sensor.getType()).append(',').append(e.accuracy).append(',').append(e.values.length).append(',');
            for(int i=0;i<e.values.length;i++){if(i>0)b.append(';');b.append(e.values[i]);}
            b.append('\n');writer.write(b.toString());if(c.count%100==0)writer.flush();
        }catch(IOException ex){issue+="Errore scrittura CSV\n";stop("Registrazione interrotta");}
    }
    @Override public void onAccuracyChanged(Sensor s,int a){}
    private String name(int type){if(type==NATIVE)return "Samsung nativo";for(int i=0;i<TYPES.length;i++)if(TYPES[i]==type)return NAMES[i];return ""+type;}
    private int color(int type){if(type==NATIVE)return 0xfff16c73;for(int i=0;i<TYPES.length;i++)if(TYPES[i]==type)return COLORS[i];return Color.WHITE;}
    private String fmt(double x,int d){return Double.isFinite(x)?String.format(Locale.ITALY,"%."+d+"f",x):"—";}
    private void render(){
        StringBuilder b=new StringBuilder();
        double best=-1;PulseAnalysis.Result selected=null;int selectedType=0;
        long overlapFirst=Long.MIN_VALUE,overlapLast=Long.MAX_VALUE;int nonempty=0;boolean waiting=false;
        for(Map.Entry<Integer,Channel> e:channels.entrySet()){
            Channel c=e.getValue();
            if(e.getKey()==NATIVE){b.append("Samsung nativo: ").append(c.count).append(" eventi • validi consecutivi ").append(nativeValid).append(" • qualità driver ").append(nativeAccuracy).append("\n");continue;}
            c.result=PulseAnalysis.analyze(c.times(),c.vals());
            PulseAnalysis.Result r=c.result;
            boolean live=!running||c.count>0&&SystemClock.elapsedRealtimeNanos()-c.last<2_000_000_000L;
            b.append(name(e.getKey())).append(": ").append(c.count).append(" camp. • ").append(fmt(r.hz,1)).append(" Hz");
            b.append("\n").append(live?r.state:"Nessun campione recente").append(" • ").append(live?fmt(r.bpm,1):"—").append(" bpm\n");
            if(c.count>0){overlapFirst=Math.max(overlapFirst,c.first);overlapLast=Math.min(overlapLast,c.last);nonempty++;}
            if(running&&!live)waiting=true;
            if(live&&Double.isFinite(r.bpm)&&c.last-r.windowEndNs<=4_000_000_000L&&r.correlation>best){best=r.correlation;selected=r;selectedType=e.getKey();}
        }
        boolean nativeOK=nativeValid>=2 && Double.isFinite(nativeBpm) && (!running||SystemClock.elapsedRealtimeNanos()-nativeLast<5_000_000_000L);
        if(selected==null){metrics.setText("— bpm PPG");if(channels.size()>0&&!(channels.size()==1&&channels.containsKey(NATIVE)))b.append("PPG: attendi un tratto stabile (10–24 s).\n");}
        else{
            metrics.setText(fmt(selected.bpm,0)+" bpm PPG");
            b.append("Canale: ").append(name(selectedType)).append(" • periodicità ").append(fmt(selected.correlation,2))
                .append("\nPeriodo medio stimato: ").append(fmt(selected.interval,0)).append(" ms\nPRV RMSSD: ").append(fmt(selected.rmssd,1)).append(" ms")
                .append("\nRMS/DC: ").append(fmt(selected.perfusion,3)).append(" %\n");
        }
        if(channels.containsKey(NATIVE)){
            String ppg=selected==null?"—":fmt(selected.bpm,1);
            metrics.setText((nativeOK?fmt(nativeBpm,1):"—")+(running?" bpm nativi":" bpm (ultimo valido)")+"\n"+(channels.size()>1?ppg+" bpm PPG":""));
            if(!nativeOK)b.append("Nativo: stabilizzazione / nessuna lettura recente valida.\n");
            if(nativeCount>0)b.append("Sessione nativa: media ").append(fmt(nativeSum/nativeCount,1)).append(" • min ").append(fmt(nativeMin,1)).append(" • max ").append(fmt(nativeMax,1)).append(" bpm\n").append(nativeCount).append(" eventi validi\n");
        }
        if(channels.containsKey(65572)&&channels.containsKey(65571)){
            Channel red=channels.get(65572),ir=channels.get(65571);
            trend=PulseAnalysis.pairTrend(red.times(),red.vals(),ir.times(),ir.vals());
            PulseAnalysis.OpticalPair pair=trend.latest;
            beats=BeatLab.analyze(red.times(),red.vals(),ir.times(),ir.vals(),pair.bpm);
            boolean fresh=!running||SystemClock.elapsedRealtimeNanos()-Math.min(red.last,ir.last)<2_000_000_000L;
            b.append("R ottico RMS/DC (rosso / IR): ").append(fresh?fmt(pair.ratio,4):"—").append("\n").append(fresh?trend.state:"Flussi non recenti").append("\n");
            b.append("R mediano: ").append(fresh?fmt(trend.medianR,4):"—").append(" • dispersione ").append(fresh?fmt(trend.spreadPct,1):"—").append("%\nFinestre valide: ").append(trend.accepted).append("/").append(trend.available).append(" (sovrapposte, non indipendenti)\n");
            if(fresh&&Double.isFinite(pair.ratio))b.append("AC/DC rosso ").append(fmt(pair.redACDC,3)).append("% • IR ").append(fmt(pair.irACDC,3)).append("%\nCoerenza ").append(fmt(pair.coherence,2)).append("\n");
            PulseAnalysis.Shape shape=fresh&&trend.stable?PulseAnalysis.shape(pair.irWave,pair.bpm):new PulseAnalysis.Shape();
            if(shape.cycles>=5)b.append("Forma IR filtrata: salita ").append(fmt(shape.riseMs,0)).append(" ms • larghezza a metà ").append(fmt(shape.widthMs,0)).append(" ms • ").append(shape.cycles).append(" cicli\n");
            b.append("R battito-battito v022: ").append(fresh?fmt(beats.ratio,4):"—").append(" • MAD ").append(fresh?fmt(beats.madPct,1):"—").append("%\n");
            b.append("Cicli accettati ").append(beats.accepted).append("/").append(beats.total).append(" • somiglianza ").append(fresh?fmt(beats.template,3):"—").append("\n").append(fresh?beats.state:"Flussi non recenti").append("\n");
            if(fresh&&Double.isFinite(beats.ratio))b.append("Polso per ciclo ").append(fmt(beats.bpm,1)).append(" bpm • salita ").append(fmt(beats.riseMs,0)).append(" ms • larghezza ").append(fmt(beats.widthMs,0)).append(" ms\n");
            b.append("SpO₂ e pressione: non calibrate. R v022 e RMS/DC sono definizioni distinte; non usare la stessa curva.\n");
            if(running&&fresh&&pair.endNs>0&&pair.endNs!=featureLast){recordFeatures(pair,trend,shape);}
            b.append("Aggiornamenti registrati validi/stabili: ").append(validWindows).append("/").append(stableWindows).append("\n");
        }
        if(channels.size()>1&&!channels.containsKey(NATIVE)){
            double overlap=nonempty==channels.size()?Math.max(0,(overlapLast-overlapFirst)/1e9):0;
            b.append("Intervallo comune fra flussi: ").append(fmt(overlap,1)).append(" s").append(waiting?" • flusso assente/fermo":"").append("\nNon dimostra sincronizzazione dei LED.\n");
        }
        if(running)b.append("Tempo: ").append((SystemClock.elapsedRealtime()-started)/1000).append(" s\n");
        b.append(issue);detail.setText(b.toString());wave.invalidate();
    }
    private void closeWriter(){if(features!=null){try{features.close();}catch(IOException e){issue+="Indici incompleti\n";}features=null;}if(writer!=null){try{writer.close();}catch(IOException e){issue+="CSV incompleto\n";}writer=null;}}
    private void stop(String reason){
        if(!running)return;render();running=false;timer.removeCallbacks(tick);manager.unregisterListener(this);closeWriter();issue+=reason+"\n";
        render();mode.setEnabled(true);duration.setEnabled(true);start.setText("AVVIA");
        if(file!=null)try(Writer out=new OutputStreamWriter(new FileOutputStream(new File(dir(),file.getName()+".txt")),"UTF-8")){
            out.write(new java.util.Date(sessionStartWall)+"\n"+metrics.getText()+"\n"+detail.getText());
        }catch(IOException e){detail.append("\nRiepilogo non salvato");}
    }
    @Override protected void onPause(){stop("Acquisizione terminata in background");super.onPause();}
    private void history(){
        stop("Acquisizione conclusa per archivio");
        final File[] files=dir().listFiles(new FilenameFilter(){public boolean accept(File d,String n){return n.endsWith(".csv");}});
        if(files==null||files.length==0){Toast.makeText(this,"Nessuna sessione",0).show();return;}
        Arrays.sort(files,new Comparator<File>(){public int compare(File a,File b){return Long.compare(b.lastModified(),a.lastModified());}});
        String[] names=new String[files.length];for(int i=0;i<files.length;i++)names[i]=new java.util.Date(files[i].lastModified())+" • "+files[i].length()+" byte";
        new AlertDialog.Builder(this).setTitle("Sessioni locali").setItems(names,new DialogInterface.OnClickListener(){public void onClick(DialogInterface d,int w){
            final File selected=files[w];String summary="Nessun riepilogo";
            try(BufferedReader r=new BufferedReader(new FileReader(new File(dir(),selected.getName()+".txt")))){
                StringBuilder b=new StringBuilder();String line;while((line=r.readLine())!=null)b.append(line).append('\n');summary=b.toString();
            }catch(IOException e){}
            new AlertDialog.Builder(BioActivity.this).setTitle("Sessione Bio Lab").setMessage(summary).setNeutralButton("Grafico",new DialogInterface.OnClickListener(){public void onClick(DialogInterface d,int w){showSavedGraph(selected);}}).setPositiveButton("Esporta CSV",new DialogInterface.OnClickListener(){public void onClick(DialogInterface d,int w){
                exportFile=selected;Intent i=new Intent(Intent.ACTION_CREATE_DOCUMENT).setType("text/csv").addCategory(Intent.CATEGORY_OPENABLE);
                i.putExtra(Intent.EXTRA_TITLE,selected.getName());startActivityForResult(i,202);
            }}).setNegativeButton("Chiudi",null).show();
        }}).setNegativeButton("Chiudi",null).show();
    }

    private void showSavedGraph(File selected){
        final ArrayList<Float> vals=new ArrayList<>();int type=-1;
        try(BufferedReader r=new BufferedReader(new FileReader(selected))){
            r.readLine();String line;
            while((line=r.readLine())!=null){
                String[] a=line.split(",");if(a.length<6)continue;
                int t=Integer.parseInt(a[2]);if(type<0)type=t;if(t!=type)continue;
                float v=Float.parseFloat(a[5].split(";")[0]);if(Float.isNaN(v)||Float.isInfinite(v)||(t==NATIVE&&(v<=0||Integer.parseInt(a[3])<1)))continue;
                if(vals.size()<120000)vals.add(v);
            }
        }catch(Exception e){Toast.makeText(this,"CSV non leggibile: "+e.getMessage(),1).show();return;}
        if(vals.size()<2){Toast.makeText(this,"Campioni insufficienti",0).show();return;}
        final int sensor=type;
        View plot=new View(this){
            final Paint p=new Paint(3);
            @Override protected void onDraw(Canvas c){
                c.drawColor(0xff152229);p.setColor(0xff76d7c8);p.setTextSize(dp(12));p.setStyle(Paint.Style.FILL);
                float lo=Float.MAX_VALUE,hi=-Float.MAX_VALUE;for(float v:vals){lo=Math.min(lo,v);hi=Math.max(hi,v);}
                c.drawText(name(sensor)+" • "+fmt(lo,2)+" – "+fmt(hi,2),dp(8),dp(18),p);
                c.drawText(vals.size()+" campioni • asse X: ordine eventi",dp(8),dp(34),p);
                float h=getHeight()-dp(48),w=getWidth()-dp(12);Path path=new Path();
                int n=Math.min(3000,vals.size());for(int j=0;j<n;j++){int k=(int)((long)j*(vals.size()-1)/(n-1));float x=dp(6)+w*j/(n-1),y=dp(40)+h*(hi>lo?(hi-vals.get(k))/(hi-lo):.5f);if(j==0)path.moveTo(x,y);else path.lineTo(x,y);}
                p.setStyle(Paint.Style.STROKE);p.setStrokeWidth(1.5f);c.drawPath(path,p);
            }
        };
        LinearLayout l=new LinearLayout(this);l.setOrientation(1);l.addView(plot,new LinearLayout.LayoutParams(-1,dp(240)));
        new AlertDialog.Builder(this).setTitle("Grafico registrazione (primo canale)").setView(l).setPositiveButton("Chiudi",null).show();
    }


    private void recordFeatures(PulseAnalysis.OpticalPair p,PulseAnalysis.PairTrend t,PulseAnalysis.Shape sh){
        featureLast=p.endNs;if(features==null)return;
        if(Double.isFinite(p.ratio))validWindows++;if(t.stable)stableWindows++;
        try{
            features.write(p.endNs+"\t"+System.currentTimeMillis()+"\t"+number(p.ratio)+"\t"+number(t.medianR)+"\t"+number(t.spreadPct)+"\t"+number(p.coherence)+"\t"+number(p.redACDC)+"\t"+number(p.irACDC)+"\t"+number(p.bpm)+"\t"+t.accepted+"\t"+t.available+"\t"+t.stable+"\t"+number(sh.riseMs)+"\t"+number(sh.widthMs)+"\t"+number(sh.amplitude)+"\t"+sh.cycles+"\t"+tsv(t.state)+"\t"+number(beats.ratio)+"\t"+number(beats.madPct)+"\t"+number(beats.template)+"\t"+number(beats.bpm)+"\t"+number(beats.redMod)+"\t"+number(beats.irMod)+"\t"+number(beats.riseMs)+"\t"+number(beats.widthMs)+"\t"+number(beats.area)+"\t"+beats.accepted+"\t"+beats.total+"\t"+tsv(beats.state)+"\n");features.flush();
        }catch(IOException e){issue+="Errore archivio indici ottici\n";try{features.close();}catch(IOException ignored){}features=null;}
    }
    private String number(double n){return Double.isFinite(n)?Double.toString(n):"";}
    private void exportFeatures(){
        if(running){Toast.makeText(this,"Termina prima l'acquisizione",1).show();return;}
        final File[] files=dir().listFiles(new FilenameFilter(){public boolean accept(File d,String n){return n.endsWith(".features.tsv");}});
        if(files==null||files.length==0){Toast.makeText(this,"Nessun archivio indici",0).show();return;}
        Arrays.sort(files,new Comparator<File>(){public int compare(File a,File b){return Long.compare(b.lastModified(),a.lastModified());}});
        String[] names=new String[files.length];for(int i=0;i<files.length;i++)names[i]=files[i].getName();
        new AlertDialog.Builder(this).setTitle("Indici ottici della sessione").setItems(names,new DialogInterface.OnClickListener(){public void onClick(DialogInterface d,int w){
            exportFile=files[w];Intent i=new Intent(Intent.ACTION_CREATE_DOCUMENT).setType("text/tab-separated-values").addCategory(Intent.CATEGORY_OPENABLE);
            i.putExtra(Intent.EXTRA_TITLE,exportFile.getName());startActivityForResult(i,202);
        }}).setNegativeButton("Chiudi",null).show();
    }
    private static final String[] PAIR_HEADER={"session_csv","reference_epoch_ms","reference_type","reference_value_1","reference_value_2","declared_offset_s","window_end_sensor_ns","window_offset_error_s","R_median","coherence","spread_pct","bpm_ppg","rise_ms_filtered","width_half_ms_filtered","amplitude_filtered","cycles","notes","beat_R_v022","beat_mad_pct","beat_template_corr","beat_bpm","red_mod_pct","ir_mod_pct","beat_rise_ms","beat_width_ms","beat_normalized_area","beat_accepted","beat_total"};
    private File pairFile(){return new File(dir(),"coppie_calibrazione_ricerca_v022.tsv");}
    private String[] matchFeatures(File session,String delay)throws IOException{
        if(delay.isEmpty())return null;
        File featureFile=new File(dir(),session.getName()+".features.tsv");
        if(!featureFile.isFile())return null;
        long lastRaw=0;
        try(BufferedReader raw=new BufferedReader(new FileReader(session))){
            raw.readLine();String line;while((line=raw.readLine())!=null){int sep=line.indexOf(',');if(sep>0)try{lastRaw=Math.max(lastRaw,Long.parseLong(line.substring(0,sep)));}catch(NumberFormatException ignored){}}
        }
        if(lastRaw<=0)return null;
        long target=lastRaw+(long)(Double.parseDouble(delay)*1e9);
        String[] best=null;long gap=Long.MAX_VALUE;
        try(BufferedReader in=new BufferedReader(new FileReader(featureFile))){
            in.readLine();String line;
            while((line=in.readLine())!=null){
                String[] x=line.split("\t",-1);
                if(x.length<29||!"true".equals(x[11])||x[3].isEmpty()||x[17].isEmpty())continue;
                long g=Math.abs(Long.parseLong(x[0])-target);
                if(g<gap){gap=g;best=x;}
            }
        }
        if(best==null||gap>5_000_000_000L)return null;
        String[] result=Arrays.copyOf(best,30);result[29]=Double.toString(gap/1e9);return result;
    }
    private boolean appendPair(File session,String type,String a,String b,String delay,String notes)throws IOException{
        if(a.isEmpty()||delay.isEmpty()||notes.trim().isEmpty())return false;
        String[] x=matchFeatures(session,delay);if(x==null)return false;
        if("BP".equals(type)&&(x[12].isEmpty()||x[13].isEmpty()||x[14].isEmpty()))return false;
        File outFile=pairFile();boolean header=!outFile.exists()||outFile.length()==0;
        try(Writer out=new OutputStreamWriter(new FileOutputStream(outFile,true),"UTF-8")){
            if(header)out.write(android.text.TextUtils.join("\t",PAIR_HEADER)+"\n");
            // Timing is only approximate (manually declared offset). No clinical validation.
            out.write(android.text.TextUtils.join("\t",new String[]{session.getName(),""+System.currentTimeMillis(),type,a,b,delay,x[0],x[29]==null?"":x[29],x[3],x[5],x[4],x[8],x[12],x[13],x[14],x[15],tsv(notes),x[17],x[18],x[19],x[20],x[21],x[22],x[23],x[24],x[25],x[26],x[27]})+"\n");
        }
        return true;
    }
    private void calibrationReport(){
        if(running){Toast.makeText(this,"Termina prima l'acquisizione",1).show();return;}
        final File f=pairFile();Set<String> oxygen=new HashSet<>(),pressure=new HashSet<>();double lo=Double.POSITIVE_INFINITY,hi=Double.NEGATIVE_INFINITY,rl=Double.POSITIVE_INFINITY,rh=Double.NEGATIVE_INFINITY;
        if(f.isFile())try(BufferedReader in=new BufferedReader(new FileReader(f))){
            in.readLine();String line;while((line=in.readLine())!=null){
                String[] x=line.split("\t",-1);if(x.length<17)continue;
                if("SpO2".equals(x[2])){oxygen.add(x[0]);double s=Double.parseDouble(x[3]),r=Double.parseDouble(x[8]);lo=Math.min(lo,s);hi=Math.max(hi,s);rl=Math.min(rl,r);rh=Math.max(rh,r);}
                else if("BP".equals(x[2]))pressure.add(x[0]);
            }
        }catch(IOException|RuntimeException e){Toast.makeText(this,"Registro non leggibile",1).show();return;}
        String report="Sessioni distinte SpO₂ con riferimento e finestra stabile: "+oxygen.size()+"\nSessioni distinte pressione con morfologia: "+pressure.size();
        if(!oxygen.isEmpty())report+="\nIntervallo riferimenti esterni: "+fmt(lo,1)+"–"+fmt(hi,1)+"%\nIntervallo R: "+fmt(rl,4)+"–"+fmt(rh,4);
        report+="\n\nRiferimenti con modello/condizioni annotati e offset entro 5 s dalla fine di una finestra stabile. Le finestre sovrapposte non sono campioni indipendenti. Nessuna curva clinica disponibile. Non indurre ipossia o variazioni di pressione. Per una misura sanitaria usa dispositivi validati.";
        AlertDialog.Builder d=new AlertDialog.Builder(this).setTitle("Calibrazione: stato del dataset").setMessage(report).setNegativeButton("Chiudi",null);
        if(f.isFile())d.setPositiveButton("Esporta coppie TSV",new DialogInterface.OnClickListener(){public void onClick(DialogInterface dialog,int w){
            exportFile=f;Intent i=new Intent(Intent.ACTION_CREATE_DOCUMENT).setType("text/tab-separated-values").addCategory(Intent.CATEGORY_OPENABLE);
            i.putExtra(Intent.EXTRA_TITLE,f.getName());startActivityForResult(i,202);
        }});d.show();
    }
    private File referenceFile(){return new File(dir(),"riferimenti_ricerca.tsv");}
    private void referenceMenu(){
        if(running){Toast.makeText(this,"Termina prima l'acquisizione",1).show();return;}
        new AlertDialog.Builder(this).setTitle("SpO₂ / pressione — laboratorio")
            .setMessage("Acquisisci RED + IR per la saturazione, RED o IR per la forma d'onda del polso. Abbina letture realmente ottenute da un pulsossimetro e/o misuratore da braccio validato. Il registro conserva l'associazione con il CSV grezzo. Non abbassare deliberatamente la saturazione e non modificare farmaci per produrre dati. Non viene stimata alcuna percentuale SpO₂ o pressione dal telefono.")
            .setPositiveButton("Abbina riferimenti",new DialogInterface.OnClickListener(){public void onClick(DialogInterface d,int w){pickReferenceSession();}})
            .setNeutralButton("Esporta registro",new DialogInterface.OnClickListener(){public void onClick(DialogInterface d,int w){
                File f=referenceFile();if(!f.isFile()){Toast.makeText(BioActivity.this,"Registro ancora vuoto",0).show();return;}
                exportFile=f;Intent i=new Intent(Intent.ACTION_CREATE_DOCUMENT).setType("text/tab-separated-values").addCategory(Intent.CATEGORY_OPENABLE);
                i.putExtra(Intent.EXTRA_TITLE,f.getName());startActivityForResult(i,202);
            }}).setNegativeButton("Chiudi",null).show();
    }
    private void pickReferenceSession(){
        final File[] files=dir().listFiles(new FilenameFilter(){public boolean accept(File d,String n){return n.startsWith("bio_")&&n.endsWith(".csv")&&new File(d,n+".txt").isFile();}});
        if(files==null||files.length==0){Toast.makeText(this,"Nessuna sessione completa. Esegui prima una misura ottica.",1).show();return;}
        Arrays.sort(files,new Comparator<File>(){public int compare(File a,File b){return Long.compare(b.lastModified(),a.lastModified());}});
        String[] names=new String[files.length];
        for(int i=0;i<files.length;i++)names[i]=new Date(files[i].lastModified())+"\n"+files[i].getName();
        new AlertDialog.Builder(this).setTitle("Seleziona il CSV della sessione").setItems(names,new DialogInterface.OnClickListener(){public void onClick(DialogInterface d,int w){referenceDialog(files[w]);}}).setNegativeButton("Annulla",null).show();
    }
    private EditText refField(LinearLayout l,String hint,boolean decimal,boolean signed){
        EditText e=new EditText(this);e.setHint(hint);e.setSingleLine(true);e.setInputType(android.text.InputType.TYPE_CLASS_NUMBER|(decimal?android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL:0)|(signed?android.text.InputType.TYPE_NUMBER_FLAG_SIGNED:0));l.addView(e);return e;
    }
    private String optionalNumber(EditText e,double min,double max){
        String s=e.getText().toString().trim().replace(',','.');
        if(s.isEmpty())return "";
        double v=Double.parseDouble(s);
        if(Double.isNaN(v)||Double.isInfinite(v)||v<min||v>max)throw new IllegalArgumentException("Valore fuori formato/intervallo di registrazione");
        return Double.toString(v);
    }
    private String tsv(String s){return s.replace('\t',' ').replace('\r',' ').replace('\n',' ');}
    private String readSummary(File selected)throws IOException{
        StringBuilder b=new StringBuilder();try(BufferedReader r=new BufferedReader(new FileReader(new File(dir(),selected.getName()+".txt")))){
            String line;while((line=r.readLine())!=null)b.append(line).append('\n');
        }return b.toString();
    }
    private void referenceDialog(final File selected){
        final String summary;try{summary=readSummary(selected);}catch(IOException e){Toast.makeText(this,"Riepilogo non leggibile",1).show();return;}
        if(!summary.contains("Rosso:")&&!summary.contains("Infrarosso:")&&!summary.contains("Verde:")&&!summary.contains("Blu:")){
            Toast.makeText(this,"Seleziona una sessione ottica PPG, non solo il battito nativo",1).show();return;
        }
        ScrollView scroll=new ScrollView(this);LinearLayout l=new LinearLayout(this);l.setOrientation(1);l.setPadding(dp(16),dp(8),dp(16),dp(8));scroll.addView(l);
        l.addView(label("Valori di strumenti esterni, NON stime S9. Campi vuoti ammessi; pressione: entrambi i valori. Il ritardo è rispetto alla fine del CSV; lascia vuoto se ignoto. Per una coppia di ricerca serve modello/condizioni annotati e una finestra stabile entro 5 s dal riferimento.",13,Color.LTGRAY));
        final EditText spo=refField(l,"SpO₂ esterna (%)",true,false);
        final EditText sys=refField(l,"Sistolica esterna (mmHg)",false,false);
        final EditText dia=refField(l,"Diastolica esterna (mmHg)",false,false);
        final EditText oDelay=refField(l,"SpO₂: ritardo in secondi (+/−)",false,true);
        final EditText pDelay=refField(l,"Pressione: ritardo in secondi (+/−)",false,true);
        final EditText note=new EditText(this);note.setHint("Modello strumenti / condizioni / note");l.addView(note);
        l.addView(label("Sessione "+selected.getName()+"\n"+summary,12,Color.LTGRAY));
        final AlertDialog dialog=new AlertDialog.Builder(this).setTitle("Riferimenti di ricerca").setView(scroll).setPositiveButton("Salva",null).setNegativeButton("Annulla",null).create();
        dialog.setOnShowListener(new DialogInterface.OnShowListener(){public void onShow(DialogInterface d){
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(new View.OnClickListener(){public void onClick(View v){
                try{
                    String a=optionalNumber(spo,0,100),b=optionalNumber(sys,1,400),c=optionalNumber(dia,1,300);
                    String o=optionalNumber(oDelay,-3600,3600),p=optionalNumber(pDelay,-3600,3600);
                    if(a.isEmpty()&&b.isEmpty()&&c.isEmpty())throw new IllegalArgumentException("Inserisci almeno un riferimento realmente misurato");
                    if(b.isEmpty()!=c.isEmpty())throw new IllegalArgumentException("Inserisci entrambi i valori pressori");
                    if(!b.isEmpty()&&Double.parseDouble(b)<=Double.parseDouble(c))throw new IllegalArgumentException("Verifica l'ordine sistolica/diastolica");
                    File ref=referenceFile();boolean header=!ref.exists()||ref.length()==0;
                    try(Writer out=new OutputStreamWriter(new FileOutputStream(ref,true),"UTF-8")){
                        if(header)out.write("session_csv\tinserimento_epoch_ms\tfile_ultima_modifica_epoch_ms\tspo2_riferimento_percento\tsistolica_riferimento_mmhg\tdiastolica_riferimento_mmhg\tspo2_offset_secondi_dichiarato\tpressione_offset_secondi_dichiarato\tnote\triepilogo_ottico_non_validato\n");
                        out.write(tsv(selected.getName())+"\t"+System.currentTimeMillis()+"\t"+selected.lastModified()+"\t"+a+"\t"+b+"\t"+c+"\t"+o+"\t"+p+"\t"+tsv(note.getText().toString())+"\t"+tsv(summary)+"\n");
                    }
                    boolean oxygen=false,pressure=false;
                    try{oxygen=appendPair(selected,"SpO2",a,"",o,note.getText().toString());pressure=appendPair(selected,"BP",b,c,p,note.getText().toString());}catch(IOException|RuntimeException ex){Toast.makeText(BioActivity.this,"Riferimento salvato; coppia strutturata non salvata: "+ex.getMessage(),1).show();dialog.dismiss();return;}
                    dialog.dismiss();Toast.makeText(BioActivity.this,"Riferimento salvato. Coppie ricerca: SpO₂ "+(oxygen?"sì":"no")+", BP "+(pressure?"sì":"no")+". Nessun modello clinico.",1).show();
                }catch(IOException|RuntimeException ex){Toast.makeText(BioActivity.this,"Non salvato: "+ex.getMessage(),1).show();}
            }});
        }});
        dialog.show();
    }

    @Override protected void onSaveInstanceState(Bundle b){super.onSaveInstanceState(b);if(exportFile!=null)b.putString("export",exportFile.getName());}
    @Override protected void onActivityResult(int request,int result,Intent data){
        super.onActivityResult(request,result,data);
        if(request!=202||result!=RESULT_OK||data==null||data.getData()==null||exportFile==null)return;
        try(InputStream in=new FileInputStream(exportFile);OutputStream out=getContentResolver().openOutputStream(data.getData())){
            if(out==null)throw new IOException("Destinazione non disponibile");byte[] buf=new byte[32768];int n;while((n=in.read(buf))!=-1)out.write(buf,0,n);
            Toast.makeText(this,"File esportato",1).show();
        }catch(IOException|RuntimeException e){Toast.makeText(this,"Errore esportazione: "+e,1).show();}
        finally{exportFile=null;}
    }
    private final class Wave extends View {
        final Paint p=new Paint(3);Wave(Context c){super(c);}
        @Override protected void onDraw(Canvas c){
            c.drawColor(0xff152229);p.setTextSize(dp(11));p.setColor(Color.LTGRAY);p.setStyle(Paint.Style.FILL);
            if(channels.isEmpty()){c.drawText("PPG grezzo / filtrato • nessun dato",dp(6),dp(16),p);return;}
            int rows=channels.size()*2-(channels.containsKey(NATIVE)?1:0),i=0;float h=getHeight()/(float)rows;
            for(Map.Entry<Integer,Channel> e:channels.entrySet()){
                Channel ch=e.getValue();if(e.getKey()==NATIVE){float[] all=ch.vals();int valid=0;for(float v:all)if(v>0)valid++;float[] good=new float[valid];int k=0;for(float v:all)if(v>0)good[k++]=v;drawTrace(c,good,i++*h,h,"BPM nativi (eventi positivi)",color(e.getKey()),false);continue;}drawTrace(c,ch.vals(),i++*h,h,name(e.getKey())+" grezzo",color(e.getKey()),false);
                float[] filtered=ch.result==null?new float[0]:ch.result.waveform;
                if(trend!=null&&trend.latest!=null){if(e.getKey()==65572&&trend.latest.redWave.length>0)filtered=trend.latest.redWave;if(e.getKey()==65571&&trend.latest.irWave.length>0)filtered=trend.latest.irWave;}
                drawTrace(c,filtered,i++*h,h,"filtrato",color(e.getKey()),true);
            }
        }
        private void drawTrace(Canvas c,float[] a,float top,float h,String label,int color,boolean filtered){
            int count=Math.min(a.length,filtered?400:800),s=a.length-count;float lo=Float.MAX_VALUE,hi=-Float.MAX_VALUE;
            for(int i=s;i<a.length;i++){lo=Math.min(lo,a[i]);hi=Math.max(hi,a[i]);}
            p.setColor(color);p.setTextSize(dp(10));p.setStyle(Paint.Style.FILL);c.drawText(label+(count>0?" "+fmt(lo,0)+"…"+fmt(hi,0):" —"),dp(4),top+dp(11),p);
            if(count<2)return;float y0=top+dp(12),height=Math.max(1,h-dp(14));
            Path path=new Path();for(int j=0;j<count;j++){float x=(getWidth()-2f)*j/(count-1),y=hi>lo?y0+height*(hi-a[s+j])/(hi-lo):y0+height/2;if(j==0)path.moveTo(x,y);else path.lineTo(x,y);}
            p.setStrokeWidth(1.6f);p.setStyle(Paint.Style.STROKE);c.drawPath(path,p);p.setStyle(Paint.Style.FILL);
        }
    }
}