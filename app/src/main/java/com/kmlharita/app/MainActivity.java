package com.kmlharita.app;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.PackageManager;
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
    private final LocationListener listener = new LocationListener() {
        @Override public void onLocationChanged(Location l) { located(l); }
        @Override public void onStatusChanged(String p, int status, Bundle extras) { }
        @Override public void onProviderEnabled(String p) { }
        @Override public void onProviderDisabled(String p) { }
    };
    private Uri pending;
    private List<Kml.Shape> fileShapes = new ArrayList<>();
    private final List<Kml.Shape> myPoints = new ArrayList<>();

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        LinearLayout bar = new LinearLayout(this);
        button(bar, "Aç", this::chooseFile);
        button(bar, "Konumum", this::showMyLocation);
        button(bar, "Kaydet", this::saveMyLocation);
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
        if (state == null) pending = getIntent().getData();
        else if (state.getString("file") != null) pending = Uri.parse(state.getString("file"));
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
                if (pending != null) open(pending); else draw(current != null);
                if (here != null) js("setMe(" + here.getLatitude() + "," + here.getLongitude() + ",false)");
            });
        }

        @JavascriptInterface public void tap(String name, double lat, double lng) {
            runOnUiThread(() -> ask(title(name), lat, lng));
        }

        @JavascriptInterface public void longPress(double lat, double lng) {
            runOnUiThread(() -> MainActivity.this.longPress(lat, lng));
        }
    }

    private void js(String code) {
        if (ready) web.evaluateJavascript(code, null);
    }

    private void button(LinearLayout bar, String label, Runnable action) {
        Button b = new Button(this);
        b.setText(label);
        b.setTextSize(11);
        b.setOnClickListener(v -> action.run());
        bar.addView(b, new LinearLayout.LayoutParams(0, -2, 1));
    }

    private static String title(Object tag) {
        return tag == null || tag.toString().isEmpty() ? "Seçilen yer" : tag.toString();
    }

    private void chooseFile() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        startActivityForResult(i, OPEN);
    }

    private Uri current;

    private void open(Uri uri) {
        pending = null;
        try (InputStream in = getContentResolver().openInputStream(uri)) {
            fileShapes = Kml.read(in);
            current = uri;
            draw(true);
            toast(fileShapes.isEmpty() ? "Dosyada gösterilecek öğe yok"
                    : fileShapes.size() + " öğe açıldı");
        } catch (Exception e) {
            toast("Dosya açılamadı: " + e.getMessage());
        }
    }

    private void draw(boolean zoom) {
        if (!ready) return;
        JSONArray all = new JSONArray();
        try {
            for (Kml.Shape s : fileShapes) all.put(json(s, false));
            for (Kml.Shape s : myPoints) all.put(json(s, true));
        } catch (Exception e) {
            toast("Çizilemedi: " + e.getMessage());
            return;
        }
        js("draw(" + all + "," + zoom + ")");
    }

    private static JSONObject json(Kml.Shape s, boolean mine) throws Exception {
        JSONArray coords = new JSONArray();
        for (double[] c : s.coords) coords.put(new JSONArray().put(c[0]).put(c[1]));
        return new JSONObject().put("t", s.type).put("n", s.name).put("c", coords)
                .put("l", s.lineColor).put("f", s.fillColor).put("w", s.width).put("m", mine);
    }

    private void ask(String title, double lat, double lng) {
        new AlertDialog.Builder(this)
                .setTitle(title)
                .setMessage(String.format(Locale.US, "%.6f, %.6f", lat, lng))
                .setPositiveButton("Yol tarifi", (d, w) -> navigate(lat, lng))
                .setNegativeButton("Kapat", null)
                .show();
    }

    private void longPress(double lat, double lng) {
        new AlertDialog.Builder(this)
                .setTitle("Bu nokta")
                .setPositiveButton("Kaydet", (d, w) -> addPoint(lat, lng))
                .setNeutralButton("Yol tarifi", (d, w) -> navigate(lat, lng))
                .setNegativeButton("Kapat", null)
                .show();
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
                    draw(false);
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
        for (String provider : new String[]{LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER}) {
            try {
                Location last = lm.getLastKnownLocation(provider);
                if (last != null && here == null) located(last);
                lm.requestLocationUpdates(provider, 3000, 3, listener);
            } catch (SecurityException | IllegalArgumentException ignored) { }
        }
    }

    private void located(Location l) {
        here = l;
        js("setMe(" + l.getLatitude() + "," + l.getLongitude() + "," + centerOnFix + ")");
        if (ready) centerOnFix = false;
    }

    private void showMyLocation() {
        if (!hasLocation()) {
            requestLocation();
        } else if (here == null) {
            centerOnFix = true;
            toast("Konum bekleniyor. GPS açık mı?");
        } else {
            js("setMe(" + here.getLatitude() + "," + here.getLongitude() + ",true)");
        }
    }

    private void saveMyLocation() {
        if (!hasLocation()) requestLocation();
        else if (here == null) toast("Konum bekleniyor. GPS açık mı?");
        else addPoint(here.getLatitude(), here.getLongitude());
    }

    private void export() {
        if (myPoints.isEmpty()) {
            toast("Önce nokta kaydedin (haritaya uzun basın)");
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
        if (result != RESULT_OK || data == null || data.getData() == null) return;
        if (request == OPEN) {
            if (ready) open(data.getData()); else pending = data.getData();
        } else if (request == SAVE) {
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
        if (ready) open(intent.getData()); else pending = intent.getData();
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
        if (current != null) out.putString("file", current.toString());
    }
}
