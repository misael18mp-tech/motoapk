package com.misael.motoasistente;

import android.Manifest;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.view.WindowManager;
import androidx.core.app.ActivityCompat;
import androidx.core.app.NotificationManagerCompat;
import androidx.core.content.ContextCompat;
import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;
import java.util.ArrayList;
import java.util.List;

@CapacitorPlugin(name = "Moto")
public class MotoPlugin extends Plugin {

    private static final String[] PERMS = Build.VERSION.SDK_INT >= 33
        ? new String[]{Manifest.permission.RECORD_AUDIO, Manifest.permission.READ_CONTACTS,
            Manifest.permission.READ_PHONE_STATE, Manifest.permission.READ_CALL_LOG,
            Manifest.permission.ANSWER_PHONE_CALLS, Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.POST_NOTIFICATIONS}
        : new String[]{Manifest.permission.RECORD_AUDIO, Manifest.permission.READ_CONTACTS,
            Manifest.permission.READ_PHONE_STATE, Manifest.permission.READ_CALL_LOG,
            Manifest.permission.ANSWER_PHONE_CALLS, Manifest.permission.ACCESS_FINE_LOCATION};

    // ---- GPS ----
    private LocationManager lm;
    private volatile boolean gpsOn = false;
    private volatile Location ultima;
    private volatile float distM = 0, maxKmh = 0;

    private final LocationListener ll = new LocationListener() {
        @Override public void onLocationChanged(Location l) {
            boolean enMovimiento = l.hasSpeed() && l.getSpeed() > 1.0f;
            if (ultima != null && enMovimiento && l.getAccuracy() < 30) distM += ultima.distanceTo(l);
            ultima = l;
            float k = l.hasSpeed() ? l.getSpeed() * 3.6f : 0;
            if (l.getAccuracy() < 30 && k > maxKmh) maxKmh = k;
        }
        @Override public void onProviderEnabled(String p) {}
        @Override public void onProviderDisabled(String p) {}
        @Override public void onStatusChanged(String p, int s, Bundle b) {}
    };

    private boolean concedido(String p) {
        return ContextCompat.checkSelfPermission(getContext(), p) == PackageManager.PERMISSION_GRANTED;
    }

    private String[] faltan() {
        List<String> f = new ArrayList<>();
        for (String p : PERMS) {
            if (!concedido(p)) f.add(p);
        }
        return f.toArray(new String[0]);
    }

    private SharedPreferences prefs() {
        return getContext().getSharedPreferences("moto", Context.MODE_PRIVATE);
    }

    // ---- estado y permisos ----
    @PluginMethod
    public void estado(PluginCall call) {
        try {
            JSObject o = new JSObject();
            o.put("permisos", concedido(Manifest.permission.RECORD_AUDIO));
            o.put("extras", faltan().length == 0);
            o.put("notificaciones", NotificationManagerCompat.getEnabledListenerPackages(getContext())
                .contains(getContext().getPackageName()));
            o.put("overlay", Settings.canDrawOverlays(getContext()));
            o.put("activo", VoiceService.instance != null);
            o.put("android", Build.VERSION.SDK_INT);
            o.put("oido", VoiceService.oido);
            o.put("error", VoiceService.error);
            call.resolve(o);
        } catch (Exception e) {
            call.reject("estado: " + e);
        }
    }

    @PluginMethod
    public void pedirPermisos(PluginCall call) {
        getActivity().runOnUiThread(() -> {
            try {
                String[] f = faltan();
                if (f.length > 0) ActivityCompat.requestPermissions(getActivity(), f, 7);
                call.resolve();
            } catch (Exception e) {
                call.reject("pedirPermisos: " + e);
            }
        });
    }

