package com.kmlharita.app;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.location.Location;
import android.location.LocationManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.view.WindowManager;
import android.widget.*;
import com.google.android.gms.maps.*;
import com.google.android.gms.maps.model.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

public class MainActivity extends Activity implements OnMapReadyCallback {
    private static final int OPEN = 1, SAVE = 2, LOCATION = 3;

    private MapView mapView;
    private GoogleMap map;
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
        button(bar, "Konumumu kaydet", this::saveMyLocation);
        button(bar, "Dışa aktar", this::export);
        button(bar, "Görünüm", this::nextMapType);
        root.addView(bar);
        mapView = new MapView(this);
        root.addView(mapView, new LinearLayout.LayoutParams(-1, 0, 1));
        setContentView(root);

        loadMyPoints();
        if (state == null) pending = getIntent().getData();
        else if (state.getString("file") != null) pending = Uri.parse(state.getString("file"));
        mapView.onCreate(state == null ? null : state.getBundle("map"));
        mapView.getMapAsync(this);
    }

    private void button(LinearLayout bar, String label, Runnable action) {
        Button b = new Button(this);
        b.setText(label);
        b.setTextSize(11);
        b.setOnClickListener(v -> action.run());
        bar.addView(b, new LinearLayout.LayoutParams(0, -2, 1));
    }

    @Override
    public void onMapReady(GoogleMap googleMap) {
        map = googleMap;
        map.moveCamera(CameraUpdateFactory.newLatLngZoom(new LatLng(39.0, 35.2), 5));
        map.getUiSettings().setZoomControlsEnabled(true);
        map.getUiSettings().setCompassEnabled(true);
        map.setOnMapLongClickListener(this::longPress);
        map.setOnMarkerClickListener(m -> {
            ask(title(m.getTag()), m.getPosition());
            return true;
        });
        map.setOnPolylineClickListener(l -> ask(title(l.getTag()), l.getPoints().get(0)));
        map.setOnPolygonClickListener(p -> ask(title(p.getTag()), p.getPoints().get(0)));
        enableLocation(true);
        if (pending != null) open(pending); else draw(false);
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
        if (map == null) return;
        map.clear();
        LatLngBounds.Builder bounds = new LatLngBounds.Builder();
        for (Kml.Shape s : fileShapes) {
            List<LatLng> pts = new ArrayList<>();
            for (double[] c : s.coords) {
                LatLng p = new LatLng(c[0], c[1]);
                pts.add(p);
                bounds.include(p);
            }
            if (s.type == Kml.POINT) {
                map.addMarker(new MarkerOptions().position(pts.get(0))).setTag(s.name);
            } else if (s.type == Kml.LINE) {
                map.addPolyline(new PolylineOptions().addAll(pts).color(s.lineColor)
                        .width(s.width * 2).clickable(true)).setTag(s.name);
            } else {
                map.addPolygon(new PolygonOptions().addAll(pts).strokeColor(s.lineColor)
                        .fillColor(s.fillColor).strokeWidth(s.width).clickable(true)).setTag(s.name);
            }
        }
        for (Kml.Shape s : myPoints) {
            map.addMarker(new MarkerOptions()
                    .position(new LatLng(s.coords.get(0)[0], s.coords.get(0)[1]))
                    .icon(BitmapDescriptorFactory.defaultMarker(BitmapDescriptorFactory.HUE_AZURE)))
                    .setTag(s.name);
        }
        if (zoom && !fileShapes.isEmpty()) {
            LatLngBounds b = bounds.build();
            mapView.post(() -> {
                if (b.northeast.equals(b.southwest)) {
                    map.animateCamera(CameraUpdateFactory.newLatLngZoom(b.northeast, 17));
                } else {
                    map.animateCamera(CameraUpdateFactory.newLatLngBounds(b, 80));
                }
            });
        }
    }

    private void ask(String title, LatLng p) {
        new AlertDialog.Builder(this)
                .setTitle(title)
                .setMessage(String.format(Locale.US, "%.6f, %.6f", p.latitude, p.longitude))
                .setPositiveButton("Yol tarifi", (d, w) -> navigate(p))
                .setNegativeButton("Kapat", null)
                .show();
    }

    private void longPress(LatLng p) {
        new AlertDialog.Builder(this)
                .setTitle("Bu nokta")
                .setPositiveButton("Kaydet", (d, w) -> addPoint(p))
                .setNeutralButton("Yol tarifi", (d, w) -> navigate(p))
                .setNegativeButton("Kapat", null)
                .show();
    }

    private void navigate(LatLng p) {
        String dest = p.latitude + "," + p.longitude;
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

    private void addPoint(LatLng p) {
        EditText name = new EditText(this);
        name.setText("Nokta " + (myPoints.size() + 1));
        new AlertDialog.Builder(this)
                .setTitle("Nokta adı")
                .setView(name)
                .setPositiveButton("Kaydet", (d, w) -> {
                    Kml.Shape s = new Kml.Shape();
                    s.name = name.getText().toString();
                    s.coords.add(new double[]{p.latitude, p.longitude});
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

    private void enableLocation(boolean request) {
        if (hasLocation()) {
            if (map != null) map.setMyLocationEnabled(true);
        } else if (request) {
            requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION}, LOCATION);
        }
    }

    private void saveMyLocation() {
        if (!hasLocation()) {
            enableLocation(true);
            return;
        }
        LocationManager lm = getSystemService(LocationManager.class);
        if (Build.VERSION.SDK_INT >= 30) {
            String provider = lm.isProviderEnabled(LocationManager.GPS_PROVIDER)
                    ? LocationManager.GPS_PROVIDER : LocationManager.NETWORK_PROVIDER;
            toast("Konum alınıyor...");
            lm.getCurrentLocation(provider, null, getMainExecutor(), this::useLocation);
        } else {
            Location best = null;
            for (String provider : lm.getProviders(true)) {
                Location l = lm.getLastKnownLocation(provider);
                if (l != null && (best == null || l.getTime() > best.getTime())) best = l;
            }
            useLocation(best);
        }
    }

    private void useLocation(Location l) {
        if (isFinishing()) return;
        if (l == null) toast("Konum bulunamadı. GPS açık mı?");
        else addPoint(new LatLng(l.getLatitude(), l.getLongitude()));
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
        if (map == null) return;
        int t = map.getMapType();
        map.setMapType(t == GoogleMap.MAP_TYPE_NORMAL ? GoogleMap.MAP_TYPE_HYBRID
                : t == GoogleMap.MAP_TYPE_HYBRID ? GoogleMap.MAP_TYPE_TERRAIN
                : GoogleMap.MAP_TYPE_NORMAL);
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_LONG).show();
    }

    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        if (result != RESULT_OK || data == null || data.getData() == null) return;
        if (request == OPEN) {
            if (map != null) open(data.getData()); else pending = data.getData();
        } else if (request == SAVE) {
            write(data.getData());
        }
    }

    @Override
    public void onRequestPermissionsResult(int request, String[] permissions, int[] results) {
        if (request == LOCATION) enableLocation(false);
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        if (intent.getData() == null) return;
        if (map != null) open(intent.getData()); else pending = intent.getData();
    }

    @Override protected void onStart() { super.onStart(); mapView.onStart(); }
    @Override protected void onResume() { super.onResume(); mapView.onResume(); }
    @Override protected void onPause() { mapView.onPause(); super.onPause(); }
    @Override protected void onStop() { mapView.onStop(); super.onStop(); }
    @Override protected void onDestroy() { mapView.onDestroy(); super.onDestroy(); }
    @Override public void onLowMemory() { super.onLowMemory(); mapView.onLowMemory(); }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        Bundle m = new Bundle();
        mapView.onSaveInstanceState(m);
        out.putBundle("map", m);
        if (current != null) out.putString("file", current.toString());
    }
}
