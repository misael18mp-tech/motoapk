# Asistente Moto

App de Android que escucha por tu intercomunicador y controla navegación, mensajes, llamadas y Spotify con la voz.

## Requisitos (una vez)
- Node.js 18 o más nuevo
- Android Studio (incluye el SDK y Java)
- Un celular Android 10 o más nuevo, con Spotify y Google Maps

## Compilar
```
npm install
npx cap add android
python aplicar.py
npx cap sync
npx cap open android
```
En Android Studio, espera a que termine el "Gradle sync" y luego:
- Conecta el celular por USB con la depuración USB activada y toca **Run**, o
- **Build → Build APK(s)** y pasa el APK al celular.

## Primer uso en el celular
1. Abre la app y completa los 3 pasos (permisos, acceso a notificaciones, mostrar sobre otras apps).
2. Ajustes de Android → Apps → Asistente Moto → Batería → **Sin restricciones**.
3. Conecta el intercomunicador al celular y toca **Iniciar**.
4. Prueba: "Oye moto, pon Queen".

## Si algo falla
Copia el mensaje de error de Android Studio (pestaña Build) y mándaselo a Claude.

## Compilar sin Android Studio (GitHub)
1. Crea un repositorio nuevo en github.com (puede ser privado).
2. Sube todos los archivos de esta carpeta (Add file → Upload files), menos `.github`.
3. Crea el flujo a mano: Add file → Create new file, escribe el nombre `.github/workflows/apk.yml`
   y pega el contenido del archivo apk.yml. Guarda con Commit.
4. Pestaña **Actions** → "Compilar APK" → **Run workflow**. Tarda unos 5 a 10 minutos.
5. Entra a la ejecución terminada y descarga `asistente-moto-apk` (abajo, en Artifacts). Descomprime
   el zip y pasa `app-debug.apk` al celular. Si falla, abre el paso en rojo y copia el error.
