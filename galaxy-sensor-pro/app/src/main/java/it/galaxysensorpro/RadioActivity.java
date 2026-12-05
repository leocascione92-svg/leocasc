package it.galaxysensorpro;
import android.app.*;
import android.content.*;
import android.os.*;
import android.graphics.Color;
import android.view.*;
import android.widget.*;
import java.lang.reflect.*;
import java.util.*;
import java.util.concurrent.*;

/** Experimental FM frontend; never disables framework access checks. */
public final class RadioActivity extends Activity {
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private Object service;
    private Method on,off,isOn,tune,current,seekUp,seekDown,speaker,rds,rdsState,spacing;
    private volatile boolean scanCancel=false;private boolean tuned=false;
    private boolean owned=false;
    private volatile boolean closing=false;
    private EditText frequency;
    private TextView status,log;
    private LinearLayout favorites;
    private final StringBuilder trace=new StringBuilder();
    private int dp(int n){return Math.round(n*getResources().getDisplayMetrics().density);}
    private TextView label(String t,int size){TextView v=new TextView(this);v.setText(t);v.setTextSize(size);v.setTextColor(Color.WHITE);v.setPadding(0,dp(6),0,dp(6));return v;}
    private void button(LinearLayout root,String text,View.OnClickListener cb){Button b=new Button(this);b.setText(text);b.setOnClickListener(cb);root.addView(b);}
    @Override public void onCreate(Bundle b){
        super.onCreate(b);
        ScrollView scroll=new ScrollView(this);LinearLayout root=new LinearLayout(this);root.setOrientation(1);root.setPadding(dp(16),dp(10),dp(16),dp(16));scroll.addView(root);setContentView(scroll);
        TextView title=label("RADIO LAB / FM",24);title.setTextColor(0xff76d7c8);root.addView(title);
        root.addView(label("Ricevitore hardware sperimentale • nessun Internet. Collega cuffie cablate come antenna. Chiudi altre app radio.",14));
        status=label("Interfaccia da verificare",16);root.addView(status);
        frequency=new EditText(this);frequency.setInputType(android.text.InputType.TYPE_CLASS_NUMBER|android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL);
        frequency.setText(String.format(Locale.US,"%.1f",getPreferences(0).getInt("last_khz",100000)/1000.0));
        setVolumeControlStream(android.media.AudioManager.STREAM_MUSIC);frequency.setTextSize(34);frequency.setSingleLine(true);root.addView(frequency);
        root.addView(label("MHz • banda 87,5–108,0 • passo 0,1 MHz",13));
        LinearLayout row=new LinearLayout(this);
        Button minus=new Button(this);minus.setText("−");minus.setOnClickListener(new View.OnClickListener(){public void onClick(View v){step(-100);}});row.addView(minus,new LinearLayout.LayoutParams(0,-2,1));
        Button plus=new Button(this);plus.setText("+");plus.setOnClickListener(new View.OnClickListener(){public void onClick(View v){step(100);}});row.addView(plus,new LinearLayout.LayoutParams(0,-2,1));root.addView(row);
        button(root,"ACCENDI E SINTONIZZA",new View.OnClickListener(){public void onClick(View v){final int khz=readKhz();if(khz<0)return;submit("Accensione",new Action(){public void run()throws Exception{
            resolve();if(isOn==null||on==null||off==null)throw new IllegalStateException("Metodi di accensione/stato/spegnimento non tutti esposti");
            if(state()){if(!owned)throw new IllegalStateException("Ricevitore già acceso da altra app; chiuderla");}
            else {owned=true;Object r=on.invoke(service);append("enableRadio(): "+String.valueOf(r));
            if(!state()){owned=false;throw new IllegalStateException("Accensione non confermata da isRadioEnabled()");}}
            tuneTo(khz);
        }});}});
        button(root,"SINTONIZZA",new View.OnClickListener(){public void onClick(View v){final int khz=readKhz();if(khz<0)return;submit("Sintonia",new Action(){public void run()throws Exception{
            resolve();if(!owned||!state())throw new IllegalStateException("Accendi prima il ricevitore in questa app");
            tuneTo(khz);
        }});}});
        button(root,"CERCA STAZIONE SUCCESSIVA",new View.OnClickListener(){public void onClick(View v){seek(true);}});
        button(root,"CERCA STAZIONE PRECEDENTE",new View.OnClickListener(){public void onClick(View v){seek(false);}});
        button(root,"SCANSIONE STAZIONI (seek, max 50)",new View.OnClickListener(){public void onClick(View v){scanCancel=false;submit("Scansione",new Action(){public void run()throws Exception{scanStations();}});}});
        button(root,"INTERROMPI SCANSIONE",new View.OnClickListener(){public void onClick(View v){scanCancel=true;}});
        android.media.AudioManager audio=(android.media.AudioManager)getSystemService(AUDIO_SERVICE);
        root.addView(label("Volume multimediale Android (effetto FM da verificare)",13));
        if(audio!=null){final android.media.AudioManager am=audio;SeekBar volume=new SeekBar(this);volume.setMax(am.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC));volume.setProgress(am.getStreamVolume(android.media.AudioManager.STREAM_MUSIC));
            volume.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){public void onProgressChanged(SeekBar s,int p,boolean user){if(user)try{am.setStreamVolume(android.media.AudioManager.STREAM_MUSIC,p,0);}catch(RuntimeException e){Toast.makeText(RadioActivity.this,e.toString(),0).show();}}public void onStartTrackingTouch(SeekBar s){}public void onStopTrackingTouch(SeekBar s){}});root.addView(volume);}
        button(root,"ALTOPARLANTE",new View.OnClickListener(){public void onClick(View v){route(true);}});
        button(root,"CUFFIE",new View.OnClickListener(){public void onClick(View v){route(false);}});
        button(root,"ABILITA RDS (TEST)",new View.OnClickListener(){public void onClick(View v){submit("RDS",new Action(){public void run()throws Exception{
            requireOwned();if(rds==null)throw new NoSuchMethodException("RDS non esposto");
            rds.invoke(service,true);append("RDS richiesto; stato: "+(rdsState==null?"non esposto":String.valueOf(rdsState.invoke(service)))+". Ricezione nome/testo non ancora disponibile.");
        }});}});
        button(root,"SPEGNI",new View.OnClickListener(){public void onClick(View v){scanCancel=true;submit("Spegnimento",new Action(){public void run()throws Exception{powerDown();}});}});
        button(root,"SALVA FREQUENZA",new View.OnClickListener(){public void onClick(View v){
            int khz=readKhz();if(khz<0)return;
            Set<String> s=new TreeSet<>(getPreferences(0).getStringSet("presets",Collections.<String>emptySet()));s.add(""+khz);
            getPreferences(0).edit().putStringSet("presets",s).apply();refreshFavorites();
        }});
        favorites=new LinearLayout(this);favorites.setOrientation(1);root.addView(favorites);refreshFavorites();
        button(root,"DIAGNOSTICA METODI / STATO",new View.OnClickListener(){public void onClick(View v){submit("Diagnostica",new Action(){public void run()throws Exception{resolve();describe();}});}});
        button(root,"APRI RADIO ORIGINALE / NEXTRADIO",new View.OnClickListener(){public void onClick(View v){
            for(String pkg:new String[]{"com.sec.android.app.fm","com.nextradioapp.nextradio"}){
                Intent i=getPackageManager().getLaunchIntentForPackage(pkg);if(i!=null){startActivity(i);return;}}
            Toast.makeText(RadioActivity.this,"Nessuna app radio riconosciuta installata",1).show();
        }});
        button(root,"CONDIVIDI LOG",new View.OnClickListener(){public void onClick(View v){
            startActivity(Intent.createChooser(new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT,log.getText().toString()),"Log FM"));
        }});
        log=label("Nessuna operazione",13);log.setTextIsSelectable(true);root.addView(log);
        submit("Inventario FM",new Action(){public void run()throws Exception{resolve();describe();}});
    }
    private int readKhz(){try{double mhz=Double.parseDouble(frequency.getText().toString().trim().replace(',','.'));if(Double.isNaN(mhz)||mhz<87.5||mhz>108)throw new IllegalArgumentException();return (int)Math.round(mhz*1000);}catch(Exception e){Toast.makeText(this,"Inserisci 87,5–108 MHz",0).show();return -1;}}
    private void step(int d){int k=readKhz();if(k>0)frequency.setText(String.format(Locale.US,"%.1f",Math.max(87500,Math.min(108000,k+d))/1000.0));}
    private void refreshFavorites(){
        favorites.removeAllViews();favorites.addView(label("Preferiti locali (tocca per selezionare)",14));
        for(String s:new TreeSet<>(getPreferences(0).getStringSet("presets",Collections.<String>emptySet()))){
            final String mhz=String.format(Locale.US,"%.3f",Integer.parseInt(s)/1000.0);
            Button b=new Button(this);b.setText(mhz+" MHz");b.setOnClickListener(new View.OnClickListener(){public void onClick(View v){frequency.setText(mhz);final int k=readKhz();if(k>0)submit("Preferito",new Action(){public void run()throws Exception{if(owned&&state())tuneTo(k);}});}});favorites.addView(b);
        }
    }
    private void remember(final long k){
        if(k<87500||k>108000)return;
        getPreferences(0).edit().putInt("last_khz",(int)k).apply();
        runOnUiThread(new Runnable(){public void run(){frequency.setText(String.format(Locale.US,"%.3f",k/1000.0));}});
    }
    private void tuneTo(int khz)throws Exception{
        requireOwned();if(tune==null)throw new NoSuchMethodException("tune(long) non esposto");
        tuned=false;Object r=tune.invoke(service,(long)khz);append("tune("+khz+"): "+String.valueOf(r));
        if(!Boolean.TRUE.equals(r))throw new IllegalStateException("Sintonia non confermata");
        long actual=khz;if(current!=null){Object x=current.invoke(service);append("getCurrentChannel(): "+x);if(x instanceof Number)actual=((Number)x).longValue();}
        if(actual<87500||actual>108000)throw new IllegalStateException("Canale restituito fuori banda");
        tuned=true;remember(actual);
    }
    private void scanStations()throws Exception{
        requireOwned();if(seekUp==null||current==null)throw new NoSuchMethodException("Seek/stato canale non esposti");
        if(!tuned)throw new IllegalStateException("Sintonizza prima di scansionare");
        long initial=((Number)current.invoke(service)).longValue();
        Set<String> found=new LinkedHashSet<>();long last=initial;
        for(int i=0;i<50&&!scanCancel&&!closing;i++){
            Object r=seekUp.invoke(service);append("seekUp: "+r);
            long k=((Number)current.invoke(service)).longValue();
            if(k<87500||k>108000||k==last||found.contains(""+k))break;
            found.add(""+k);last=k;if(k==initial)break;
        }
        Set<String> saved=new TreeSet<>(getPreferences(0).getStringSet("presets",Collections.<String>emptySet()));saved.addAll(found);
        getPreferences(0).edit().putStringSet("presets",saved).apply();
        append("Scansione: "+found.size()+" frequenze rilevate (audio non verificato)"+(scanCancel?" • interrotta":""));
        if(!scanCancel&&!closing&&initial>=87500&&initial<=108000)tuneTo((int)initial);
        else if(last>=87500&&last<=108000)remember(last);
        runOnUiThread(new Runnable(){public void run(){refreshFavorites();}});
    }
    private void requireOwned()throws Exception{resolve();if(!owned||!state())throw new IllegalStateException("Accendi prima la radio in questa app");}
    private void seek(final boolean up){submit(up?"Ricerca avanti":"Ricerca indietro",new Action(){public void run()throws Exception{
        requireOwned();Method m=up?seekUp:seekDown;if(m==null)throw new NoSuchMethodException("Ricerca non esposta");
        Object r=m.invoke(service);append("seek: "+String.valueOf(r));
        if(current!=null){Object result=current.invoke(service);append("getCurrentChannel(): "+String.valueOf(result));if(result instanceof Number){
            final long k=((Number)result).longValue();if(k>=87500&&k<=108000){tuned=true;remember(k);}
        }}
    }});}
    private void route(final boolean external){submit(external?"Altoparlante":"Cuffie",new Action(){public void run()throws Exception{
        requireOwned();if(speaker==null)throw new NoSuchMethodException("Routing non esposto");
        Object r=speaker.invoke(service,external);append("setSpeakerEnabled("+external+"): "+String.valueOf(r));
        if(!Boolean.TRUE.equals(r)){append("Il driver ha rifiutato il routing.");return;}
        append("Routing accettato dal driver; verifica audio. Se resta in cuffia il firmware può limitarlo.");
    }});}
    private interface Action{void run()throws Exception;}
    private void submit(final String title,final Action a){
        if(closing)return;
        worker.execute(new Runnable(){public void run(){if(closing)return;try{append(title);a.run();}
            catch(Exception|LinkageError e){Throwable cause=e instanceof InvocationTargetException&&e.getCause()!=null?e.getCause():e;append(cause.getClass().getName()+": "+String.valueOf(cause.getMessage()));}
            finally{updateStatus();}}});
    }
    private void append(String s){
        trace.append(s).append('\n');if(trace.length()>16000)trace.delete(0,trace.length()-16000);
        final String text=trace.toString();runOnUiThread(new Runnable(){public void run(){if(log!=null)log.setText(text);}});
    }
    private Method method(String name,Class<?>...args){try{return service.getClass().getMethod(name,args);}catch(Exception|LinkageError e){return null;}}
    private void resolve(){
        if(service!=null)return;
        service=getSystemService("FMPlayer");
        if(service==null)throw new IllegalStateException("FMPlayer non esposto");
        on=method("enableRadio");off=method("disableRadio");isOn=method("isRadioEnabled");tune=method("tune",long.class);current=method("getCurrentChannel");
        seekUp=method("seekUp");seekDown=method("seekDown");speaker=method("setSpeakerEnabled",boolean.class);rds=method("setRadioDataSystemEnabled",boolean.class);rdsState=method("isRadioDataSystemEnabled");spacing=method("setChannelSpacing",int.class);
        if(isOn!=null&&isOn.getReturnType()!=boolean.class&&isOn.getReturnType()!=Boolean.class)isOn=null;
    }
    private boolean state()throws Exception{if(isOn==null)throw new IllegalStateException("Stato FM non esposto");return Boolean.TRUE.equals(isOn.invoke(service));}
    private void describe(){
        append(service.getClass().getName());TreeSet<String> names=new TreeSet<>();
        for(Method m:service.getClass().getMethods()){
            String n=m.getName().toLowerCase(Locale.ROOT);
            if(n.contains("tune")||n.contains("scan")||n.contains("seek")||n.contains("rds")||n.contains("channel")||n.contains("speaker")||n.contains("antenna")||n.contains("radio")||n.contains("listener")||n.contains("event")||n.equals("on")||n.equals("off")||n.equals("ison"))names.add(m.toGenericString());
        }
        for(String s:names)append(s);
        append("Metodi richiesti: enableRadio="+(on!=null)+" disableRadio="+(off!=null)+" isRadioEnabled="+(isOn!=null)+" tune(long)="+(tune!=null));
    }
    private void updateStatus(){String s="Stato non confermato";try{if(service!=null&&isOn!=null)s=state()?"Ricevitore acceso (audio non verificato)":"Ricevitore spento";}catch(Exception|LinkageError e){s="Stato non accessibile";}final String x=s;runOnUiThread(new Runnable(){public void run(){if(status!=null)status.setText(x);}});}
    private void powerDown()throws Exception{
        if(!owned){append("Nessuna accensione di questa app da spegnere");return;}
        if(off==null)throw new IllegalStateException("disableRadio() non esposto");
        Object r=off.invoke(service);append("disableRadio(): "+String.valueOf(r));
        if(!state()){owned=false;tuned=false;}else append("Spegnimento non confermato");
    }
    @Override protected void onPause(){super.onPause();scanCancel=true;if(!worker.isShutdown())worker.execute(new Runnable(){public void run(){try{powerDown();}catch(Exception|LinkageError e){append("Stop FM: "+e);}updateStatus();}});}
    @Override protected void onDestroy(){closing=true;worker.shutdown();super.onDestroy();}
}