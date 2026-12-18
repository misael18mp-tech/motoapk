package com.misael.motoasistente;

import android.Manifest;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;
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
            Manifest.permission.ANSWER_PHONE_CALLS, Manifest.permission.POST_NOTIFICATIONS}
        : new String[]{Manifest.permission.RECORD_AUDIO, Manifest.permission.READ_CONTACTS,
            Manifest.permission.READ_PHONE_STATE, Manifest.permission.READ_CALL_LOG,
            Manifest.permission.ANSWER_PHONE_CALLS};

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
            call.resolve(o);
        } catch (Exception e) {
            call.reject("estado: " + e);
        }
    }

    // Las acciones que tocan la pantalla se ejecutan en el hilo principal.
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
}
