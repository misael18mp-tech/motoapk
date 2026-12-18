package com.misael.motoasistente;

import android.app.*;
import android.app.RemoteInput;
import android.content.*;
import android.content.pm.ServiceInfo;
import android.database.Cursor;
import android.media.AudioManager;
import android.net.Uri;
import android.os.*;
import android.provider.ContactsContract;
import android.provider.MediaStore;
import android.speech.*;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.telecom.TelecomManager;
import android.telephony.TelephonyManager;
import android.view.KeyEvent;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class VoiceService extends Service {
    static VoiceService instance;

    private enum Est { LIBRE, PREGUNTA, TEXTO, CONFIRMA }

    private static final Pattern WAKE = Pattern.compile("^(?:oye |hey |ok )?moto\\b[ ,]*(.*)$");
    private static final Pattern NAV = Pattern.compile("(?:navega|llevame|ruta|ir|vamos)\\s+(?:a la|al|a|hacia)\\s+(.+)");
    private static final Pattern BUSCA = Pattern.compile("^(?:pon|busca|reproduce|toca)\\s+(.+)");

    private final Handler h = new Handler(Looper.getMainLooper());
    private SpeechRecognizer sr;
    private TextToSpeech tts;
    private AudioManager am;
    private boolean ttsOk, escuchando, llamada;
    private String numLlamada;
    private Est est = Est.LIBRE;
    private String textoPend, ultQuien, ultTexto;
    private Notification.Action ultAccion;

    // ---------- ciclo de vida ----------
    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;
        getSystemService(NotificationManager.class).createNotificationChannel(
            new NotificationChannel("moto", "Asistente moto", NotificationManager.IMPORTANCE_LOW));
        Notification n = new Notification.Builder(this, "moto")
            .setContentTitle("Asistente moto activo")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now).build();
        if (Build.VERSION.SDK_INT >= 29) startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE);
        else startForeground(1, n);

        am = (AudioManager) getSystemService(AUDIO_SERVICE);
        am.startBluetoothSco();
        am.setBluetoothScoOn(true);
        registerReceiver(llamadas, new IntentFilter(TelephonyManager.ACTION_PHONE_STATE_CHANGED));

        tts = new TextToSpeech(this, status -> {
            if (status != TextToSpeech.SUCCESS) return;
            tts.setLanguage(new Locale("es", "MX"));
            ttsOk = true;
            tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
                @Override public void onStart(String id) {}
                @Override public void onDone(String id) { seguir(); }
                @Override public void onError(String id) { seguir(); }
            });
            SharedPreferences sp = getSharedPreferences("moto", MODE_PRIVATE);
            String nom = sp.getString("nombre", "");
            String gen = sp.getString("genero", "");
            String hola = "mujer".equals(gen) ? "Bienvenida" : "hombre".equals(gen) ? "Bienvenido" : "Hola";
            hablar("Asistente listo. " + hola + (nom.isEmpty() ? "" : ", " + nom));
        });
    }

    @Override public int onStartCommand(Intent i, int f, int id) { return START_STICKY; }
    @Override public IBinder onBind(Intent i) { return null; }

    @Override
    public void onDestroy() {
        instance = null;
        h.removeCallbacksAndMessages(null);
        try { unregisterReceiver(llamadas); } catch (Exception ignored) {}
        if (sr != null) { sr.destroy(); sr = null; }
        if (tts != null) { tts.shutdown(); }
        am.stopBluetoothSco();
        am.setBluetoothScoOn(false);
        super.onDestroy();
    }

    // ---------- voz ----------
    void hablar(String t) {
        h.post(() -> {
            if (!ttsOk) return;
            if (sr != null && escuchando) { sr.cancel(); escuchando = false; }
            tts.speak(t, TextToSpeech.QUEUE_ADD, null, "u" + System.nanoTime());
        });
    }

    private void seguir() {
        h.postDelayed(() -> { if (!tts.isSpeaking()) escuchar(); }, 500);
    }

    private void escuchar() {
        if (escuchando || instance == null) return;
        if (sr == null) {
            sr = SpeechRecognizer.createSpeechRecognizer(this);
            sr.setRecognitionListener(new RecognitionListener() {
                @Override public void onReadyForSpeech(Bundle b) {}
                @Override public void onBeginningOfSpeech() {}
                @Override public void onRmsChanged(float v) {}
                @Override public void onBufferReceived(byte[] b) {}
                @Override public void onEndOfSpeech() {}
                @Override public void onPartialResults(Bundle b) {}
                @Override public void onEvent(int t, Bundle b) {}
                @Override public void onError(int e) { escuchando = false; seguir(); }
                @Override public void onResults(Bundle b) {
                    escuchando = false;
                    ArrayList<String> r = b.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
                    if (r != null && !r.isEmpty()) procesar(r.get(0));
                    seguir();
                }
            });
        }
        Intent i = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE, "es-MX");
        i.putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3);
        escuchando = true;
        sr.startListening(i);
    }

    private static String norm(String s) {
        return Normalizer.normalize(s.toLowerCase(Locale.ROOT), Normalizer.Form.NFD)
            .replaceAll("\\p{M}", "").replaceAll("[^a-z0-9 ]", " ").replaceAll("\\s+", " ").trim();
    }

    // ---------- interpretar lo que dices ----------
    private void procesar(String raw) {
        String t = norm(raw);
        if (est == Est.CONFIRMA) {
            if (t.matches(".*\\bno\\b.*|.*cancela.*")) { est = Est.LIBRE; hablar("Cancelado"); }
            else if (t.matches(".*\\b(si|envialo|enviar|manda|mandalo)\\b.*")) enviar();
            else { est = Est.TEXTO; hablar("Dime de nuevo el mensaje"); }
            return;
        }
        if (est == Est.TEXTO) {
            if (t.contains("cancela")) { est = Est.LIBRE; hablar("Cancelado"); return; }
            textoPend = raw;
            est = Est.CONFIRMA;
            hablar("Dices: " + raw + ". ¿Lo envío?");
            return;
        }
        if (est == Est.PREGUNTA) {
            est = Est.LIBRE;
            if (t.matches(".*\\b(si|responde|contesta)\\b.*")) { responder(); return; }
            if (t.matches(".*\\bno\\b.*")) return;
        }
        Matcher w = WAKE.matcher(t);
        if (w.find()) comando(w.group(1).trim());
    }

    private void comando(String c) {
        Matcher m;
        if (llamada) {
            if (c.matches(".*\\b(contesta|responde|acepta|si)\\b.*")) { contestar(true); return; }
            if (c.matches(".*\\b(rechaza|cuelga|ignora)\\b.*")) { contestar(false); return; }
        }
        if ((m = NAV.matcher(c)).find()) navegar(m.group(1));
        else if (c.matches(".*\\b(siguiente|salta|cambia)\\b.*")) tecla(KeyEvent.KEYCODE_MEDIA_NEXT);
        else if (c.matches(".*\\b(anterior|regresa)\\b.*")) tecla(KeyEvent.KEYCODE_MEDIA_PREVIOUS);
        else if (c.matches(".*\\b(pausa|deten|silencio)\\b.*")) tecla(KeyEvent.KEYCODE_MEDIA_PAUSE);
        else if (c.matches("(continua|reanuda|reproduce|play)")) tecla(KeyEvent.KEYCODE_MEDIA_PLAY);
        else if (c.contains("sube") && c.contains("volumen"))
            am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI);
        else if (c.contains("baja") && c.contains("volumen"))
            am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI);
        else if ((m = BUSCA.matcher(c)).find()) spotify(m.group(1));
        else if (c.matches(".*\\b(lee|repite|leelo)\\b.*")) {
            if (ultTexto == null) hablar("No hay mensajes");
            else hablar("Mensaje de " + ultQuien + ": " + ultTexto);
        }
        else if (c.matches(".*\\b(contesta|responde)\\b.*")) responder();
        else hablar("No te entendí");
    }

    // ---------- acciones ----------
    private void lanzar(Intent i, String ok) {
        try { i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK); startActivity(i); hablar(ok); }
        catch (Exception e) { hablar("No pude abrir la aplicación"); }
    }

    private void navegar(String destino) {
        lanzar(new Intent(Intent.ACTION_VIEW, Uri.parse("google.navigation:q=" + Uri.encode(destino) + "&mode=l"))
            .setPackage("com.google.android.apps.maps"), "Navegando a " + destino);
    }

    private void spotify(String q) {
        Intent i = new Intent(MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH);
        i.setPackage("com.spotify.music");
        i.putExtra(MediaStore.EXTRA_MEDIA_FOCUS, "vnd.android.cursor.item/*");
        i.putExtra(SearchManager.QUERY, q);
        lanzar(i, "Buscando " + q);
    }

    private void tecla(int k) {
        am.dispatchMediaKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, k));
        am.dispatchMediaKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, k));
    }

    private void contestar(boolean si) {
        try {
            TelecomManager tm = (TelecomManager) getSystemService(TELECOM_SERVICE);
            if (si) tm.acceptRingingCall(); else tm.endCall();
        } catch (SecurityException e) { hablar("Me falta el permiso de llamadas"); }
    }

    // ---------- mensajes ----------
    void alMensaje(String quien, String texto, Notification.Action accion) {
        h.post(() -> {
            if (est == Est.TEXTO || est == Est.CONFIRMA) return; // no cambiar destinatario a media respuesta
            ultQuien = quien; ultTexto = texto; ultAccion = accion;
            est = accion != null ? Est.PREGUNTA : Est.LIBRE;
            hablar("Mensaje de " + quien + ": " + texto + (accion != null ? ". ¿Quieres responder?" : ""));
        });
    }

    private void responder() {
        if (ultAccion == null) { hablar("No tengo un mensaje al que responder"); return; }
        est = Est.TEXTO;
        hablar("¿Qué le respondo a " + ultQuien + "?");
    }

    private void enviar() {
        try {
            Intent i = new Intent();
            Bundle b = new Bundle();
            RemoteInput[] ris = ultAccion.getRemoteInputs();
            for (RemoteInput ri : ris) b.putCharSequence(ri.getResultKey(), textoPend);
            RemoteInput.addResultsToIntent(ris, i, b);
            ultAccion.actionIntent.send(this, 0, i);
            hablar("Enviado");
        } catch (Exception e) { hablar("No pude enviar el mensaje"); }
        est = Est.LIBRE;
    }

    // ---------- llamadas ----------
    private final BroadcastReceiver llamadas = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            String s = i.getStringExtra(TelephonyManager.EXTRA_STATE);
            String num = i.getStringExtra(TelephonyManager.EXTRA_INCOMING_NUMBER);
            if (num != null) numLlamada = num;
            if (TelephonyManager.EXTRA_STATE_RINGING.equals(s)) {
                if (!llamada) {
                    llamada = true;
                    h.postDelayed(() -> { if (llamada) hablar("Llamada de " + nombre(numLlamada) + ". ¿La contesto?"); }, 1200);
                }
            } else { llamada = false; numLlamada = null; }
        }
    };

    private String nombre(String num) {
        if (num == null || num.isEmpty()) return "un número desconocido";
        Uri u = Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(num));
        try (Cursor c = getContentResolver().query(u, new String[]{ContactsContract.PhoneLookup.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst()) return c.getString(0);
        } catch (Exception ignored) {}
        return num;
    }
}
