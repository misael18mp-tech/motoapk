"""Copia el codigo nativo al proyecto Android y ajusta el AndroidManifest.xml.
Uso: python aplicar.py   (despues de 'npx cap add android')"""
import pathlib, shutil, sys

base = pathlib.Path(__file__).parent
manifest = base / "android/app/src/main/AndroidManifest.xml"
destino = base / "android/app/src/main/java/com/misael/motoasistente"

if not manifest.exists():
    sys.exit("No encuentro la carpeta android. Primero corre: npx cap add android")

destino.mkdir(parents=True, exist_ok=True)
for f in (base / "nativo").glob("*.java"):
    shutil.copy(f, destino / f.name)

PERMISOS = """    <uses-permission android:name="android.permission.RECORD_AUDIO" />
    <uses-permission android:name="android.permission.ACCESS_FINE_LOCATION" />
    <uses-permission android:name="android.permission.ACCESS_COARSE_LOCATION" />
    <uses-permission android:name="android.permission.MODIFY_AUDIO_SETTINGS" />
    <uses-permission android:name="android.permission.BLUETOOTH_CONNECT" />
    <uses-permission android:name="android.permission.FOREGROUND_SERVICE" />
    <uses-permission android:name="android.permission.FOREGROUND_SERVICE_MICROPHONE" />
    <uses-permission android:name="android.permission.FOREGROUND_SERVICE_LOCATION" />
    <uses-permission android:name="android.permission.POST_NOTIFICATIONS" />
    <uses-permission android:name="android.permission.READ_CONTACTS" />
    <uses-permission android:name="android.permission.READ_PHONE_STATE" />
    <uses-permission android:name="android.permission.READ_CALL_LOG" />
    <uses-permission android:name="android.permission.ANSWER_PHONE_CALLS" />
    <uses-permission android:name="android.permission.SYSTEM_ALERT_WINDOW" />
    <queries>
        <package android:name="com.spotify.music" />
        <package android:name="com.google.android.apps.maps" />
    </queries>
"""

SERVICIOS = """        <service android:name=".VoiceService" android:exported="false"
            android:foregroundServiceType="microphone|location" />
        <service android:name=".NotifService" android:exported="true" android:label="Asistente Moto"
            android:permission="android.permission.BIND_NOTIFICATION_LISTENER_SERVICE">
            <intent-filter>
                <action android:name="android.service.notification.NotificationListenerService" />
            </intent-filter>
        </service>
"""

x = manifest.read_text(encoding="utf-8")
if "VoiceService" not in x:
    x = x.replace("<application", PERMISOS + "    <application", 1)
    x = x.replace("</application>", SERVICIOS + "    </application>", 1)
    manifest.write_text(x, encoding="utf-8")
print("Listo. Ahora corre: npx cap sync   y luego: npx cap open android")
