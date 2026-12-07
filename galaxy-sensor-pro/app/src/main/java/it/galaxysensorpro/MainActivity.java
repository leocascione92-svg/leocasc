package it.galaxysensorpro;
import android.Manifest;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import android.graphics.Color;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.widget.Spinner;
import android.widget.AdapterView;
import android.app.AlertDialog;
import android.hardware.camera2.CameraManager;
import android.net.Uri;
import java.io.*;
import java.util.ArrayDeque;
import java.util.Comparator;
import java.lang.reflect.Method;
import android.view.View;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/** Diagnostic only. No private API bypass, network access, or medical estimates. */
public final class MainActivity extends Activity implements SensorEventListener {
    private static final String VERSION = "0.2.4";
    private static final String SAMSUNG_PPG = "com.samsung.permission.SSENSOR_HRM_RAW_PPG";
    private static final int REQUEST_BODY = 100;
    private static final int REQUEST_STEPS = 101, EXPORT_CSV = 102;
    private static final String ACTIVITY_PERMISSION = "android.permission.ACTIVITY_RECOGNITION";
    private final int[] periods = {20000,10000,5000,0,100000};
    private final List<Sensor> visible = new ArrayList<>();
    private Spinner category, rateChoice;
    private Trace graph;
    private BufferedWriter recording;
    private File currentFile, exportFile;
    private long recorded;
    private String recordState = "Registrazione ferma";
    private final List<String> testResults = new ArrayList<>();
    private final List<Sensor> sensors = new ArrayList<>();
    private SensorManager manager;
    private ArrayAdapter<String> adapter;
    private TextView status, inventory;
    private Sensor active;
    private long count, firstNs, lastNs, lastUiMs;
    private String lastReading = "Nessuna acquisizione effettuata.";
    private String outcome = "Nessun sensore selezionato.";
    private String inventoryError = "";

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        manager = (SensorManager) getSystemService(Context.SENSOR_SERVICE);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(16), dp(12), dp(16), dp(8));
        root.setBackgroundColor(Color.rgb(16, 25, 30));
        setContentView(root);
        TextView header = label("GALAXY SENSOR PRO  /  " + VERSION, 20);
        header.setTextColor(Color.rgb(118, 215, 200));
        root.addView(header);
        root.addView(label("Laboratori · dati reali offline", 13));
        addButton(root,"BP RESEARCH — 12 SESSIONI",new View.OnClickListener(){public void onClick(View v){startActivity(new Intent(MainActivity.this,CampaignActivity.class));}});
        addButton(root,"BIO LAB — POLSO / PPG",new View.OnClickListener(){public void onClick(View v){startActivity(new Intent(MainActivity.this,BioActivity.class));}});
        addButton(root,"RADIO LAB — FM",new View.OnClickListener(){public void onClick(View v){startActivity(new Intent(MainActivity.this,RadioActivity.class));}});
        inventory = label("", 13);
        root.addView(inventory);
        LinearLayout filters = new LinearLayout(this);
        category = new Spinner(this);
        rateChoice = new Spinner(this);
        category.setAdapter(new ArrayAdapter<String>(this, android.R.layout.simple_spinner_dropdown_item,
                new String[]{"Tutti","Ottico / Bio","Movimento","Luce / Ambiente","Altri"}));
        rateChoice.setAdapter(new ArrayAdapter<String>(this, android.R.layout.simple_spinner_dropdown_item,
                new String[]{"50 Hz","100 Hz","200 Hz","Max","10 Hz"}));
        filters.addView(category,new LinearLayout.LayoutParams(0,-2,1.3f));
        filters.addView(rateChoice,new LinearLayout.LayoutParams(0,-2,1f));
        root.addView(filters);
        status = label("Tocca un sensore per avviare la lettura.", 14);
        status.setMaxLines(5);
        status.setTextIsSelectable(true);
        status.setPadding(dp(8), dp(8), dp(8), dp(8));
        status.setBackgroundColor(Color.rgb(30, 45, 54));
        root.addView(status);
        graph = new Trace(this);
        root.addView(graph,new LinearLayout.LayoutParams(-1,dp(110)));
        LinearLayout row1 = new LinearLayout(this);
        addSmall(row1,"PERMESSI",new View.OnClickListener(){ public void onClick(View v){ permissionsDialog(); }});
        addSmall(row1,"STOP",new View.OnClickListener(){ public void onClick(View v){ stop("Acquisizione arrestata."); }});
        addSmall(row1,"REG / STOP",new View.OnClickListener(){ public void onClick(View v){ toggleRecording(); }});
        root.addView(row1);
        LinearLayout row2 = new LinearLayout(this);
        addSmall(row2,"CSV",new View.OnClickListener(){ public void onClick(View v){ chooseExport(); }});
        addSmall(row2,"REPORT",new View.OnClickListener(){ public void onClick(View v){ share(); }});
        addSmall(row2,"FM / IR",new View.OnClickListener(){ public void onClick(View v){ new AlertDialog.Builder(MainActivity.this).setTitle("Interfacce FM / fotocamere").setMessage(interfaceReport()).setPositiveButton("OK",null).show(); }});
        root.addView(row2);
        ListView list = new ListView(this);
        adapter = new ArrayAdapter<>(this, android.R.layout.simple_list_item_1, new ArrayList<String>());
        list.setAdapter(adapter);
        list.setOnItemClickListener(new android.widget.AdapterView.OnItemClickListener() {
            @Override public void onItemClick(android.widget.AdapterView<?> parent, View view, int position, long id) {
                if (position >= 0 && position < visible.size()) select(visible.get(position));
            }
        });
        root.addView(list, new LinearLayout.LayoutParams(-1, 0, 1f));
        refresh();
        category.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener(){
            public void onItemSelected(AdapterView<?> p,View v,int pos,long id){ if(adapter!=null) filter(); }
            public void onNothingSelected(AdapterView<?> p){}
        });
        rateChoice.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener(){
            public void onItemSelected(AdapterView<?> p,View v,int pos,long id){ if(active!=null) { Sensor old=active; select(old); } }
            public void onNothingSelected(AdapterView<?> p){}
        });
    }
    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }
    private TextView label(String text, int sp) {
        TextView v = new TextView(this); v.setText(text); v.setTextSize(sp);
        v.setTextColor(Color.WHITE); v.setPadding(0, dp(4), 0, dp(4)); return v;
    }
    private void addButton(LinearLayout root, String text, View.OnClickListener listener) {
        Button button = new Button(this); button.setText(text); button.setOnClickListener(listener);
        root.addView(button, new LinearLayout.LayoutParams(-1, -2));
    }
    private String permission(String name) {
        try { return checkSelfPermission(name) == PackageManager.PERMISSION_GRANTED ? "concesso" : "negato/non disponibile"; }
        catch (RuntimeException e) { return error(e); }
    }
    private static String error(RuntimeException e) {
        return e.getClass().getSimpleName() + ": " + String.valueOf(e.getMessage());
    }
    private void refreshAndRequest() {
        stop("Elenco aggiornato; seleziona un sensore.");
        refresh();
        permissionsDialog();
    }
    @Override public void onRequestPermissionsResult(int code, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(code, permissions, results);
        if (code == REQUEST_BODY || code == REQUEST_STEPS) { refresh(); status.setText("Permessi aggiornati. Seleziona nuovamente il sensore."); }
    }
    private void refresh() {
        sensors.clear(); adapter.clear(); inventoryError = "";
        if (manager != null) {
            try { sensors.addAll(manager.getSensorList(Sensor.TYPE_ALL)); }
            catch (RuntimeException e) { inventoryError = error(e); }
        } else inventoryError = "SensorManager non disponibile.";
        filter();
        inventory.setText(sensors.size() + " sensori esposti · BODY_SENSORS: " + permission(Manifest.permission.BODY_SENSORS) +
                (inventoryError.isEmpty() ? "" : "\n" + inventoryError));
    }
    private void select(Sensor s) {
        stop("Cambio sensore.");
        count = firstNs = lastNs = lastUiMs = 0;
        lastReading = "Nessun campione da " + s.getName();
        if (manager == null) { status.setText(outcome = "SensorManager non disponibile."); return; }
        graph.clear();
        if (isBio(s) && checkSelfPermission(Manifest.permission.BODY_SENSORS) != PackageManager.PERMISSION_GRANTED) {
            status.setText(outcome = "Autorizza Sensori corporei e seleziona di nuovo.");
            requestPermissions(new String[]{Manifest.permission.BODY_SENSORS}, REQUEST_BODY);
            return;
        }
        if (Build.VERSION.SDK_INT >= 29 && (s.getType()==18 || s.getType()==19) && checkSelfPermission(ACTIVITY_PERMISSION)!=PackageManager.PERMISSION_GRANTED){
            status.setText(outcome="Autorizza Attività fisica e seleziona di nuovo.");
            requestPermissions(new String[]{ACTIVITY_PERMISSION}, REQUEST_STEPS);return;
        }
        try {
            if (s.getReportingMode() == Sensor.REPORTING_MODE_ONE_SHOT) {
                status.setText(outcome = "Sensore one-shot: non supportato dall'acquisizione continua di questa build."); return;
            }
            active = s;
            if (!manager.registerListener(this, s, periods[rateChoice.getSelectedItemPosition()])) {
                active = null; status.setText(outcome = "Registrazione rifiutata dal sistema: " + s.getName()); logTest(s.getName()+": rifiutato"); return;
            }
            status.setText(outcome = "Registrato: " + s.getName() + "\nIn attesa di campioni reali. Per HRM appoggia il dito sul sensore.");
        } catch (RuntimeException e) {
            active = null; status.setText(outcome = "Registrazione fallita: " + error(e)); logTest(s.getName()+": "+error(e));
        }
    }
    private void stop(String why) {
        if(active!=null && count>0) logTest(active.getName()+": "+count+" campioni");
        finishRecording();
        active = null;
        if (manager != null) {
            try { manager.unregisterListener(this); }
            catch (RuntimeException e) { why += "\n" + error(e); }
        }
        outcome = why;
        if (status != null) status.setText(why + "\n" + lastReading);
    }
    @Override public void onSensorChanged(SensorEvent event) {
        if (active == null || !active.equals(event.sensor)) return;
        count++;
        if (count == 1) firstNs = event.timestamp;
        lastNs = event.timestamp;
        if(event.values.length>0) graph.push(event.values[0], event.timestamp);
        writeSample(event);
        String rate = count > 1 && lastNs > firstNs
                ? String.format(Locale.ROOT, "%.1f Hz", (count - 1) * 1e9 / (lastNs - firstNs)) : "—";
        lastReading = event.sensor.getName() + "\nCampioni: " + count + " · " + rate + " · accuracy: " + event.accuracy +
                "\nValori nativi: " + Arrays.toString(event.values);
        if (event.sensor.getType() == Sensor.TYPE_HEART_RATE && event.values.length > 0) {
            lastReading += "\nUnità nativa: bpm (qualità/attendibilità da verificare)";
        }
        if (event.values.length>=3 && (event.sensor.getType()==1 || event.sensor.getType()==2 || event.sensor.getType()==4 || event.sensor.getType()==9)) {
            double x=event.values[0],y=event.values[1],z=event.values[2];
            lastReading += String.format(Locale.ROOT,"\nModulo: %.3f %s", Math.sqrt(x*x+y*y+z*z),event.sensor.getType()==2?"µT":event.sensor.getType()==4?"rad/s":"m/s²");
        } else if(event.values.length>0 && event.sensor.getType()==6) lastReading += " hPa";
        else if(event.values.length>0 && event.sensor.getType()==5) lastReading += " lux";
        outcome = "Campioni ricevuti.";
        long now = SystemClock.elapsedRealtime();
        if (count == 1 || now - lastUiMs >= 150) { lastUiMs = now; status.setText(lastReading + "\n" + recordState); graph.invalidate(); }
    }
    @Override public void onAccuracyChanged(Sensor sensor, int accuracy) { }
    @Override protected void onPause() { stop("Acquisizione sospesa (app in background)."); super.onPause(); }
    private String probe(String name) {
        try { Object service = getSystemService(name); return service == null ? "non esposto (non esclude hardware)" : service.getClass().getName(); }
        catch (RuntimeException e) { return error(e); }
    }
    private String report() {
        StringBuilder b = new StringBuilder("GALAXY SENSOR PRO " + VERSION + " — REPORT DIAGNOSTICO\n");
        b.append("Modello: ").append(Build.MODEL).append("\nAndroid: ").append(Build.VERSION.RELEASE)
                .append(" / API ").append(Build.VERSION.SDK_INT).append("\nBuild: ").append(Build.DISPLAY)
                .append("\nSensori esposti: ").append(sensors.size()).append("\n");
        if (!inventoryError.isEmpty()) b.append("Errore inventario: ").append(inventoryError).append('\n');
        for (Sensor s : sensors) b.append(s.getName()).append(" | ").append(s.getStringType()).append(" | tipo=").append(s.getType())
                .append(" | produttore=").append(s.getVendor()).append(" | minDelay us=").append(s.getMinDelay())
                .append(" | maxDelay us=").append(s.getMaxDelay()).append(" | range=").append(s.getMaximumRange())
                .append(" | risoluzione=").append(s.getResolution()).append(" | reportingMode=").append(s.getReportingMode()).append('\n');
        b.append("\nSonde FM (nomi candidati, nessuna sintonia):\n");
        for (String name : new String[]{"FMPlayer", "fmradio", "fm_radio"}) b.append(name).append(": ").append(probe(name)).append('\n');
        b.append("\nPermessi:\n").append(Manifest.permission.BODY_SENSORS).append(": ").append(permission(Manifest.permission.BODY_SENSORS))
                .append('\n').append(SAMSUNG_PPG).append(": ").append(permission(SAMSUNG_PPG));
        b.append("\n").append(ACTIVITY_PERMISSION).append(": ").append(permission(ACTIVITY_PERMISSION)).append("\n").append(interfaceReport()).append("\nStorico test della sessione:\n").append(testResults.toString()).append("\nRegistrazione: ").append(recordState);
        b.append("\n\nUltima acquisizione:\n").append(outcome).append('\n').append(lastReading)
                .append("\n\nSolo dati nativi; non è un dispositivo medico. Nessun identificativo individuale raccolto.");
        return b.toString();
    }

    private void addSmall(LinearLayout row,String title,View.OnClickListener cb){
        Button b=new Button(this);b.setText(title);b.setTextSize(12);b.setOnClickListener(cb);
        row.addView(b,new LinearLayout.LayoutParams(0,-2,1f));
    }
    private boolean isBio(Sensor s){
        int t=s.getType();return t==21 || t==65561 || t==65562 || (t>=65571 && t<=65574) || t==65577 || t==65580;
    }
    private int group(Sensor s){
        if(isBio(s))return 1;
        int t=s.getType();
        if(t==1||t==2||t==3||t==4||t==9||t==10||t==11||t==14||t==15||t==16||t==18||t==19||t==20||t==22||t==27||t==29||t==30||t==35||t==65579)return 2;
        if(t==5||t==6||t==8||t==65578||t==65583||t==65587)return 3;
        return 4;
    }
    private void filter(){
        visible.clear();adapter.clear();int g=category.getSelectedItemPosition();
        for(Sensor s:sensors) if(g<=0||group(s)==g){
            visible.add(s);adapter.add((isBio(s)?"BIO · ":"")+s.getName()+"\n"+s.getStringType()+" · "+s.getType());
        }
    }
    private void permissionsDialog(){
        new AlertDialog.Builder(this).setTitle("Autorizzazioni standard")
            .setItems(new String[]{"Sensori corporei: "+permission(Manifest.permission.BODY_SENSORS),
                    "Attività fisica: "+(Build.VERSION.SDK_INT>=29?permission(ACTIVITY_PERMISSION):"non richiesta")},
                new android.content.DialogInterface.OnClickListener(){public void onClick(android.content.DialogInterface d,int w){
                    if(w==0) requestPermissions(new String[]{Manifest.permission.BODY_SENSORS},REQUEST_BODY);
                    else if(Build.VERSION.SDK_INT>=29)requestPermissions(new String[]{ACTIVITY_PERMISSION},REQUEST_STEPS);
                }}).setNegativeButton("Chiudi",null).show();
    }
    private void logTest(String result){if(testResults.size()>=200)testResults.remove(0);testResults.add(result);}
    private File captureDir(){File dir=new File(getFilesDir(),"captures");dir.mkdirs();return dir;}
    private void toggleRecording(){
        if(recording!=null){finishRecording();status.setText(lastReading+"\n"+recordState);return;}
        if(active==null){Toast.makeText(this,"Seleziona prima un sensore",Toast.LENGTH_SHORT).show();return;}
        try{
            currentFile=File.createTempFile("sensor_"+active.getType()+"_",".csv",captureDir());
            recording=new BufferedWriter(new OutputStreamWriter(new FileOutputStream(currentFile),"UTF-8"),32768);
            recorded=0;recording.write("timestamp_ns,elapsed_ns,sensor_type,accuracy,channel_count,values_semicolon_separated\n");
            recordState="REG · 0 campioni";status.setText(lastReading+"\n"+recordState);
        }catch(IOException e){finishRecording();recordState="Errore apertura CSV: "+e.getMessage();status.setText(recordState);}
    }
    private void writeSample(SensorEvent event){
        if(recording==null)return;
        try{
            StringBuilder b=new StringBuilder();b.append(event.timestamp).append(',').append(event.timestamp-firstNs).append(',')
                .append(event.sensor.getType()).append(',').append(event.accuracy).append(',').append(event.values.length).append(',');
            for(int i=0;i<event.values.length;i++){if(i>0)b.append(';');b.append(event.values[i]);}
            b.append('\n');recording.write(b.toString());recorded++;
            if(recorded%100==0)recording.flush();
            recordState="REG · "+recorded+" campioni";
        }catch(IOException e){finishRecording();recordState="Errore CSV: "+e.getMessage();}
    }
    private void finishRecording(){
        if(recording==null)return;
        try{recording.close();recordState="CSV salvato · "+recorded+" campioni";}
        catch(IOException e){recordState="CSV incompleto: "+e.getMessage();}
        finally{recording=null;}
    }
    private void chooseExport(){
        finishRecording();
        File[] files=captureDir().listFiles(new FilenameFilter(){public boolean accept(File d,String n){return n.endsWith(".csv");}});
        if(files==null||files.length==0){Toast.makeText(this,"Nessuna registrazione: usa REG / STOP",Toast.LENGTH_LONG).show();return;}
        final File[] options=files;
        Arrays.sort(options,new Comparator<File>(){public int compare(File a,File b){return Long.compare(b.lastModified(),a.lastModified());}});
        String[] names=new String[options.length];
        for(int i=0;i<options.length;i++)names[i]=options[i].getName()+" ("+options[i].length()+" byte)";
        new AlertDialog.Builder(this).setTitle("Esporta registrazione CSV").setItems(names,
            new android.content.DialogInterface.OnClickListener(){public void onClick(android.content.DialogInterface dialog,int which){
                exportFile=options[which];Intent intent=new Intent(Intent.ACTION_CREATE_DOCUMENT).setType("text/csv").addCategory(Intent.CATEGORY_OPENABLE);
                intent.putExtra(Intent.EXTRA_TITLE,exportFile.getName());startActivityForResult(intent,EXPORT_CSV);
            }}).setNegativeButton("Annulla",null).show();
    }
    @Override protected void onSaveInstanceState(Bundle b){super.onSaveInstanceState(b);if(exportFile!=null)b.putString("exportFile",exportFile.getName());}
    @Override protected void onRestoreInstanceState(Bundle b){super.onRestoreInstanceState(b);String n=b.getString("exportFile");if(n!=null)exportFile=new File(captureDir(),new File(n).getName());}
    @Override protected void onActivityResult(int request,int result,Intent data){
        super.onActivityResult(request,result,data);
        if(request!=EXPORT_CSV||result!=RESULT_OK||data==null||data.getData()==null||exportFile==null)return;
        try(InputStream in=new FileInputStream(exportFile);OutputStream out=getContentResolver().openOutputStream(data.getData())){
            if(out==null)throw new IOException("Destinazione non disponibile");
            byte[] buf=new byte[32768];int n;while((n=in.read(buf))!=-1)out.write(buf,0,n);
            Toast.makeText(this,"CSV esportato",Toast.LENGTH_LONG).show();
        }catch(IOException|RuntimeException e){Toast.makeText(this,"Esportazione fallita: "+e.getMessage(),Toast.LENGTH_LONG).show();}
        finally{exportFile=null;}
    }
    private String interfaceReport(){
        StringBuilder b=new StringBuilder("FM: sola introspezione, nessuna accensione o sintonia.\n");
        try{
            Object service=getSystemService("FMPlayer");
            if(service==null)b.append("FMPlayer non esposto\n");
            else{
                b.append(service.getClass().getName()).append('\n');
                java.util.TreeSet<String> names=new java.util.TreeSet<>();
                for(Method m:service.getClass().getMethods()){
                    String n=m.getName(), low=n.toLowerCase(Locale.ROOT);
                    if(low.contains("tune")||low.contains("scan")||low.contains("seek")||low.contains("rds")||low.contains("radio")||low.contains("frequency")||low.contains("speaker")||low.equals("on")||low.equals("off"))
                        names.add(n+" / "+m.getParameterTypes().length+" arg.");
                }
                b.append(names.toString()).append('\n');
            }
        }catch(RuntimeException|LinkageError e){b.append(e.toString()).append('\n');}
        b.append("\nCamera2: identificativi esposti, non prova dell'accesso IR.\n");
        try{
            CameraManager cm=(CameraManager)getSystemService(Context.CAMERA_SERVICE);
            if(cm!=null)b.append(Arrays.toString(cm.getCameraIdList()));
        }catch(Exception e){b.append(e.toString());}
        return b.toString();
    }
    private final class Trace extends View{
        private final Paint p=new Paint(3);
        private final float[] values=new float[300];
        private final long[] times=new long[300];
        private int size=0,head=0;
        Trace(Context c){super(c);}
        void clear(){size=0;head=0;invalidate();}
        void push(float f,long t){if(Float.isNaN(f)||Float.isInfinite(f))return;values[head]=f;times[head]=t;head=(head+1)%values.length;if(size<values.length)size++;}
        @Override protected void onDraw(Canvas c){
            super.onDraw(c);float w=getWidth(),h=getHeight();c.drawColor(Color.rgb(21,34,41));
            p.setColor(Color.LTGRAY);p.setTextSize(dp(11));p.setStyle(Paint.Style.FILL);
            if(size==0){c.drawText("Grafico live · primo canale nativo",dp(8),dp(17),p);return;}
            int start=(head-size+values.length)%values.length;
            float lo=values[start],hi=lo;for(int i=1;i<size;i++){float v=values[(start+i)%values.length];lo=Math.min(lo,v);hi=Math.max(hi,v);}
            long duration=times[(head-1+values.length)%values.length]-times[start];
            c.drawText(String.format(Locale.ROOT,"v0  %.3g – %.3g · %.2f s",lo,hi,duration/1e9),dp(6),dp(14),p);
            float top=dp(22),bottom=h-dp(6),span=hi-lo;
            p.setColor(Color.rgb(48,68,78));p.setStrokeWidth(1);
            for(int k=0;k<4;k++){float y=top+(bottom-top)*k/3f;c.drawLine(0,y,w,y,p);}
            Path line=new Path();
            for(int i=0;i<size;i++){int j=(start+i)%values.length;float x=duration>0?w*(times[j]-times[start])/duration:w*i/Math.max(1,size-1);
                float y=span>0?bottom-(bottom-top)*(values[j]-lo)/span:(top+bottom)/2;
                if(i==0)line.moveTo(x,y);else line.lineTo(x,y);}
            p.setColor(Color.rgb(118,215,200));p.setStyle(Paint.Style.STROKE);p.setStrokeWidth(dp(1));c.drawPath(line,p);p.setStyle(Paint.Style.FILL);
        }
    }

    private void share() {
        Intent send = new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, report());
        try { startActivity(Intent.createChooser(send, "Condividi diagnostica")); }
        catch (RuntimeException e) { Toast.makeText(this, error(e), Toast.LENGTH_LONG).show(); }
    }
}