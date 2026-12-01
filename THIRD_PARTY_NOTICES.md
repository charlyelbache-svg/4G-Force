# Avisos de dependencias de terceros

Este proyecto incorpora dependencias externas. Conserva los avisos y licencias de cada dependencia al redistribuir el APK y verifica las condiciones de las versiones concretas.

- **libadb-android 3.1.1** — https://github.com/MuntashirAkon/libadb-android — el proyecto upstream indica licencia dual GPL-3.0-or-later o Apache-2.0 y advierte de una dependencia LGPL al escoger Apache-2.0. La biblioteca declara que no ha pasado una auditoría de seguridad.
- **sun-security-android 1.1** — https://github.com/MuntashirAkon/sun-security-android — se utiliza para generar y firmar el certificado X.509 de la identidad ADB. El proyecto upstream publica GPL-2.0 con una excepción de classpath; conserva el texto de licencia y la excepción de la versión resuelta.
- **AndroidHiddenApiBypass 6.1** — https://github.com/LSPosed/AndroidHiddenApiBypass — licencia Apache-2.0. Se utiliza para permitir el acceso al método de exportación de material TLS en la clase interna de Conscrypt necesaria durante el emparejamiento ADB en el mismo dispositivo.

Las dependencias se resuelven desde los repositorios Maven declarados en Gradle; no se copia código fuente de estos proyectos en este repositorio.