    @PluginMethod
    public void abrirAjuste(PluginCall call) {
        final String cual = call.getString("cual");
        getActivity().runOnUiThread(() -> {
            try {
                String paquete = "package:" + getContext().getPackageName();
                Intent i;
                if ("notificaciones".equals(cual)) i = new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS);
                else if ("app".equals(cual)) i = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse(paquete));
                else i = new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse(paquete));
                getActivity().startActivity(i);
                call.resolve();
            } catch (Exception e) {
                call.reject("abrirAjuste: " + e);
            }
        });
    }

    @PluginMethod
    public void iniciar(PluginCall call) {
        try {
            ContextCompat.startForegroundService(getContext(), new Intent(getContext(), VoiceService.class));
            call.resolve();
        } catch (Exception e) {
            call.reject("iniciar: " + e);
        }
    }

    @PluginMethod
    public void detener(PluginCall call) {
        try {
            getContext().stopService(new Intent(getContext(), VoiceService.class));
            call.resolve();
        } catch (Exception e) {
            call.reject("detener: " + e);
        }
    }

    // ---- panel "te estoy escuchando" ----
    @PluginMethod
    public void escucha(PluginCall call) {
        JSObject o = new JSObject();
        o.put("activo", VoiceService.instance != null);
        o.put("oyendo", VoiceService.oyendo);
        o.put("hablando", VoiceService.hablando);
        o.put("nivel", VoiceService.nivel);
        o.put("parcial", VoiceService.parcial);
        o.put("oido", VoiceService.oido);
        o.put("activado", SystemClock.elapsedRealtime() < VoiceService.activadoHasta);
        o.put("modo", VoiceService.modoTexto());
        call.resolve(o);
    }

    // ---- perfil (se guarda solo en el celular) ----
    @PluginMethod
    public void guardarPerfil(PluginCall call) {
        try {
            prefs().edit()
                .putString("nombre", call.getString("nombre", ""))
                .putInt("edad", call.getInt("edad", 0))
                .putString("genero", call.getString("genero", ""))
                .apply();
            call.resolve();
        } catch (Exception e) {
            call.reject("guardarPerfil: " + e);
        }
    }

    @PluginMethod
    public void perfil(PluginCall call) {
        try {
            SharedPreferences sp = prefs();
            JSObject o = new JSObject();
            o.put("nombre", sp.getString("nombre", ""));
            o.put("edad", sp.getInt("edad", 0));
            o.put("genero", sp.getString("genero", ""));
            call.resolve(o);
        } catch (Exception e) {
            call.reject("perfil: " + e);
        }
    }

    // ---- velocímetro ----
    @PluginMethod
    public void gpsIniciar(PluginCall call) {
        final boolean pedir = call.getBoolean("pedir", true);
        getActivity().runOnUiThread(() -> {
            try {
                JSObject o = new JSObject();
                if (!concedido(Manifest.permission.ACCESS_FINE_LOCATION)) {
                    if (pedir) ActivityCompat.requestPermissions(getActivity(),
                        new String[]{Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION}, 8);
                    o.put("permiso", false);
                    call.resolve(o);
                    return;
                }
                if (!gpsOn) {
                    lm = (LocationManager) getContext().getSystemService(Context.LOCATION_SERVICE);
                    lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000, 0, ll, Looper.getMainLooper());
                    gpsOn = true;
                }
                getActivity().getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                o.put("permiso", true);
                call.resolve(o);
            } catch (Exception e) {
                call.reject("gpsIniciar: " + e);
            }
        });
    }

    @PluginMethod
    public void gpsLeer(PluginCall call) {
        try {
            Location l = ultima;
            boolean fresco = l != null
                && (SystemClock.elapsedRealtimeNanos() - l.getElapsedRealtimeNanos()) < 5_000_000_000L;
            float ms = (fresco && l.hasSpeed()) ? l.getSpeed() : 0;
            if (ms < 0.5f) ms = 0;
            JSObject o = new JSObject();
            o.put("activo", gpsOn);
            o.put("senal", fresco);
            o.put("gpsActivado", lm != null && lm.isProviderEnabled(LocationManager.GPS_PROVIDER));
            o.put("kmh", Math.round(ms * 3.6f));
            o.put("max", Math.round(maxKmh));
            o.put("km", Math.round(distM / 10f) / 100.0);
            o.put("precision", l != null ? Math.round(l.getAccuracy()) : -1);
            call.resolve(o);
        } catch (Exception e) {
            call.reject("gpsLeer: " + e);
        }
    }

    @PluginMethod
    public void gpsReiniciar(PluginCall call) {
        distM = 0;
        maxKmh = 0;
        call.resolve();
    }

    @PluginMethod
    public void gpsDetener(PluginCall call) {
        getActivity().runOnUiThread(() -> {
            try {
                if (lm != null && gpsOn) lm.removeUpdates(ll);
                gpsOn = false;
                getActivity().getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                call.resolve();
            } catch (Exception e) {
                call.reject("gpsDetener: " + e);
            }
        });
    }
}
