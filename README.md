# 4G AUTO OFF — conexión ADB integrada

Proyecto Android para mantener LTE temporalmente y recuperar, al terminar el temporizador, la configuración de red que tenía cada ranura SIM antes de activar el modo LTE.

Esta variante elimina la aplicación auxiliar Shizuku. En su lugar incorpora dentro de 4G AUTO OFF un cliente ADB inalámbrico que se empareja directamente con el servicio `adbd` de Android. No requiere root, pero sí una autorización ADB del propio sistema.

## Funciones

- Duraciones de 15 min, 30 min, 1 h, 2 h, 4 h y tiempo personalizado de 5 a 1440 minutos.
- Lee y guarda la máscara de red original de las ranuras SIM detectadas.
- Aplica una máscara LTE/LTE-CA temporal, excluyendo 2G, 3G y 5G.
- Programa una alarma para restaurar las máscaras originales.
- Incluye restauración manual.
- Conserva la sesión y la copia de seguridad al cerrar la aplicación.
- Vuelve a programar la alarma después de un reinicio.
- Mantiene guardada la copia original si una restauración automática falla, para permitir una restauración manual posterior.
- La conexión ADB ejecuta únicamente los dos comandos `cmd phone` necesarios; no expone una terminal arbitraria desde la interfaz.

## Requisitos y límites reales

1. **Android 11 (API 30) o posterior** para la depuración inalámbrica integrada. El APK conserva `minSdk 26` para poder instalarse en sistemas anteriores, pero la función ADB integrada se declara no compatible antes de Android 11.
2. Activar **Opciones de desarrollador → Depuración inalámbrica**.
3. En el primer uso, abrir **Depuración inalámbrica → Vincular dispositivo con código**, copiar el puerto y el código de seis dígitos y escribirlos en 4G AUTO OFF.
4. El teléfono debe estar conectado a una red Wi-Fi y mantener activa **Depuración inalámbrica** para que el APK pueda reconectarse al servicio ADB local. Esta solución no es adecuada cuando el teléfono no tiene ninguna red Wi-Fi disponible. Android puede detener la depuración inalámbrica o cambiar sus condiciones; si la conexión no está disponible cuando vence el temporizador, la app conserva la copia original y avisa para que el usuario restaure al reactivar la depuración inalámbrica.
5. Después de reiniciar el teléfono, comprueba que **Depuración inalámbrica** siga activa. Si Android la desactiva, vuelve a activarla y usa **RESTAURAR RED AHORA**. La clave ADB de esta aplicación se guarda en el almacenamiento privado, pero Android controla cuándo permite conexiones inalámbricas.
6. La app usa `cmd phone get-allowed-network-types-for-users` y `cmd phone set-allowed-network-types-for-users`. El fabricante, la versión del sistema y el módem pueden no exponer estos comandos o pueden rechazarlos. La compatibilidad debe comprobarse en cada dispositivo.
7. La alarma exacta puede depender del permiso especial **Alarmas y recordatorios** y de las restricciones de batería. Android puede retrasar una alarma no exacta.
8. LTE exclusivo puede impedir llamadas tradicionales cuando VoLTE no está habilitado o no funciona con la línea/operador. Comprueba llamadas entrantes y salientes antes de depender del modo LTE y conserva la posibilidad de restaurar la red.

## Primer uso

1. Instala y abre **4G AUTO OFF**.
2. Entra en **Opciones de desarrollador** y activa **Depuración inalámbrica**.
3. Abre **Depuración inalámbrica → Vincular dispositivo con código**.
4. En 4G AUTO OFF pulsa **EMPAREJAR ESTE TELÉFONO**, introduce el puerto y el código de seis dígitos y espera la confirmación.
5. Selecciona la duración y pulsa **ACTIVAR 4G**.
6. Para volver antes de tiempo, pulsa **RESTAURAR RED AHORA**.

No se instala ni se inicia la aplicación Shizuku. El cliente ADB está integrado en este APK. La autorización se hace directamente con el código de emparejamiento que genera Android. Para emparejar desde el mismo teléfono, la aplicación usa AndroidHiddenApiBypass con una excepción limitada a `com.android.org.conscrypt.Conscrypt`, requerida por la biblioteca ADB para acceder a `exportKeyingMaterial`; no se habilitan todas las APIs ocultas.

## Compilar APK con GitHub Actions

El repositorio incluye `.github/workflows/android.yml`.

1. Sube el contenido completo de esta carpeta a tu repositorio (incluida la carpeta oculta `.github`).
2. Abre **Actions**.
3. Ejecuta **Build 4G AUTO OFF APK** o haz push a `main`/`master`.
4. Descarga el artifact **4G-AUTO-OFF-debug-apk**.
5. Dentro del ZIP del artifact encontrarás `app-debug.apk`.

## Paquetes y licencias de terceros

- `libadb-android` 3.1.1: cliente ADB Android, distribuido por su proyecto bajo GPL-3.0-or-later o Apache-2.0 (el proyecto upstream advierte de una dependencia LGPL en la opción Apache). Repositorio: https://github.com/MuntashirAkon/libadb-android
- `sun-security-android` 1.1: clases X.509 utilizadas para crear la identidad ADB. El proyecto upstream publica GPL-2.0 con una excepción de classpath. Repositorio: https://github.com/MuntashirAkon/sun-security-android
- **AndroidHiddenApiBypass 6.1** — https://github.com/LSPosed/AndroidHiddenApiBypass — licencia Apache-2.0. Se utiliza para permitir únicamente el acceso de emparejamiento a la clase Conscrypt interna que requiere el protocolo ADB.

Revisa y conserva los avisos/licencias de cada dependencia al redistribuir el APK.

## Identidad Android

Se conserva el paquete `com.zeusvision.auto4g` para mantener el identificador que ya usa este proyecto. El nombre visible de la aplicación es **4G AUTO OFF**.

## Estado de esta entrega

Esta variante elimina la dependencia de la aplicación Shizuku y ejecuta la comunicación ADB desde el mismo APK. No elimina la autorización de Android: requiere Android 11 o posterior, Wi-Fi disponible y Depuración inalámbrica activa. Tampoco puede garantizar la restauración si Android apaga la depuración inalámbrica, se pierde Wi-Fi, el fabricante bloquea los comandos telefónicos o el sistema detiene el proceso de restauración.

El código está preparado para compilar mediante GitHub Actions. No se ha podido ejecutar una compilación Android local en este entorno porque no hay Android SDK ni Gradle instalados. La siguiente compilación del workflow debe tratarse como prueba de integración; el emparejamiento, la conexión local y la modificación/restauración de red todavía necesitan validación en un teléfono físico.
