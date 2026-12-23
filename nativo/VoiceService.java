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
import android.content.pm.PackageManager;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.provider.Settings;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.WindowManager;
import android.widget.TextView;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class VoiceService extends Service {
    static VoiceService instance;
    static volatile String error = "";
    // lo que ve la pantalla para saber si te está escuchando
    static volatile boolean oyendo, hablando;
    static volatile int nivel;
    static volatile String parcial = "";
    static volatile long activadoHasta;

    private enum Est { LIBRE, PREGUNTA, TEXTO, CONFIRMA, COMANDO }

    private static final Pattern WAKE = Pattern.compile("^(?:\\S+\\s+)?(?:(?:oye|oiga|hey|ey|ok|hola|hoy)\\s*)mot[oa]\\b\\s*(.*)$|^mot[oa]\\b\\s*(.*)$");
    private static final Pattern NAV = Pattern.compile("(?:navega|navegar|llevame|llevanos|ruta|ir|vamos|vamonos|ve|dirigete|indicame|como llegar|quiero ir)\\s+(?:a la|a los|a las|al|a|hacia|para)\\s+(.+)");
    private static final Pattern BUSCA = Pattern.compile("^(?:pon|ponme|ponle|busca|buscame|reproduce|toca|tocame|quiero escuchar|escuchar)\\s+(?:(?:la )?(?:cancion|musica) (?:de )?|a )?(.+)");

    private final Handler h = new Handler(Looper.getMainLooper());
    private SpeechRecognizer sr;
    private TextToSpeech tts;
    private AudioManager am;
    private boolean ttsOk, escuchando, llamada;
    private String numLlamada;
    private Est est = Est.LIBRE;
    private String textoPend, ultQuien, ultTexto;
    private Notification.Action ultAccion;

    // velocidad (GPS) y globo flotante
    private LocationManager lm;
    private volatile Location ultimaUbic;
    private WindowManager wm;
    private TextView velView;
    private boolean velVisible = true;
    private final LocationListener ll = new LocationListener() {
        @Override public void onLocationChanged(Location l) { ultimaUbic = l; }
        @Override public void onProviderEnabled(String p) {}
        @Override public void onProviderDisabled(String p) {}
        @Override public void onStatusChanged(String p, int s, Bundle b) {}
    };

    // ---------- ciclo de vida ----------
    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;
        error = "";
        try { arranca(); }
        catch (Throwable t) {
            error = t.getClass().getSimpleName() + ": " + t.getMessage();
            stopSelf();
        }
    }

    private void arranca() {
        getSystemService(NotificationManager.class).createNotificationChannel(
            new NotificationChannel("moto", "Asistente moto", NotificationManager.IMPORTANCE_LOW));
        Notification n = new Notification.Builder(this, "moto")
            .setContentTitle("Asistente moto activo")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now).build();
        boolean conGps = checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION)
            == PackageManager.PERMISSION_GRANTED;
        if (Build.VERSION.SDK_INT >= 29) {
            int tipo = ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE;
            if (conGps) tipo |= ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION;
            try {
                startForeground(1, n, tipo);
            } catch (Exception e) {
                error = "Sin ubicación en segundo plano (" + e.getClass().getSimpleName() + "). Sube también aplicar.py a GitHub.";
                startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE);
            }
        } else startForeground(1, n);

        am = (AudioManager) getSystemService(AUDIO_SERVICE);
        try { am.startBluetoothSco(); am.setBluetoothScoOn(true); } catch (Exception e) { error = "Bluetooth: " + e.getClass().getSimpleName(); }
        registerReceiver(llamadas, new IntentFilter(TelephonyManager.ACTION_PHONE_STATE_CHANGED));
        if (conGps) iniciaGps();
        creaVelocidad();

        tts = new TextToSpeech(this, status -> {
            if (status != TextToSpeech.SUCCESS) return;
            tts.setLanguage(new Locale("es", "MX"));
            ttsOk = true;
            tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
                @Override public void onStart(String id) { hablando = true; }
                @Override public void onDone(String id) { hablando = false; seguir(); }
                @Override public void onError(String id) { hablando = false; seguir(); }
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
        oyendo = false; hablando = false; parcial = ""; nivel = 0;
        h.removeCallbacksAndMessages(null);
        try { unregisterReceiver(llamadas); } catch (Exception ignored) {}
        if (sr != null) { sr.destroy(); sr = null; }
        if (tts != null) { tts.shutdown(); }
        if (lm != null) { try { lm.removeUpdates(ll); } catch (Exception ignored) {} }
        quitaVelocidad();
        if (am != null) { try { am.stopBluetoothSco(); am.setBluetoothScoOn(false); } catch (Exception ignored) {} }
        super.onDestroy();
    }

    // ---------- voz ----------
    void hablar(String t) {
        h.post(() -> {
            if (!ttsOk) return;
            if (sr != null && escuchando) { sr.cancel(); escuchando = false; oyendo = false; parcial = ""; }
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
                @Override public void onReadyForSpeech(Bundle b) { oyendo = true; parcial = ""; }
                @Override public void onBeginningOfSpeech() {}
                @Override public void onRmsChanged(float v) { nivel = Math.max(0, Math.min(10, Math.round(v))); }
                @Override public void onBufferReceived(byte[] b) {}
                @Override public void onEndOfSpeech() {}
                @Override public void onPartialResults(Bundle b) {
                    ArrayList<String> r = b.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
                    if (r == null || r.isEmpty()) return;
                    parcial = r.get(0);
                    if (WAKE.matcher(norm(parcial)).find()) activadoHasta = SystemClock.elapsedRealtime() + 8000;
                }
                @Override public void onEvent(int t, Bundle b) {}
                @Override public void onError(int e) { escuchando = false; oyendo = false; parcial = ""; seguir(); }
                @Override public void onResults(Bundle b) {
                    escuchando = false; oyendo = false; parcial = "";
                    ArrayList<String> r = b.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
                    if (r != null && !r.isEmpty()) procesarLista(r);
                    seguir();
                }
            });
        }
        Intent i = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE, "es-MX");
        i.putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5);
        i.putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true);
        i.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1500);
        i.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 1200);
        escuchando = true;
        sr.startListening(i);
    }

    private static String norm(String s) {
        return Normalizer.normalize(s.toLowerCase(Locale.ROOT), Normalizer.Form.NFD)
            .replaceAll("\\p{M}", "").replaceAll("[^a-z0-9 ]", " ").replaceAll("\\s+", " ").trim();
    }

    // ---------- interpretar lo que dices ----------
    static volatile String oido = "";
    private long comandoHasta;

    private static String sinWake(Matcher w) {
        String g = w.group(1) != null ? w.group(1) : w.group(2);
        return g == null ? "" : g.trim();
    }

    /** Recibe las alternativas del reconocedor y elige la que sí trae "Oye moto". */
    private void procesarLista(ArrayList<String> r) {
        String primera = r.get(0);
        if (est != Est.LIBRE) { oido = primera; procesar(primera); return; }
        for (String alt : r) {
            if (WAKE.matcher(norm(alt)).find()) { oido = alt + "  ✓"; procesar(alt); return; }
        }
        oido = primera + "  (sin \"Oye moto\")";
    }

    /** Texto corto de lo que la app espera ahora, para mostrarlo en pantalla. */
    static String modoTexto() {
        VoiceService v = instance;
        if (v == null) return "";
        switch (v.est) {
            case COMANDO: return "Dime la orden";
            case TEXTO: return "Dictando tu respuesta";
            case CONFIRMA: return "Confirma con sí o no";
            case PREGUNTA: return "¿Quieres responder? Di sí o no";
            default: return "Di: Oye moto…";
        }
    }

    private void procesar(String raw) {
        String t = norm(raw);
        if (est == Est.COMANDO) {
            est = Est.LIBRE;
            if (SystemClock.elapsedRealtime() <= comandoHasta) {
                Matcher w = WAKE.matcher(t);
                comando(w.find() ? sinWake(w) : t);
                return;
            }
        }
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
        if (w.find()) comando(sinWake(w));
    }

    private void comando(String c) {
        Matcher m;
        if (c.isEmpty()) {            // dijo solo "Oye moto": espera la orden en la siguiente frase
            est = Est.COMANDO;
            comandoHasta = SystemClock.elapsedRealtime() + 8000;
            activadoHasta = comandoHasta;
            hablar("Dime");
            return;
        }
        if (llamada) {
            if (c.matches(".*\\b(contesta|contestala|contestale|responde|acepta|si)\\b.*")) { contestar(true); return; }
            if (c.matches(".*\\b(rechaza|rechazala|cuelga|ignora|ignorala|no)\\b.*")) { contestar(false); return; }
        }
        boolean audio = c.matches(".*\\b(volumen|musica|sonido|fuerte|bajo)\\b.*");
        if ((m = NAV.matcher(c)).find()) navegar(m.group(1));
        else if (c.matches(".*\\b(siguiente|salta|saltala|adelanta|otra|cambia|cambiala|pasa|pasala)\\b.*")) tecla(KeyEvent.KEYCODE_MEDIA_NEXT);
        else if (c.matches(".*\\b(anterior|atras|regresa|regresala|devuelve|devuelvela)\\b.*")) tecla(KeyEvent.KEYCODE_MEDIA_PREVIOUS);
        else if (c.matches(".*\\b(pausa|pausala|deten|detenla|detener|silencio|callate|stop)\\b.*")
                 || c.matches("para(?: la)?(?: musica| cancion)?")) tecla(KeyEvent.KEYCODE_MEDIA_PAUSE);
        else if (c.matches("(?:continua|continuala|reanuda|reanudala|reproduce|play|sigue|ponle|pon|toca)(?: la)?(?: musica| cancion)?")) tecla(KeyEvent.KEYCODE_MEDIA_PLAY);
        else if (audio && c.matches(".*\\b(sube|subele|aumenta|mas fuerte|mas alto)\\b.*"))
            am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI);
        else if (audio && c.matches(".*\\b(baja|bajale|disminuye|mas bajo|menos)\\b.*"))
            am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI);
        else if (c.contains("velocidad") && (c.contains("oculta") || c.contains("quita"))) mostrarVelocidad(false);
        else if (c.contains("velocidad") && (c.contains("muestra") || c.contains("pon"))) mostrarVelocidad(true);
        else if (c.contains("velocidad") || c.contains("que tan rapido")) decirVelocidad();
        else if ((m = BUSCA.matcher(c)).find()) spotify(m.group(1));
        else if (c.matches(".*\\b(contesta|contestale|responde|respondele)\\b.*")) responder();
        else if (c.matches(".*\\b(lee|leelo|leeme|repite|repitelo|repiteme|mensaje|mensajes|que dice|que decia)\\b.*")) {
            if (ultTexto == null) hablar("No hay mensajes");
            else hablar("Mensaje de " + ultQuien + ": " + ultTexto);
        }
        else hablar("No entendí. Escuché: " + (c.length() > 60 ? c.substring(0, 60) : c));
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

    // ---------- velocidad ----------
    private void iniciaGps() {
        try {
            lm = (LocationManager) getSystemService(LOCATION_SERVICE);
            lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000, 0, ll, Looper.getMainLooper());
        } catch (Exception e) { lm = null; }
    }

    /** km/h actuales, o null si no hay señal reciente. */
    private Integer kmh() {
        Location l = ultimaUbic;
        if (l == null) return null;
        if (SystemClock.elapsedRealtimeNanos() - l.getElapsedRealtimeNanos() > 5_000_000_000L) return null;
        float ms = l.hasSpeed() ? l.getSpeed() : 0;
        return ms < 0.5f ? 0 : Math.round(ms * 3.6f);
    }

    private void decirVelocidad() {
        if (lm == null) { hablar("No tengo permiso de ubicación. Ábrelo en la pestaña Velocidad."); return; }
        if (!lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) { hablar("Activa la ubicación del celular."); return; }
        Integer v = kmh();
        if (v == null) hablar("Todavía no tengo señal de GPS.");
        else if (v == 0) hablar("Estás detenido.");
        else hablar("Vas a " + v + " kilómetros por hora.");
    }

    private int dp(int v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()));
    }

    private void creaVelocidad() {
        if (!Settings.canDrawOverlays(this)) return;
        try {
            wm = (WindowManager) getSystemService(WINDOW_SERVICE);
            velView = new TextView(this);
            velView.setTextColor(0xFFFFD400);
            velView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 26);
            velView.setTypeface(Typeface.DEFAULT_BOLD);
            velView.setPadding(dp(14), dp(6), dp(14), dp(6));
            GradientDrawable fondo = new GradientDrawable();
            fondo.setColor(0xB3000000);
            fondo.setCornerRadius(dp(12));
            velView.setBackground(fondo);
            velView.setText("-- km/h");
            WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
                PixelFormat.TRANSLUCENT);
            lp.gravity = Gravity.TOP | Gravity.END;
            lp.x = dp(12);
            lp.y = dp(200);
            wm.addView(velView, lp);
            h.post(actualizaVelocidad);
        } catch (Exception e) { velView = null; }
    }

    private final Runnable actualizaVelocidad = new Runnable() {
        @Override public void run() {
            if (velView == null) return;
            Integer v = kmh();
            velView.setText(v == null ? "GPS..." : v + " km/h");
            velView.setVisibility(velVisible ? android.view.View.VISIBLE : android.view.View.GONE);
            h.postDelayed(this, 1000);
        }
    };

    private void mostrarVelocidad(boolean si) {
        velVisible = si;
        if (velView == null) { hablar("Falta el permiso para mostrar sobre otras apps."); return; }
        velView.setVisibility(si ? android.view.View.VISIBLE : android.view.View.GONE);
        hablar(si ? "Velocidad visible" : "Velocidad oculta");
    }

    private void quitaVelocidad() {
        if (velView != null && wm != null) { try { wm.removeView(velView); } catch (Exception ignored) {} }
        velView = null;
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
