package com.misael.motoasistente;

import android.app.Notification;
import android.os.Bundle;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

public class NotifService extends NotificationListenerService {
    private static final Set<String> APPS = new HashSet<>(Arrays.asList(
        "com.whatsapp", "com.whatsapp.w4b", "com.google.android.apps.messaging",
        "com.samsung.android.messaging", "org.telegram.messenger"));
    private String ultimo = "";

    @Override
    public void onNotificationPosted(StatusBarNotification sbn) {
        if (VoiceService.instance == null || !APPS.contains(sbn.getPackageName())) return;
        Notification n = sbn.getNotification();
        if ((n.flags & Notification.FLAG_GROUP_SUMMARY) != 0) return;
        Bundle e = n.extras;
        CharSequence quien = e.getCharSequence(Notification.EXTRA_TITLE);
        CharSequence texto = e.getCharSequence(Notification.EXTRA_TEXT);
        if (quien == null || texto == null) return;
        String clave = sbn.getKey() + quien + texto;
        if (clave.equals(ultimo)) return;
        ultimo = clave;
        Notification.Action resp = null;
        if (n.actions != null) {
            for (Notification.Action a : n.actions) {
                if (a.getRemoteInputs() != null && a.getRemoteInputs().length > 0) { resp = a; break; }
            }
        }
        VoiceService.instance.alMensaje(quien.toString(), texto.toString(), resp);
    }
}
