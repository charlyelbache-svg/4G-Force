# 4G AUTO OFF — Android

Primera versión del proyecto preparada para compilar: fuerza temporalmente LTE y programa la restauración del tipo de red que tenía cada SIM antes de activarlo.

## Qué hace

- Permite elegir 15 min, 30 min, 1 h, 2 h, 4 h o una duración personalizada.
- Usa Shizuku para ejecutar comandos de telefonía con identidad ADB (UID shell), sin root.
- Lee y guarda la máscara de red original de las ranuras SIM detectadas.
- Aplica LTE/LTE-CA (sin 2G, 3G ni 5G).
- Programa una alarma de restauración y devuelve cada SIM a su máscara original.
- Incluye restauración manual desde la pantalla principal.
- Guarda la sesión para que no se pierda al cerrar la aplicación.
- Después de un reinicio vuelve a programar el aviso/alarma; si Shizuku no está activo, muestra una notificación para iniciar Shizuku y restaurar manualmente.

## Requisitos y límites reales

1. Android 12 o posterior es la plataforma objetivo de esta primera versión, porque usa `cmd phone get-allowed-network-types-for-users` y `cmd phone set-allowed-network-types-for-users`. Aunque el APK instala desde Android 8, esos comandos pueden no existir en versiones antiguas o en firmwares modificados. En ese caso no cambia ninguna SIM. La lectura AOSP devuelve nombres de red (por ejemplo, `GPRS|EDGE|LTE`), que la aplicación convierte a la máscara binaria antes de guardarla.
2. Shizuku debe estar instalado, iniciado y autorizado para 4G AUTO OFF. No requiere root.
3. En Android 11 o posterior Shizuku puede iniciarse mediante Depuración inalámbrica. En Android anterior normalmente se necesita un ordenador con ADB.
4. En teléfonos sin root, Shizuku debe iniciarse otra vez después de cada reinicio del teléfono. Si el temporizador vence mientras Shizuku está detenido, la aplicación avisa y permite restaurar en cuanto Shizuku vuelva a estar activo.
5. La alarma puede ser retrasada por el ahorro de batería si Android no concede acceso a alarmas exactas. Para mayor puntualidad, habilita **Ajustes → Aplicaciones → Acceso especial → Alarmas y recordatorios → 4G AUTO OFF**, si tu Android muestra esa opción. También excluye la aplicación de restricciones agresivas de batería.
6. LTE-only impide la caída a 2G/3G. Las llamadas normales dependen de que VoLTE esté habilitado y funcione con la SIM y el operador. Comprueba llamadas entrantes y salientes antes de depender de este modo. Para emergencias, restaura la red original si no estás seguro de la disponibilidad de VoLTE.

## Instalación y primer uso

1. Instala **Shizuku** desde su web oficial: https://shizuku.rikka.app/download/.
2. Abre Shizuku y pulsa **Iniciar mediante depuración inalámbrica**. Sigue el proceso de emparejamiento que aparece en Shizuku (Android 11+).
3. Abre 4G AUTO OFF y pulsa **ACTIVAR 4G**.
4. Cuando Shizuku solicite autorización, concede el permiso a 4G AUTO OFF.
5. Selecciona el tiempo. La aplicación guarda la configuración anterior de cada SIM detectada y programa la restauración.
6. Para restaurar antes de tiempo, pulsa **RESTAURAR RED AHORA**.

## Compilar APK desde GitHub

Este repositorio incluye un workflow de GitHub Actions.

1. Sube el contenido de esta carpeta a un repositorio GitHub.
2. Abre la pestaña **Actions**.
3. Ejecuta **Build 4G AUTO OFF APK** o haz un push a `main`/`master`.
4. Cuando termine, abre la ejecución y descarga el artifact **4G-AUTO-OFF-debug-apk**.
5. Dentro del ZIP del artifact estará `app-debug.apk`.

## Seguridad

El servicio Shizuku de este proyecto solo acepta los dos comandos `cmd phone` de lectura/restauración de tipos de red y valida los parámetros de ranura y máscara. No solicita contactos, SMS, ubicación, llamadas ni acceso a Internet en tiempo de ejecución.

## Estado de esta entrega

Es una primera versión preparada para compilar. No se ha podido probar físicamente con una SIM ni compilar localmente en este entorno, porque aquí no hay Android SDK/Gradle instalado. La compatibilidad exacta depende del firmware, versión Android, permisos ADB y operador del teléfono.
