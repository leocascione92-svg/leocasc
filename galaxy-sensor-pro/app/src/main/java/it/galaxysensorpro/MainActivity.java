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
    private static final String VERSION = "0.1.4";
    private static final String SAMSUNG_PPG = "com.samsung.permission.SSENSOR_HRM_RAW_PPG";
    private static final int REQUEST_BODY = 100;
    private static final int REQUEST_US = 20000;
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
        root.addView(label("Hardware Explorer · diagnostica offline", 14));
        inventory = label("", 13);
        root.addView(inventory);
        status = label("Tocca un sensore per avviare la lettura.", 15);
        status.setTextIsSelectable(true);
        status.setPadding(dp(8), dp(8), dp(8), dp(8));
        status.setBackgroundColor(Color.rgb(30, 45, 54));
        root.addView(status);
        addButton(root, "AGGIORNA ELENCO / PERMESSI", new View.OnClickListener() { @Override public void onClick(View v) { refreshAndRequest(); } });
        addButton(root, "STOP", new View.OnClickListener() { @Override public void onClick(View v) { stop("Acquisizione arrestata."); } });
        addButton(root, "CONDIVIDI REPORT", new View.OnClickListener() { @Override public void onClick(View v) { share(); } });
        ListView list = new ListView(this);
        adapter = new ArrayAdapter<>(this, android.R.layout.simple_list_item_1, new ArrayList<String>());
        list.setAdapter(adapter);
        list.setOnItemClickListener(new android.widget.AdapterView.OnItemClickListener() {
            @Override public void onItemClick(android.widget.AdapterView<?> parent, View view, int position, long id) {
                if (position >= 0 && position < sensors.size()) select(sensors.get(position));
            }
        });
        root.addView(list, new LinearLayout.LayoutParams(-1, 0, 1f));
        refresh();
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
        if (checkSelfPermission(Manifest.permission.BODY_SENSORS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.BODY_SENSORS}, REQUEST_BODY);
        }
    }
    @Override public void onRequestPermissionsResult(int code, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(code, permissions, results);
        if (code == REQUEST_BODY) refresh();
    }
    private void refresh() {
        sensors.clear(); adapter.clear(); inventoryError = "";
        if (manager != null) {
            try { sensors.addAll(manager.getSensorList(Sensor.TYPE_ALL)); }
            catch (RuntimeException e) { inventoryError = error(e); }
        } else inventoryError = "SensorManager non disponibile.";
        for (Sensor s : sensors) {
            String key = (s.getName() + " " + s.getStringType()).toLowerCase(Locale.ROOT);
            boolean bio = s.getType() == Sensor.TYPE_HEART_RATE || key.contains("hrm") || key.contains("ppg") || key.contains("heart");
            adapter.add((bio ? "BIO · " : "") + s.getName() + "\n" + s.getStringType() + " · tipo " + s.getType());
        }
        inventory.setText(sensors.size() + " sensori esposti · BODY_SENSORS: " + permission(Manifest.permission.BODY_SENSORS) +
                (inventoryError.isEmpty() ? "" : "\n" + inventoryError));
    }
    private void select(Sensor s) {
        stop("Cambio sensore.");
        count = firstNs = lastNs = lastUiMs = 0;
        lastReading = "Nessun campione da " + s.getName();
        if (manager == null) { status.setText(outcome = "SensorManager non disponibile."); return; }
        if (s.getType() == Sensor.TYPE_HEART_RATE && checkSelfPermission(Manifest.permission.BODY_SENSORS) != PackageManager.PERMISSION_GRANTED) {
            status.setText(outcome = "Concedi il permesso BODY_SENSORS, quindi seleziona di nuovo il sensore.");
            requestPermissions(new String[]{Manifest.permission.BODY_SENSORS}, REQUEST_BODY); return;
        }
        try {
            if (s.getReportingMode() == Sensor.REPORTING_MODE_ONE_SHOT) {
                status.setText(outcome = "Sensore one-shot: non supportato dall'acquisizione continua di questa build."); return;
            }
            active = s;
            if (!manager.registerListener(this, s, REQUEST_US)) {
                active = null; status.setText(outcome = "Registrazione rifiutata dal sistema: " + s.getName()); return;
            }
            status.setText(outcome = "Registrato: " + s.getName() + "\nIn attesa di campioni reali. Per HRM appoggia il dito sul sensore.");
        } catch (RuntimeException e) {
            active = null; status.setText(outcome = "Registrazione fallita: " + error(e));
        }
    }
    private void stop(String why) {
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
        String rate = count > 1 && lastNs > firstNs
                ? String.format(Locale.ROOT, "%.1f Hz", (count - 1) * 1e9 / (lastNs - firstNs)) : "—";
        lastReading = event.sensor.getName() + "\nCampioni: " + count + " · " + rate + " · accuracy: " + event.accuracy +
                "\nValori nativi: " + Arrays.toString(event.values);
        if (event.sensor.getType() == Sensor.TYPE_HEART_RATE && event.values.length > 0) {
            lastReading += "\nUnità nativa: bpm (qualità/attendibilità da verificare)";
        }
        outcome = "Campioni ricevuti.";
        long now = SystemClock.elapsedRealtime();
        if (count == 1 || now - lastUiMs >= 150) { lastUiMs = now; status.setText(lastReading); }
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
        b.append("\n\nUltima acquisizione:\n").append(outcome).append('\n').append(lastReading)
                .append("\n\nSolo dati nativi; non è un dispositivo medico. Nessun identificativo individuale raccolto.");
        return b.toString();
    }
    private void share() {
        Intent send = new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, report());
        try { startActivity(Intent.createChooser(send, "Condividi diagnostica")); }
        catch (RuntimeException e) { Toast.makeText(this, error(e), Toast.LENGTH_LONG).show(); }
    }
}