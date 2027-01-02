package com.kmlharita.app;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.provider.OpenableColumns;
import android.location.GnssStatus;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.net.Uri;
import android.os.Bundle;
import android.view.WindowManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebResourceRequest;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.*;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

public class MainActivity extends Activity {
    private static final int OPEN = 1, SAVE = 2, LOCATION = 3;

    private WebView web;
    private boolean ready;
    private Location here;
    private boolean centerOnFix;
    private long lastGps; // son GPS olcumunun zamani (acilistan beri ms)
    private final GnssStatus.Callback gnss = new GnssStatus.Callback() {
        @Override public void onSatelliteStatusChanged(GnssStatus status) {
            int used = 0;
            for (int i = 0; i < status.getSatelliteCount(); i++) if (status.usedInFix(i)) used++;
            js("setSats(" + used + "," + status.getSatelliteCount() + ")");
        }
    };
    private final LocationListener listener = new LocationListener() {
        @Override public void onLocationChanged(Location l) { located(l); }
        @Override public void onStatusChanged(String p, int status, Bundle extras) { }
        @Override public void onProviderEnabled(String p) { }
        @Override public void onProviderDisabled(String p) { }
    };
    private Uri pending;
    /** Dosya adi -> okunmus ogeler. Dosyalar uygulamanin kendi klasorunde durur. */
    private final Map<String, List<Kml.Shape>> layers = new TreeMap<>();
    private final Set<String> hidden = new HashSet<>();
    private String zoomTo;
    private boolean zoomAll;
    private final List<Kml.Shape> myPoints = new ArrayList<>();

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        LinearLayout bar = new LinearLayout(this);
        button(bar, "KML ekle", this::chooseFile);
        button(bar, "Katmanlar", this::showLayers);
        button(bar, "Konumum", this::showMyLocation);
        button(bar, "Ölç", () -> js("toggleMeasure()"));
        button(bar, "Dışa aktar", this::export);
        button(bar, "Görünüm", this::nextMapType);
        root.addView(bar);
        web = new WebView(this);
        web.getSettings().setJavaScriptEnabled(true);
        web.getSettings().setDomStorageEnabled(true);
        web.addJavascriptInterface(new Bridge(), "Android");
        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
                try {
                    startActivity(new Intent(Intent.ACTION_VIEW, r.getUrl()));
                } catch (Exception ignored) { }
                return true;
            }
        });
        root.addView(web, new LinearLayout.LayoutParams(-1, 0, 1));
        setContentView(root);

        loadMyPoints();
        loadLayers();
        zoomAll = true;
        if (state == null && (getIntent().getFlags() & Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) == 0) {
            pending = getIntent().getData();
        }
        loadPage();
        if (!hasLocation()) requestLocation();
    }

    private void loadPage() {
        try (InputStream in = getAssets().open("map.html")) {
            ByteArrayOutputStream html = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            for (int n; (n = in.read(buf)) != -1; ) html.write(buf, 0, n);
            String key = getPackageManager()
                    .getApplicationInfo(getPackageName(), PackageManager.GET_META_DATA)
                    .metaData.getString("com.google.android.geo.API_KEY");
            web.loadDataWithBaseURL("https://appassets.androidplatform.net/",
                    html.toString("UTF-8").replace("__KEY__", key), "text/html", "UTF-8", null);
        } catch (Exception e) {
            toast("Harita açılamadı: " + e.getMessage());
        }
    }

    /** map.html buradaki metotlari arka plan is parcaciginda cagirir. */
    private class Bridge {
        @JavascriptInterface public void ready() {
            runOnUiThread(() -> {
                ready = true;
                if (pending != null) addLayer(pending); else draw();
                if (here != null) sendLocation(false);
            });
        }

        @JavascriptInterface public void savePoint(double lat, double lng) {
            runOnUiThread(() -> addPoint(lat, lng));
        }

        @JavascriptInterface public void navigate(double lat, double lng) {
            runOnUiThread(() -> MainActivity.this.navigate(lat, lng));
        }

        @JavascriptInterface public void copy(String text) {
            runOnUiThread(() -> {
                getSystemService(ClipboardManager.class)
                        .setPrimaryClip(ClipData.newPlainText("Nokta", text));
                toast("Kopyalandı");
            });
        }

        @JavascriptInterface public void remove(int index) {
            runOnUiThread(() -> {
                if (index < 0 || index >= myPoints.size()) return;
                myPoints.remove(index);
                storeMyPoints();
                draw();
            });
        }
    }

    private void js(String code) {
        if (ready) web.evaluateJavascript(code, null);
    }

    private void button(LinearLayout bar, String label, Runnable action) {
        Button b = new Button(this);
        b.setText(label);
        b.setTextSize(11);
        b.setAllCaps(false);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setPadding(2, b.getPaddingTop(), 2, b.getPaddingBottom());
        b.setOnClickListener(v -> action.run());
        bar.addView(b, new LinearLayout.LayoutParams(0, -2, 1));
    }

    private void chooseFile() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        startActivityForResult(i, OPEN);
    }

    private File layerDir() {
        File dir = new File(getFilesDir(), "layers");
        dir.mkdirs();
        return dir;
    }

    private void loadLayers() {
        hidden.addAll(getPreferences(MODE_PRIVATE).getStringSet("hidden", new HashSet<>()));
        File[] files = layerDir().listFiles();
        if (files == null) return;
        for (File f : files) {
            try (InputStream in = new FileInputStream(f)) {
                layers.put(f.getName(), Kml.read(in));
            } catch (Exception e) {
                toast(f.getName() + " okunamadı");
            }
        }
    }

    private void storeHidden() {
        getPreferences(MODE_PRIVATE).edit().putStringSet("hidden", new HashSet<>(hidden)).apply();
    }

    private String displayName(Uri uri) {
        String name = null;
        try (Cursor c = getContentResolver().query(uri,
                new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst()) name = c.getString(0);
        } catch (Exception ignored) { }
        if (name == null) name = uri.getLastPathSegment();
        if (name == null) name = "katman.kml";
        name = name.replaceAll("[/\\\\\u0000]", "_");
        if (name.length() > 80) name = name.substring(name.length() - 80);
        if (name.startsWith(".")) name = "_" + name;
        return name;
    }

    /** Dosyayi kopyalar, boylece silinene kadar katman olarak kalir. */
    private void addLayer(Uri uri) {
        pending = null;
        String name = displayName(uri);
        try (InputStream in = getContentResolver().openInputStream(uri)) {
            ByteArrayOutputStream copy = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            for (int n; (n = in.read(buf)) != -1; ) {
                copy.write(buf, 0, n);
                if (copy.size() > 20 * 1024 * 1024) throw new IOException("Dosya çok büyük (en fazla 20 MB)");
            }
            List<Kml.Shape> shapes = Kml.read(new ByteArrayInputStream(copy.toByteArray()));
            if (shapes.isEmpty()) {
                toast(name + ": gösterilecek öğe yok");
                draw();
                return;
            }
            try (OutputStream out = new FileOutputStream(new File(layerDir(), name))) {
                copy.writeTo(out);
            }
            layers.put(name, shapes);
            hidden.remove(name);
            storeHidden();
            zoomTo = name;
            draw();
            toast(name + " katmanlara eklendi");
        } catch (Exception e) {
            toast(name + " açılamadı: " + e.getMessage());
            draw();
        }
    }

    private void showLayers() {
        if (layers.isEmpty()) {
            toast("Henüz katman yok. \"KML ekle\" düğmesine basın.");
            return;
        }
        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(24, 8, 24, 8);
        ScrollView scroll = new ScrollView(this);
        scroll.addView(list);
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("Katmanlar")
                .setView(scroll)
                .setPositiveButton("Kapat", null)
                .create();
        for (String name : layers.keySet()) {
            LinearLayout row = new LinearLayout(this);
            CheckBox box = new CheckBox(this);
            box.setText(name);
            box.setChecked(!hidden.contains(name));
            box.setOnCheckedChangeListener((v, on) -> {
                if (on) hidden.remove(name); else hidden.add(name);
                storeHidden();
                draw();
            });
            row.addView(box, new LinearLayout.LayoutParams(0, -2, 1));
            Button go = new Button(this);
            go.setText("Git");
            go.setOnClickListener(v -> {
                hidden.remove(name);
                storeHidden();
                zoomTo = name;
                draw();
                dialog.dismiss();
            });
            row.addView(go, new LinearLayout.LayoutParams(-2, -2));
            Button delete = new Button(this);
            delete.setText("Sil");
            delete.setOnClickListener(v -> new AlertDialog.Builder(this)
                    .setTitle("Katman silinsin mi?")
                    .setMessage(name)
                    .setPositiveButton("Sil", (d, w) -> {
                        new File(layerDir(), name).delete();
                        layers.remove(name);
                        hidden.remove(name);
                        storeHidden();
                        draw();
                        dialog.dismiss();
                        if (!layers.isEmpty()) showLayers();
                    })
                    .setNegativeButton("Vazgeç", null)
                    .show());
            row.addView(delete, new LinearLayout.LayoutParams(-2, -2));
            list.addView(row);
        }
        dialog.show();
    }

    private void draw() {
        if (!ready) return;
        JSONArray all = new JSONArray();
        try {
            for (Map.Entry<String, List<Kml.Shape>> layer : layers.entrySet()) {
                if (hidden.contains(layer.getKey())) continue;
                boolean zoom = zoomTo != null ? zoomTo.equals(layer.getKey()) : zoomAll;
                for (Kml.Shape s : layer.getValue()) all.put(json(s, false).put("z", zoom));
            }
            for (int i = 0; i < myPoints.size(); i++) all.put(json(myPoints.get(i), true).put("i", i));
        } catch (Exception e) {
            toast("Çizilemedi: " + e.getMessage());
            return;
        }
        zoomTo = null;
        zoomAll = false;
        js("draw(" + all + ",true)");
    }

    private static JSONObject json(Kml.Shape s, boolean mine) throws Exception {
        JSONArray coords = new JSONArray();
        for (double[] c : s.coords) coords.put(new JSONArray().put(c[0]).put(c[1]));
        return new JSONObject().put("t", s.type).put("n", s.name).put("c", coords)
                .put("l", s.lineColor).put("f", s.fillColor).put("w", s.width).put("m", mine);
    }

    private void navigate(double lat, double lng) {
        String dest = lat + "," + lng;
        Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse("google.navigation:q=" + dest));
        i.setPackage("com.google.android.apps.maps");
        try {
            startActivity(i);
        } catch (Exception e) {
            try {
                startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(
                        "https://www.google.com/maps/dir/?api=1&destination=" + dest)));
            } catch (Exception e2) {
                toast("Yol tarifi açılamadı");
            }
        }
    }

    private void addPoint(double lat, double lng) {
        EditText name = new EditText(this);
        name.setText("Nokta " + (myPoints.size() + 1));
        new AlertDialog.Builder(this)
                .setTitle("Nokta adı")
                .setView(name)
                .setPositiveButton("Kaydet", (d, w) -> {
                    Kml.Shape s = new Kml.Shape();
                    s.name = name.getText().toString();
                    s.coords.add(new double[]{lat, lng});
                    myPoints.add(s);
                    storeMyPoints();
                    draw();
                })
                .setNegativeButton("Vazgeç", null)
                .show();
    }

    private boolean hasLocation() {
        return checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
                || checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED;
    }

    private void requestLocation() {
        requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION,
                Manifest.permission.ACCESS_COARSE_LOCATION}, LOCATION);
    }

    private void startLocation() {
        if (!hasLocation()) return;
        LocationManager lm = getSystemService(LocationManager.class);
        try {
            lm.unregisterGnssStatusCallback(gnss);
            lm.registerGnssStatusCallback(gnss, new android.os.Handler(android.os.Looper.getMainLooper()));
        } catch (SecurityException ignored) { }
        for (String provider : new String[]{LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER}) {
            try {
                Location last = lm.getLastKnownLocation(provider);
                if (last != null && (here == null || (last.getTime() >= here.getTime() - 15000
                        && last.getAccuracy() < here.getAccuracy()))) located(last);
                // en kucuk mesafe 0: dururken de olcum gelsin ve hassasiyet iyilessin
                lm.requestLocationUpdates(provider, 1000, 0, listener);
            } catch (SecurityException | IllegalArgumentException ignored) { }
        }
    }

    private void located(Location l) {
        long now = android.os.SystemClock.elapsedRealtime();
        if (LocationManager.GPS_PROVIDER.equals(l.getProvider())) {
            lastGps = now;
        } else if (lastGps != 0 && now - lastGps < 20000) {
            return; // GPS calisirken kaba sebeke konumunu kullanma
        }
        here = l;
        sendLocation(centerOnFix);
        if (ready) centerOnFix = false;
    }

    private void showMyLocation() {
        if (!hasLocation()) {
            requestLocation();
        } else if (here == null) {
            centerOnFix = true;
            toast("Konum bekleniyor. GPS açık mı?");
        } else {
            sendLocation(true);
        }
    }

    private void sendLocation(boolean center) {
        js("setMe(" + here.getLatitude() + "," + here.getLongitude() + "," + center + ","
                + (here.hasAltitude() ? here.getAltitude() : "null") + ","
                + (here.hasAccuracy() ? here.getAccuracy() : "null") + ","
                + LocationManager.GPS_PROVIDER.equals(here.getProvider()) + ")");
    }

    private void export() {
        if (myPoints.isEmpty()) {
            toast("Önce nokta kaydedin (haritaya dokunup Kaydet deyin)");
            return;
        }
        Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("application/vnd.google-earth.kml+xml");
        i.putExtra(Intent.EXTRA_TITLE, "noktalarim.kml");
        startActivityForResult(i, SAVE);
    }

    private void write(Uri uri) {
        try (OutputStream out = getContentResolver().openOutputStream(uri, "wt")) {
            out.write(Kml.write(myPoints).getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            toast("Kaydedilemedi: " + e.getMessage());
            return;
        }
        Intent share = new Intent(Intent.ACTION_SEND);
        share.setType("application/vnd.google-earth.kml+xml");
        share.putExtra(Intent.EXTRA_STREAM, uri);
        share.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        startActivity(Intent.createChooser(share, "KML paylaş"));
    }

    private void storeMyPoints() {
        getPreferences(MODE_PRIVATE).edit().putString("points", Kml.write(myPoints)).apply();
    }

    private void loadMyPoints() {
        String kml = getPreferences(MODE_PRIVATE).getString("points", null);
        if (kml == null) return;
        try {
            myPoints.addAll(Kml.read(new ByteArrayInputStream(kml.getBytes(StandardCharsets.UTF_8))));
        } catch (Exception e) {
            toast("Kayıtlı noktalar okunamadı");
        }
    }

    private void nextMapType() {
        js("nextType()");
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_LONG).show();
    }

    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        if (result != RESULT_OK || data == null) return;
        if (request == OPEN) {
            ClipData many = data.getClipData();
            if (many != null) {
                for (int i = 0; i < many.getItemCount(); i++) addLayer(many.getItemAt(i).getUri());
            } else if (data.getData() != null) {
                addLayer(data.getData());
            }
        } else if (request == SAVE && data.getData() != null) {
            write(data.getData());
        }
    }

    @Override
    public void onRequestPermissionsResult(int request, String[] permissions, int[] results) {
        if (request == LOCATION) startLocation();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        if (intent.getData() == null) return;
        if (ready) addLayer(intent.getData()); else pending = intent.getData();
    }

    @Override
    protected void onResume() {
        super.onResume();
        web.onResume();
        startLocation();
    }

    @Override
    protected void onPause() {
        getSystemService(LocationManager.class).removeUpdates(listener);
        getSystemService(LocationManager.class).unregisterGnssStatusCallback(gnss);
        web.onPause();
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        web.destroy();
        super.onDestroy();
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
    }
}
