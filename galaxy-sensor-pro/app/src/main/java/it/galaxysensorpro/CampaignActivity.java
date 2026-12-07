package it.galaxysensorpro;
import android.Manifest;
import android.app.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.hardware.*;
import android.os.*;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.util.*;
import java.util.zip.*;

public final class CampaignActivity extends Activity implements SensorEventListener {
    static final int[] TYPES={65572,65571,Sensor.TYPE_ACCELEROMETER,Sensor.TYPE_GYROSCOPE};
    static final String[] NAMES={"RED","IR","ACC","GYRO"};
    static final int EXPORT=924, PERM=925, LIMIT=12;
    static final long SECOND=1000000000L, WEEK=7L*86400000L;
    final Handler handler=new Handler();
    SensorManager sm;
    TextView status, progress;
    EditText instrument, arm, hand, systolic, diastolic, spo2, pulse, note;
    CheckBox setup;
    Button dry,begin,stop,cuffStart,cuffEnd,save,fail,export;
    File root, dir;
    BufferedWriter writer;
    int slot, phase=0; // 0 idle, 1 capture, 2 cuff start, 3 cuff end, 4 references
    long startNs,endNs,markerNs,cuffStartNs,cuffEndNs,epoch;
    boolean technical, transportOK, writeError;
    long[] first=new long[4],last=new long[4],gap=new long[4];
    int[] count=new int[4],bad=new int[4];
    Properties meta;
    final Runnable tick=new Runnable(){public void run(){
        if(phase!=1)return;
        long remaining=60-(SystemClock.elapsedRealtimeNanos()-startNs)/SECOND;
        status.setText("Acquisizione "+Math.max(0,remaining)+" s | RED "+count[0]+" IR "+count[1]+" ACC "+count[2]+" GYRO "+count[3]);
        if(remaining<=0) finishCapture(false,"");else handler.postDelayed(this,250);
    }};
    @Override public void onCreate(Bundle b){
        super.onCreate(b);
        sm=(SensorManager)getSystemService(SENSOR_SERVICE);
        root=new File(getFilesDir(),"bp_campaign_024");root.mkdirs();
        ScrollView scroll=new ScrollView(this);LinearLayout l=new LinearLayout(this);l.setOrientation(1);int pad=(int)(16*getResources().getDisplayMetrics().density);l.setPadding(pad,pad,pad,pad);scroll.addView(l);setContentView(scroll);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        label(l,"BP RESEARCH • 0.2.4",23);
        label(l,"Ricerca offline. Nessun valore di pressione o SpO2 stimato. Non utilizzare per decisioni sanitarie. Campagna personale: massimo 12 tentativi, non valida altre persone.",15);
        progress=label(l,"",18);status=label(l,"Prima esegui PROVA TECNICA (senza strumenti).",16);
        dry=button(l,"PROVA TECNICA — 60 s",new Runnable(){public void run(){startCapture(true);}});
        label(l,"Prima delle prove con riferimento: riposa 5 minuti, siediti con schiena e braccia sostenute, mano a livello del cuore; contatto leggero. Nessuna variazione provocata. Almeno un minuto tra le misure con bracciale.",15);
        instrument=edit(l,"Marca e modello misuratore + saturimetro (se usato)",false);
        arm=edit(l,"Braccio del bracciale (destro/sinistro)",false);
        hand=edit(l,"Mano sul telefono (opposta al bracciale)",false);
        setup=new CheckBox(this);setup.setText("Riposo, postura e contatto confermati");l.addView(setup);
        begin=button(l,"AVVIA SESSIONE — 60 s",new Runnable(){public void run(){startCapture(false);}});
        stop=button(l,"INTERROMPI ACQUISIZIONE",new Runnable(){public void run(){finishCapture(true,"Interruzione manuale");}});
        cuffStart=button(l,"1 • AVVIO BRACCIALE (premi al suo avvio)",new Runnable(){public void run(){if(phase==2){cuffStartNs=SystemClock.elapsedRealtimeNanos();phase=3;status.setText("Attendi il risultato del bracciale.");refresh();}}});
        cuffEnd=button(l,"2 • FINE BRACCIALE (risultato disponibile)",new Runnable(){public void run(){if(phase==3){cuffEndNs=SystemClock.elapsedRealtimeNanos();phase=4;status.setText("Inserisci i riferimenti realmente letti.");refresh();}}});
        systolic=edit(l,"Sistolica mmHg",true);diastolic=edit(l,"Diastolica mmHg",true);spo2=edit(l,"SpO2 % durante PPG (facoltativo)",true);pulse=edit(l,"BPM durante PPG (facoltativo)",true);note=edit(l,"Note, orario del riferimento ottico, eventuali anomalie",false);
        save=button(l,"3 • SALVA RIFERIMENTI",new Runnable(){public void run(){saveReferences();}});
        fail=button(l,"CHIUDI TENTATIVO SENZA RIFERIMENTI",new Runnable(){public void run(){if(phase>=2){complete("REFERENCE_MISSING");}}});
        export=button(l,"ESPORTA CAMPAGNA ZIP (anche prova tecnica)",new Runnable(){public void run(){Intent i=new Intent(Intent.ACTION_CREATE_DOCUMENT);i.addCategory(Intent.CATEGORY_OPENABLE);i.setType("application/zip");i.putExtra(Intent.EXTRA_TITLE,"GalaxySensorPro_BP_024_"+System.currentTimeMillis()+".zip");startActivityForResult(i,EXPORT);}});
        refresh();
    }
    TextView label(LinearLayout l,String s,int size){TextView t=new TextView(this);t.setText(s);t.setTextSize(size);l.addView(t);return t;}
    Button button(LinearLayout l,String s,final Runnable r){Button b=new Button(this);b.setText(s);b.setOnClickListener(new View.OnClickListener(){public void onClick(View v){r.run();}});l.addView(b);return b;}
    EditText edit(LinearLayout l,String hint,boolean numeric){EditText e=new EditText(this);e.setHint(hint);e.setSingleLine(true);if(numeric)e.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);l.addView(e);return e;}
    String val(EditText e){return e.getText().toString().trim();}
    int next(){for(int i=1;i<=LIMIT;i++)if(!new File(root,String.format(Locale.US,"slot_%02d",i)).exists())return i;return LIMIT+1;}
    String role(int s){return s<=4?"CHARACTERIZATION":s<=8?"HOLDOUT":"DELAYED";}
    boolean dryPassed(){return new File(root,"technical_transport_ok").isFile();}
    void refresh(){
        int n=next();progress.setText("Tentativi iniziati: "+(n-1)+"/12. "+(n<=LIMIT?"Prossimo: "+role(n):"Campagna terminata")+". Prova tecnica: "+(dryPassed()?"flussi verificati":"da eseguire"));
        dry.setEnabled(phase==0);begin.setEnabled(phase==0&&dryPassed()&&n<=LIMIT);
        stop.setEnabled(phase==1);cuffStart.setEnabled(phase==2);cuffEnd.setEnabled(phase==3);save.setEnabled(phase==4);fail.setEnabled(phase>=2);export.setEnabled(phase==0);
        instrument.setEnabled(phase==0);arm.setEnabled(phase==0);hand.setEnabled(phase==0);setup.setEnabled(phase==0);
        systolic.setEnabled(phase==4);diastolic.setEnabled(phase==4);spo2.setEnabled(phase==4);pulse.setEnabled(phase==4);note.setEnabled(phase>=2);
    }
    void startCapture(boolean test){
        if(phase!=0)return;
        if(checkSelfPermission(Manifest.permission.BODY_SENSORS)!=PackageManager.PERMISSION_GRANTED){requestPermissions(new String[]{Manifest.permission.BODY_SENSORS},PERM);status.setText("Concedi il permesso, poi premi di nuovo.");return;}
        slot=test?0:next();
        if(!test){
            if(!dryPassed()||slot>LIMIT)return;
            if(val(instrument).isEmpty()||!val(arm).matches("(?i)destro|sinistro")||!val(hand).matches("(?i)destra|sinistra|destro|sinistro")||val(arm).substring(0,3).equalsIgnoreCase(val(hand).substring(0,3))||!setup.isChecked()){status.setText("Completa i dati dello strumento, braccio e mano opposti, e conferma la postura.");return;}
            if(slot>=9){File prev=new File(root,"slot_08");if(System.currentTimeMillis()-prev.lastModified()<WEEK){status.setText("Blocco differito: attendi almeno 7 giorni dall'ottavo tentativo.");return;}}
            if(slot>1){File prev=new File(root,String.format(Locale.US,"slot_%02d",slot-1));if(System.currentTimeMillis()-prev.lastModified()<60000){status.setText("Attendi almeno un minuto dall'ultimo tentativo.");return;}}
        }
        technical=test;epoch=System.currentTimeMillis();dir=new File(root,test?"technical_"+epoch:String.format(Locale.US,"slot_%02d",slot));if(!dir.mkdir()){status.setText("Impossibile creare la sessione.");return;}
        if(test)new File(root,"technical_transport_ok").delete();
        meta=new Properties();meta.setProperty("slot",Integer.toString(slot));meta.setProperty("role",test?"TECHNICAL":role(slot));meta.setProperty("epoch_ms",Long.toString(epoch));meta.setProperty("firmware",Build.FINGERPRINT);meta.setProperty("model",Build.MODEL);meta.setProperty("app_version","0.2.4");meta.setProperty("reference_device",val(instrument));meta.setProperty("arm_cuff",val(arm));meta.setProperty("hand_ppg",val(hand));meta.setProperty("setup_confirmed",Boolean.toString(setup.isChecked()));meta.setProperty("state","INCOMPLETE");
        Arrays.fill(first,0);Arrays.fill(last,0);Arrays.fill(gap,0);Arrays.fill(count,0);Arrays.fill(bad,0);writeError=false;transportOK=false;endNs=markerNs=cuffStartNs=cuffEndNs=0;
        systolic.setText("");diastolic.setText("");spo2.setText("");pulse.setText("");note.setText("");
        try{
            store();
            writer=new BufferedWriter(new OutputStreamWriter(new FileOutputStream(new File(dir,"signals.csv")),"UTF-8"),65536);
            writer.write("timestamp_ns,elapsed_ns,sensor_type,accuracy,channel_count,values_semicolon_separated\n");
            startNs=SystemClock.elapsedRealtimeNanos();phase=1;
            for(int j=0;j<TYPES.length;j++){Sensor s=null;for(Sensor candidate:sm.getSensorList(Sensor.TYPE_ALL)){if(candidate.getType()==TYPES[j]){s=candidate;break;}}if(s==null){finishCapture(true,"Sensore assente: "+NAMES[j]);return;}meta.setProperty("sensor_"+NAMES[j],s.getName());meta.setProperty("vendor_"+NAMES[j],s.getVendor());if(!sm.registerListener(this,s,10000)){finishCapture(true,"Registrazione negata: "+NAMES[j]);return;}}
            handler.post(tick);refresh();
        }catch(Exception e){finishCapture(true,"Errore acquisizione: "+e.getClass().getSimpleName());}
    }
    void store()throws IOException{File temp=new File(dir,"session.tmp");try(FileOutputStream o=new FileOutputStream(temp)){meta.store(o,"Galaxy Sensor Pro research");o.getFD().sync();}if(!temp.renameTo(new File(dir,"session.properties")))throw new IOException("metadata rename");}
    @Override public void onSensorChanged(SensorEvent e){
        if(phase!=1||writer==null)return;int j=-1;for(int k=0;k<TYPES.length;k++)if(e.sensor.getType()==TYPES[k])j=k;if(j<0||e.timestamp<startNs)return;
        int n=j<2?1:3;
        if(e.values.length<n){bad[j]++;return;}
        if(last[j]>0&&e.timestamp<=last[j])bad[j]++;
        if(first[j]==0)first[j]=e.timestamp;else gap[j]=Math.max(gap[j],e.timestamp-last[j]);last[j]=e.timestamp;count[j]++;
        for(int k=0;k<n;k++)if(Float.isNaN(e.values[k])||Float.isInfinite(e.values[k]))bad[j]++;
        try{StringBuilder line=new StringBuilder();line.append(e.timestamp).append(',').append(e.timestamp-first[j]).append(',').append(TYPES[j]).append(',').append(e.accuracy).append(',').append(e.values.length).append(',');for(int k=0;k<e.values.length;k++){if(k>0)line.append(';');line.append(e.values[k]);}line.append('\n');writer.write(line.toString());}catch(IOException ex){writeError=true;finishCapture(true,"Errore scrittura");}
    }
    @Override public void onAccuracyChanged(Sensor s,int accuracy){}
    void finishCapture(boolean abort,String reason){
        handler.removeCallbacks(tick);sm.unregisterListener(this);endNs=SystemClock.elapsedRealtimeNanos();markerNs=endNs;
        if(writer!=null){try{writer.close();}catch(IOException ex){writeError=true;}writer=null;}
        transportOK=!abort&&!writeError;
        StringBuilder info=new StringBuilder(reason);
        for(int j=0;j<4;j++){
            double span=(last[j]-first[j])/(double)SECOND,rate=span>0?(count[j]-1)/span:0;
            boolean ok=span>=55&&rate>=(j<2?50:40)&&gap[j]<=100000000L&&bad[j]==0&&first[j]-startNs<=3*SECOND&&endNs-last[j]<=2*SECOND;
            transportOK&=ok;meta.setProperty(NAMES[j]+"_count",Integer.toString(count[j]));meta.setProperty(NAMES[j]+"_rate",Double.toString(rate));meta.setProperty(NAMES[j]+"_gap_ns",Long.toString(gap[j]));meta.setProperty(NAMES[j]+"_bad",Integer.toString(bad[j]));meta.setProperty(NAMES[j]+"_first_ns",Long.toString(first[j]));meta.setProperty(NAMES[j]+"_last_ns",Long.toString(last[j]));
            info.append("\n").append(NAMES[j]).append(": ").append(String.format(Locale.US,"%.1f Hz, %d campioni, %s",rate,count[j],ok?"OK":"NON OK"));
        }
        if(transportOK){markerNs=Long.MAX_VALUE;for(long t:last)markerNs=Math.min(markerNs,t);}
        meta.setProperty("capture_start_ns",Long.toString(startNs));meta.setProperty("capture_end_ns",Long.toString(endNs));meta.setProperty("ppg_marker_ns",Long.toString(markerNs));meta.setProperty("transport_ok",Boolean.toString(transportOK));meta.setProperty("capture_note",reason);
        status.setText((transportOK?"Flussi acquisiti. Non è verifica fisiologica.":"Acquisizione incompleta.")+info);
        if(technical||!transportOK){complete(transportOK?"TECHNICAL_TRANSPORT_OK":"CAPTURE_FAILED");return;}
        phase=2;meta.setProperty("state","AWAITING_REFERENCE");try{store();}catch(IOException e){complete("METADATA_ERROR");return;}status.append("\nAvvia subito il bracciale sull'altro braccio e premi il pulsante 1.");refresh();
    }
    void saveReferences(){
        if(phase!=4)return;
        try{
            int s=Integer.parseInt(val(systolic)),d=Integer.parseInt(val(diastolic));
            if(s<=d||d<=0||s>350)throw new IllegalArgumentException();
            if(!val(spo2).isEmpty()){int x=Integer.parseInt(val(spo2));if(x<1||x>100)throw new IllegalArgumentException();}
            if(!val(pulse).isEmpty()){int x=Integer.parseInt(val(pulse));if(x<1||x>300)throw new IllegalArgumentException();}
            meta.setProperty("sbp",Integer.toString(s));meta.setProperty("dbp",Integer.toString(d));meta.setProperty("spo2",val(spo2));meta.setProperty("pulse",val(pulse));
            boolean timing=cuffStartNs>=markerNs&&cuffStartNs-markerNs<=10*SECOND&&cuffEndNs>cuffStartNs&&cuffEndNs-cuffStartNs<=120*SECOND;
            complete(timing?"REFERENCE_RECORDED":"REFERENCE_TIMING_OUTSIDE_GATE");
        }catch(Exception e){status.setText("Controlla i valori inseriti; riporta quelli effettivamente letti.");}
    }
    void complete(String state){
        if(meta!=null){meta.setProperty("state",state);meta.setProperty("cuff_start_ns",Long.toString(cuffStartNs));meta.setProperty("cuff_end_ns",Long.toString(cuffEndNs));meta.setProperty("note",val(note));try{store();if(technical&&state.equals("TECHNICAL_TRANSPORT_OK")){try(FileOutputStream f=new FileOutputStream(new File(root,"technical_transport_ok"))){f.write(dir.getName().getBytes("UTF-8"));}}}catch(IOException e){status.append("\nERRORE salvataggio metadati.");}}
        if(dir!=null)dir.setLastModified(System.currentTimeMillis());
        phase=0;status.append("\nStato: "+state);refresh();
    }
    @Override protected void onPause(){if(phase==1)finishCapture(true,"App in background");else if(phase>=2)complete("REFERENCE_INTERRUPTED");super.onPause();}
    @Override protected void onActivityResult(int request,int result,Intent data){
        super.onActivityResult(request,result,data);if(request!=EXPORT||result!=RESULT_OK||data==null||data.getData()==null)return;
        try(OutputStream out=getContentResolver().openOutputStream(data.getData());ZipOutputStream zip=new ZipOutputStream(out)){
            zip.putNextEntry(new ZipEntry("README.txt"));zip.write(("Galaxy Sensor Pro 0.2.4 — ricerca, no diagnosi. 4 caratterizzazione / 4 verifica / 4 differite. Tentativi iniziati: "+(next()-1)+". Timestamp ns Android. Gate trasporto non prova clinica. Tutti i tentativi inclusi; nessun valore BP stimato.\n").getBytes("UTF-8"));zip.closeEntry();
            addZip(zip,root,"");status.setText("ZIP esportato.");
        }catch(Exception e){status.setText("Esportazione fallita: "+e.getClass().getSimpleName());}
    }
    void addZip(ZipOutputStream z,File folder,String prefix)throws IOException{
        File[] files=folder.listFiles();if(files==null)throw new IOException("Directory");byte[] b=new byte[32768];
        for(File f:files){String name=prefix+f.getName();if(f.isDirectory()){addZip(z,f,name+"/");continue;}z.putNextEntry(new ZipEntry(name));try(FileInputStream in=new FileInputStream(f)){int n;while((n=in.read(b))!=-1)z.write(b,0,n);}z.closeEntry();}
    }
}
