# Allo en F-Droid

<p align="center">
  <a href="README.es.md">Español</a> |
  <a href="README.md">English</a>
</p>

Notas para meter Allo en el repositorio principal de F-Droid (#341): qué se ha
cambiado en este repositorio y por qué, qué se ha comprobado y qué falta.

Hasta entonces la app se sirve desde el repositorio de F-Droid de las apps de
cloudless.club, https://fdroid.cloudless.club/repo, mantenido en
[gnacho/cloudless-fdroid](https://github.com/gnacho/cloudless-fdroid).

## Fuentes

- Inclusion Policy: https://f-droid.org/docs/Inclusion_Policy/
- Anti-Features: https://f-droid.org/docs/Anti-Features/
- Build Metadata Reference: https://f-droid.org/docs/Build_Metadata_Reference/
- Reproducible Builds: https://f-droid.org/docs/Reproducible_Builds/
- Descripciones, gráficos y capturas: https://f-droid.org/docs/All_About_Descriptions_Graphics_and_Screenshots/
- Escáner de fdroidserver: https://gitlab.com/fdroid/fdroidserver/-/blob/master/fdroidserver/scanner.py

## Dos variantes

La app de Android se compila en dos variantes (*flavours*) de una misma
dimensión `distribution`, con el mismo application id:

| Variante | Comando                    | Actualizador en la app |
|----------|----------------------------|------------------------|
| `github` | `assembleGithubRelease`    | sí (#333)              |
| `fdroid` | `assembleFdroidRelease`    | no                     |

Por qué la compilación de F-Droid no puede conservar el actualizador:

1. La Inclusion Policy dice que una app "must not download additional executable
   binary files (e.g. add-ons, auto-updates, etc.) without explicit user
   consent", y ese consentimiento tiene que decir que así se saltan las
   comprobaciones de F-Droid.
2. Anti-Features incluye "Checking for updates without your knowledge or
   permission" dentro de Tracking. El actualizador consulta `api.github.com`.
3. F-Droid firma lo que compila con su propia clave, así que Android rechaza de
   todos modos un APK de GitHub instalado encima. El actualizador solo podría
   fallar.

El actualizador vive en `composeApp/src/androidGithub/` (código, manifiesto con
`REQUEST_INSTALL_PACKAGES` y el `FileProvider`, `update_paths.xml`), así que nada
de él llega al APK de fdroid. `androidFdroid/Distribution.kt` no devuelve
actualizador, y la pantalla de ajustes muestra entonces solo la versión.
`tools/check-the-fdroid-build-has-no-updater.py` lo garantiza desde el código y,
en la CI, también desde los APK compilados mediante `aapt2`.

Comprobado en las compilaciones de release (`unzip -p <apk> 'classes*.dex' | grep -ac ...`
y `aapt2 dump`):

| En el APK                        | fdroid | github |
|----------------------------------|--------|--------|
| `REQUEST_INSTALL_PACKAGES`       | 0      | 1      |
| `UpdateFileProvider`             | 0      | 1      |
| `api.github.com` en el dex       | 0      | 1      |
| `com/google/android/gms`, `firebase`, `play`, `mlkit` | 0 | - |

El APK *debug* de fdroid aún contiene la cadena `api.github.com`: es
`Updates.RELEASES_URL` en `shared`, que nada llama en esa variante, y solo R8
(las compilaciones de release, que es lo que hace F-Droid) la quita.

## Reproducibilidad

- Dos clones limpios del mismo commit, en directorios distintos, compilados con
  `./gradlew :composeApp:assembleFdroidRelease --no-build-cache` dieron el mismo
  APK sin firmar, byte a byte (mismo SHA-256). Misma máquina y mismo JDK
  (OpenJDK 17.0.21, Gradle 8.14.3, AGP 8.12.3), así que esto demuestra que la
  compilación no depende de la ruta ni de la hora, no que el buildserver de
  F-Droid vaya a coincidir.
- `META-INF/version-control-info.textproto` guarda la revisión de git. Compila
  desde la etiqueta con el árbol limpio, o el fichero será distinto.
- `assets/dexopt/baseline.prof(m)` fueron idénticos en esta prueba. Si alguna
  vez no lo son, la página de Reproducible Builds sugiere desactivar las tareas
  `ArtProfile` en la release.
- El sufijo de versión de la compilación debug sale de `git rev-parse`; las de
  release no lo usan.
- El bloque de metadatos de dependencias de AGP (cifrado para Google Play, y que
  señala el escáner de fdroidserver) se desactiva con `dependenciesInfo`.
- Si alguna vez se publica el APK de fdroid firmado por el desarrollador para
  que F-Droid lo verifique, fírmalo con apksigner 34 o anterior: apksigcopier no
  verifica los APK firmados con la 35 o posteriores.
- Las dependencias vienen solo de `google()`, `mavenCentral()` y
  `gradlePluginPortal()`.

## Ficha de la tienda

`fastlane/metadata/android/{en-US,es-ES}/`: título, descripción corta y larga,
`changelogs/<versionCode>.txt`, `images/icon.png` (512x512, renderizado desde
`icon.svg`, que vuelve a dibujar el icono adaptativo del lanzador) y cuatro
capturas de móvil. F-Droid los lee de la etiqueta que compila, así que el
changelog del siguiente versionCode tiene que añadirse antes de etiquetar.

Las capturas se hicieron en un emulador a partir de una copia inventada:
`python3 docs/fdroid/demo-backup.py en|es` y luego Más -> Restaurar una copia en
una instalación limpia del APK debug de fdroid.

## Qué falta

La v0.3.0 (código 3) está etiquetada con las variantes y `changelogs/3.txt`, y el
borrador ya lleva el hash completo de esa etiqueta (`8cd05d6`). Mientras tanto,
la app se sirve desde el repositorio propio de las apps de cloudless.club,
https://fdroid.cloudless.club/repo ([gnacho/cloudless-fdroid](https://github.com/gnacho/cloudless-fdroid)).

1. Abrir un merge request en https://gitlab.com/fdroid/fdroiddata con ese
   fichero como `metadata/club.cloudless.allo.yml`, siguiendo su CONTRIBUTING, y
   ejecutar allí `fdroid lint` / `fdroid build` si hay un fdroidserver local a
   mano.
