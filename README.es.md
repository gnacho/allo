# Allo

<p align="center">
  <a href="README.es.md">Español</a> |
  <a href="README.md">English</a>
</p>

CRM personal al estilo de Monica para Android (Kotlin Multiplatform, con versión
de escritorio para desarrollar). Funciona del todo sin conexión y se sincroniza
con OpenCloud:

- **Los contactos**, por CardDAV (Radicale detrás de OpenCloud).
- **El CRM** (actividades, notas, tareas, recordatorios, fechas importantes,
  relaciones, mascotas, regalos, deudas, eventos vitales, diario), mediante el
  módulo `prm` de [ocapps](https://github.com/gnacho/ocapps) o, en un servidor
  que no lo tenga, como ficheros por WebDAV normal y corriente.

Todas las funciones van en cualquier servidor, y todas van también sin servidor.

Web: [allo.cloudless.club](https://allo.cloudless.club) (código en [`web/`](web/)).
Una versión anterior lo escondía todo cuando faltaba el módulo (ni historial en
la ficha, ni recordatorios, ni mascotas), y eso era entenderlo al revés: la
libreta es la app, y el servidor es donde se guarda una copia.

Se conecta con un único código (QR o texto). La app web lo genera en
**Contactos → Ajustes → Conectar la app móvil**. El código sigue empezando por
`ocrm1:`: lo escribe el servidor, así que es un formato de intercambio y no un
nombre, y cambiarlo solo serviría para romper el emparejamiento con servidores
que ya funcionan.

<p align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="assets/screenshot-home-es-dark.png">
    <source media="(prefers-color-scheme: light)" srcset="assets/screenshot-home-es-light.png">
    <img alt="Pantalla Hoy: lo que viene esta semana y quién lleva tiempo sin noticias" src="assets/screenshot-home-es-light.png" width="240">
  </picture>
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="assets/screenshot-contact-es-dark.png">
    <source media="(prefers-color-scheme: light)" srcset="assets/screenshot-contact-es-light.png">
    <img alt="Ficha de Lucía Moreno: días sin hablar, ritmo mensual e historial" src="assets/screenshot-contact-es-light.png" width="240">
  </picture>
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="assets/screenshot-upcoming-es-dark.png">
    <source media="(prefers-color-scheme: light)" srcset="assets/screenshot-upcoming-es-light.png">
    <img alt="Qué viene: tareas y cumpleaños de esta semana" src="assets/screenshot-upcoming-es-light.png" width="240">
  </picture>
</p>
<p align="center"><sub>Hechas en un emulador a partir de una copia inventada. Siguen tu tema claro u oscuro.</sub></p>

## Instalación

Android 8 o posterior. Las tres vías instalan la misma app firmada con la misma
clave, así que puedes pasar de una a otra sin reinstalar ni perder nada.

- **Cliente de F-Droid** (F-Droid, Droid-ify, Neo Store...): añade el
  repositorio de las apps de cloudless.club
  `https://fdroid.cloudless.club/repo` con la huella
  `A48781F4D34B36BD22F64093BEFD5AA184047E42388758EFD7167FD224176F4A`,
  o abre [este enlace](fdroidrepos://fdroid.cloudless.club/repo?fingerprint=a48781f4d34b36bd22f64093befd5aa184047e42388758efd7167fd224176f4a)
  en el móvil. A partir de ahí las actualizaciones llegan con las del resto de
  tus apps. Allo todavía no está en el catálogo principal de F-Droid (#341): allí
  las apps nuevas esperan seis meses.
- **[Obtainium](https://obtainium.imranr.dev/)**: añade `https://github.com/gnacho/allo`.
- **APK**: descarga `allo-X.Y.Z.apk` de
  [la última release](https://github.com/gnacho/allo/releases/latest). Esta
  versión puede buscar por sí misma una release más nueva, cuando se lo pides.

## Módulos

| Módulo | Qué contiene |
| --- | --- |
| `shared/…/core` | Kotlin puro y sin dependencias. JSON, código de conexión, reglas de los recordatorios, vCard, XML de WebDAV, el feed de inicio y **el motor de sincronización**. Compilado y con tests. |
| `shared/…/data` | Adaptadores: SQLDelight (`Ocrm.sq`), Ktor (CardDAV + prm), Keystore para el secreto, y `Ocrm`, la única puerta de entrada para las pantallas. |
| `composeApp` | Pantallas en Compose Multiplatform (Android y escritorio), el worker de sincronización, el lector de QR (CameraX + ZXing, sin Play Services) y el bloqueo biométrico. |

## Sincronización

Todo cambio se escribe primero en local. Las pantallas nunca esperan a la red.

**Filas de la relación (prm).**
1. El móvil envía su cola de operaciones pendientes (`pending_op`), de la más antigua a la más reciente.
2. Después lee `GET changes?book=&since=` desde su cursor, página a página, y avanza el cursor en la misma transacción que las filas.

La cola se compacta a medida que se escribe:
- una edición de algo que aún no se ha enviado se funde con su creación;
- de dos ediciones se queda la última;
- crear algo y borrarlo antes de sincronizar no envía nada.

Reglas de conflicto:
- Una edición en cola en el móvil gana a una edición en el servidor.
- Un borrado en cola en el móvil gana a una edición en el servidor.
- Un borrado en el servidor gana a todo, y la pantalla lo avisa.
- Si el servidor rechaza una operación (4xx), se descarta y la pantalla lo avisa. Si era una edición, se vuelve a leer la libreta para que el móvil muestre lo que tiene el servidor.

En el servidor, un PUT sustituye la fila entera, así que una edición siempre envía la fila completa. Los campos que deriva el servidor se traducen: una tarea se envía con `completed`.

**Filas de la relación sin el módulo (ficheros).**

Un servidor sin el módulo `prm` sigue teniendo ficheros, así que las filas van en un fichero JSON cada una, dentro de una carpeta oculta en los propios ficheros de la cuenta:

```
.allo/<book>-<hash>/<contact UID>/<kind>-<id>.json
```

Una sincronización es un `PROPFIND Depth: 0` sobre la carpeta de la libreta. Los servidores de esta familia guardan un etag por colección y lo propagan hacia arriba, así que un etag sin cambios significa que no se ha movido nada por debajo, y una sincronización sin nada que hacer cuesta una sola petición; cuando ha cambiado, un `Depth: 1` dice qué carpetas de contactos se han movido y solo se abren esas. `sync-collection` sería lo obvio y no está disponible: contra una colección de ficheros, la respuesta medida fue `400`.

Conviene saber tres cosas:

- **La carpeta es una pista; el fichero es la verdad.** La libreta y el contacto de una fila se leen del JSON, nunca de la ruta. Los servidores pueden devolver el nombre de una carpeta escrito de otra forma, y lo hacen (una carpeta creada como `urn%3Auuid%3Aada` aparece como `urn:uuid:ada`), y un móvil que no reconociera su propia carpeta vería que le faltan filas en un listado que ha leído entero.
- **Primero se sube y luego se baja**, igual que con el módulo. Hay una consecuencia distinta: una edición en cola aquí, de una fila que otro móvil ha borrado, vuelve a crear la fila, porque un PUT a una ruta libre no falla. Con el módulo, en cambio, se pierde la edición. `If-Match` lo evitaría, a costa de convertir cada carrera normal entre dos móviles en un rechazo.
- **Una libreta se queda con el transporte con el que empezó.** Instalar el módulo más adelante no mueve nada: cada uno guarda sus filas en un sitio distinto, así que un módulo recién instalado está vacío, y volver a decidir leería ese vacío por encima de un historial que está en los ficheros de al lado. Una libreta solo se pasa de uno a otro a mano, en **Más → Sincronización y cuenta**, y nunca lo hace la app por su cuenta ([#89](https://github.com/gnacho/allo/issues/89)).

Cuál usa cada libreta se ve en **Más → Sincronización y cuenta**, como "Dónde se guarda".

**Contactos (CardDAV).**
- Toda escritura es condicional: `If-Match` con el ETag que vio el móvil la última vez, o `If-None-Match: *` para los contactos nuevos.
- Si el servidor cambió el contacto entretanto (412), el móvil se queda con la versión del servidor y guarda la suya al lado. La ficha del contacto ofrece "Usar la mía" o "Quedarme con la del servidor". Nada de lo escrito se pierde sin avisar.
- Los cambios que llegan usan `sync-collection` de RFC 6578. Si el servidor ya no acepta el token, la app vuelve a listar la libreta entera.

Los recordatorios usan las reglas del servidor, portadas línea a línea desde `recur.go`, así que siguen siendo correctos sin conexión. `RecurParityTest` comprueba 1200 casos generados por el propio código Go.

## Seguridad

- El token es un *app token* de OpenCloud: con etiqueta, caduca a los 90 días y se puede revocar desde la web.
- En el móvil se cifra con una clave AES-GCM guardada en el Android Keystore. Queda fuera de las copias de seguridad, y la base de datos también.
- La app rechaza servidores `http://` salvo en las compilaciones de depuración, y nunca sigue redirecciones, así que la cabecera `Authorization` nunca se reenvía a otro host.
- Un enlace `ocrm1:` solo conecta si la app aún no está conectada; un enlace no puede cambiar la cuenta.
- Bloqueo opcional con huella o PIN. El texto compartido hacia la app espera detrás de él: lo compartido llega a la misma actividad que todo lo demás, así que hay un único bloqueo y no uno por cada puerta de entrada.
- `READ_CONTACTS` solo se pide al iniciar el importador, nunca al instalar, y la app sigue funcionando sin él. Lee la agenda del móvil y nunca escribe en ella; no se envía nada a ningún sitio al que no se enviaran ya los contactos de la libreta.
- `READ_PHONE_STATE` y `READ_CALL_LOG` solo se piden al activar "Avisarme de quién llama", nunca al instalar, y el receptor no hace absolutamente nada mientras está desactivado. Nada de una llamada sale del móvil salvo que pulses para anotarla, y no se anota nada de un número que no esté ya en la ficha de alguien, así que nunca se apunta el número de un desconocido. El segundo permiso no sirve para escarbar en el registro: desde Android 9 es el que da acceso al número en el aviso de llamada entrante, y solo se lee la fila más reciente.
- "Desconectar" borra el token y la copia local. La pantalla te recuerda que revoques también el token en la web.

## Exportar

"Exportar todo", en "Más", escribe todo lo que guarda la app en un único fichero Markdown, que se guarda donde apunte el selector del sistema: tu propia carpeta de copias, una tarjeta SD, una carpeta en la nube.

El formato es sencillo a propósito, porque una exportación que nadie puede leer sin esta versión exacta de esta app no resuelve el problema para el que existe:

- Un encabezado `##` por persona, por orden de nombre, con sus teléfonos, correos y organización como líneas `- Etiqueta: valor`, y la nota de la propia ficha bajo "Sobre esta persona".
- Bajo cada persona, un encabezado `###` por tipo (interacciones, notas, tareas, recordatorios, fechas, eventos vitales, entradas del diario, relaciones, regalos, deudas, mascotas) y un encabezado `####` por fila, de la más reciente a la más antigua, con la forma `YYYY-MM-DD · título`.
- Los campos cortos son líneas `- Etiqueta: valor` bajo la fila; el texto largo de una nota, una interacción o una entrada del diario va después en párrafos, **tal y como se escribió**. Solo los encabezados se aplanan a una línea, porque un encabezado con un salto de línea dentro deja de ser un encabezado.
- Las fechas son siempre `YYYY-MM-DD`, para que 03/04 no pueda leerse de dos maneras, y un cumpleaños sin año se escribe como `MM-DD` en vez de inventárselo.
- Las filas cuyo contacto ya no está en este móvil se escriben bajo "Sin persona" en lugar de quedarse fuera. Una exportación que se deja filas sin avisar es peor que no tener exportación, porque nadie va a dudar de ella.

Encabezados y no listas de viñetas, porque una nota con dos párrafos corta la lista y, sin avisar, cambia de padre todo lo que viene detrás.

## Copia de seguridad y restauración

La exportación de arriba es para leer. "Hacer una copia" escribe la otra clase: un fichero JSON que esta app puede volver a cargar, y la fila de debajo, "Restaurar una copia", es la que lo carga. Dos ficheros en vez de uno que haga las dos cosas, porque un formato que tiene que poder leerse dentro de diez años no puede cargar también con etags y una cola de subidas pendientes sin volverse ilegible.

Donde más importa es en la configuración que esta app permite y la mayoría de sus rivales no: sin cuenta, sin servidor, nada sincronizado en ningún sitio. Ahí el móvil tiene la única copia de tu propio registro de tus propias relaciones.

Qué entra: todas las libretas que tiene el móvil (no solo la que está en pantalla), todas las entradas y la contabilidad de la sincronización: `href`, `etag`, `remote_id`, las marcas de cambios sin subir y las subidas aún no enviadas. Esto último es lo que merece explicación: un móvil con una edición que todavía no ha subido es parte de lo que era ese móvil, y una restauración sin la identidad en el servidor volvería a subir todo lo que el servidor ya tiene.

Qué no entra: el app token. Vive en el Keystore, se puede revocar desde la web y pertenece a un móvil, no a una copia. Un móvil restaurado se vuelve a emparejar, una vez.

Restaurar tiene una regla por encima de las demás: **solo puede devolver cosas, nunca quitarlas.**

- Las entradas se emparejan por su id local, y gana la versión más reciente, así que restaurar dos veces el mismo fichero no cambia nada la segunda vez.
- Las fichas se emparejan por su href, y la que ya está aquí se deja exactamente como está: la libreta de contactos es la copia viva y se sincroniza por su cuenta, así que la copia de seguridad es más antigua por definición.
- Nunca se borra nada, tampoco las entradas que están aquí y no en el fichero. Una copia del mes pasado restaurada en un móvil que se ha seguido usando no puede borrar las semanas de en medio.
- Una entrada cuya persona no está en ninguna ficha se restaura y se cuenta, no se descarta, y aparece entre las entradas sin persona. Una fila que se descarta al restaurar se pierde dos veces.
- Los borrados en cola no se vuelven a poner en cola, porque la fila que borrarían puede estar viva en este móvil.
- Una subida se pone en cola una sola vez: no si la misma ya está esperando, y no para crear una fila que el servidor ya tiene. Si no, restaurar dos veces el mismo fichero subiría dos veces la misma entrada, y eso es un duplicado en el servidor, no una restauración.

Después dice lo que ha hecho: personas y entradas añadidas, cuántas ya estaban aquí y cuántas no son de nadie en este móvil. Una restauración que dice "hecho" y nada más es una restauración que nadie puede comprobar.

El formato, para que no sea solo esta versión la que pueda leerlo:

```json
{"allo": 1, "exported_at": 1766200000,
 "contacts": [{"href": "...", "book": "...", "etag": "...", "vcard": "BEGIN:VCARD...", "dirty": false, "new": false, "deleted": false, "conflict": null}],
 "items": [{"local_id": "...", "remote_id": "7", "kind": "activity", "book": "...", "contact": "uid", "updated_at": 1766200000, "data": {}}],
 "pending": [{"op": "create", "local_id": "...", "kind": "note", "book": "...", "contact": "uid", "input": {}}]}
```

`data` es el propio JSON del servidor para esa fila, campos desconocidos incluidos. Una fila cuyo `kind` no existe en esta versión, o una ficha sin `vcard`, se descarta en vez de hacer fallar todo el fichero: una copia la lee la versión que esté instalada el día que se perdió el móvil. Un fichero sin la marca `allo` se rechaza directamente, para que un toque equivocado en el selector no pueda restaurar algo que no es una copia.

## Mantener el contacto

A cada persona se le puede dar un ritmo (semanal, mensual, cada tres meses, una vez al año) y la pantalla de inicio lista a quienes llevan callados más tiempo que el suyo. Nadie le debe a su hermana y a un proveedor el mismo silencio, así que no hay un número único para todo el mundo.

**No viene nada puesto por defecto, y ahí está la gracia.** La lista solo se llena con gente que se ha puesto ahí a propósito: casi toda la agenda es el fontanero, y una lista que persigue a todo el mundo es una lista que se deja de leer, que es justo lo que acaba con las apps de este tipo.

Solo cuentan como contacto las interacciones. Una nota es algo que se apunta sobre alguien, no una conversación que haya ocurrido: archivar un enlace que te han mandado no puede poner el contador a cero.

Alguien con ritmo y sin nada registrado aparece como que no tiene nada registrado, en vez de saltárselo, porque poner un ritmo y ver que no pasa nada parecería un fallo, y en vez de "hace 0 días", porque la app no sabe cuándo se habló con esa persona por última vez, y un número inventado es justo lo que hace que una lista así deje de ser creíble.

Además de listarse, se dibuja. El anillo alrededor del avatar de alguien es lo que le queda de su ritmo: se vacía con los días, y se pone naranja y completo el día en que la pantalla de inicio empieza a listar a esa persona, que `RhythmTest` exige que sea el mismo día. Discontinuo quiere decir un ritmo sin nada registrado, y sin anillo quiere decir sin ritmo.

El ritmo se guarda en la vCard como `X-ALLO-CADENCE`, así que no necesita servidor: una ficha en una libreta solo local lo lleva exactamente igual que una sincronizada. Los clientes que no conocen el campo lo conservan igualmente: esta app y la app web de contactos vuelven a escribir las propiedades que no entienden.

### La lista semanal para ponerse al día

El ritmo no serviría de nada si solo se viera abriendo la app: está pensado para la semana en que no vence nada y la app ni se abre. Así que una vez a la semana, el día que elijas, una notificación dice cuánta gente lleva callada más tiempo que su ritmo, y la lista.

**Una a la semana, no una al día, y en eso consiste todo el diseño.** Un recordatorio vence una vez y luego se atiende. Alguien que se ha pasado de su ritmo sigue pasado mañana, y al día siguiente, hasta que se registra una conversación, así que avisarlo como se avisan los recordatorios sería la misma notificación cada mañana sobre la misma persona. Así es como se desactivan las notificaciones para siempre, y desactivarlas se llevaría también los recordatorios.

De ahí salen tres reglas:

- El día elegido, una vez, sin botones de acción. No hay nada que marcar: lo único que saca a alguien de la lista es haber hablado con esa persona, así que un botón solo podría mentir sobre lo que hace.
- Nunca a menos de cuatro días de la anterior, diga lo que diga el día elegido. Si no, cambiar el día de domingo a lunes mandaría un segundo resumen a la mañana siguiente.
- Pero si pasa una semana entera sin ninguna (el móvil estaba apagado, la app no se ejecutaba), se manda igualmente. Un resumen semanal que se salta semanas sin avisar es peor que uno que llega tarde.

No se manda nada la semana en que todo el mundo está al día. Un "todo al día" semanal es una notificación con la que no se puede hacer nada, y es así como las útiles dejan de leerse.

### En la pantalla de inicio

Un widget, **Hoy**, pone la pantalla de inicio de la app en la del móvil: lo que viene esta semana (recordatorios, fechas, cumpleaños, tareas) y quién lleva callado más tiempo que su ritmo. Es la misma lista que muestra la app, calculada por el mismo código, así que las dos no pueden discrepar; cuando no cabe todo, las filas se reparten para que una semana cargada no deje fuera a todas las personas, y una última línea dice cuántas más hay en la app.

Es de solo lectura, por la misma razón por la que el resumen no tiene botones, y al tocarlo se abre la app. Se vuelve a dibujar tras cada cambio, tras una sincronización que haya traído algo, y una vez al día pasada la medianoche, cuando "mañana" se convierte en "hoy".

**Mientras la app está bloqueada, el widget dice eso y nada más**: ni nombres ni un recuento. Un widget lo puede ver cualquiera que tenga el móvil en la mano, muchas veces sin desbloquearlo, y "tres personas a las que no has llamado" ya es algo sobre la vida de alguien.

## Compartir hacia la app

Cualquier cosa que comparta texto plano (un navegador, una app de mensajería, una app de notas) ofrece Allo como destino. El texto llega a una pantalla que pregunta de quién se trata, con un buscador sobre la libreta y las personas abiertas más recientemente arriba, y el formulario que abre es el de siempre, así que el texto se puede editar antes de guardarlo.

Se archiva como **nota** por defecto y no como interacción, y es una decisión, no un descuido. Una interacción dice "estuvimos en contacto en esta fecha", y eso es lo que cuentan las funciones de recuerdo: las cifras de tiempo sin contacto están para responder "lleváis cinco meses sin hablar". Archivar como interacción un enlace que alguien te ha mandado se inventa un contacto que no ha ocurrido. La interacción queda a un toque para cuando lo compartido sí es el registro de una conversación.

Si la app que comparte manda un asunto, se usa como título, y se quita del cuerpo cuando venía repetido, que es lo que suele pasar con una página compartida desde un navegador. Lo compartido sin asunto se convierte en una nota sin título, que se muestra por su primera línea, salvo como interacción, que guarda el título en un campo aparte y por eso le cede la primera línea.

Las imágenes quedan fuera: todavía no hay dónde guardar un adjunto.

## En los contactos del propio móvil

Desactivado hasta que se pide, en Sincronización y cuenta: **Que esta gente salga en los contactos del móvil**. Con esto activado, las personas de la app se escriben en la agenda bajo una cuenta de Allo, así que aparecen en la app de Contactos, en el marcador y en cualquier otra cosa que lea los contactos, que es donde de verdad se busca a alguien.

En un solo sentido. Nada de lo que se escriba en la app de Contactos vuelve aquí. Un espejo que escribiera en los dos sentidos necesita una regla para cuando los dos lados han cambiado desde la última sincronización, y una regla equivocada ahí la ve cualquier app del móvil; el importador de "Más" sigue siendo la forma de traer gente, una vez y cuando se pide.

Conviene saber tres cosas de cómo se comporta:

- **Las filas pertenecen a una cuenta, y desactivar el espejo quita la cuenta.** El sistema se lleva sus contactos con ella, así que deshacer el espejo no depende de que el código de esta app funcione bien: pasa aunque la app se haya desinstalado entretanto.
- **No se reescribe nada salvo que la agenda fuera a mostrar algo distinto.** Cada ficha lleva una huella de las partes que llegan a la agenda, así que una nota nueva, un recordatorio o un ritmo no tocan el contacto. Reescribir no es gratis: cambia la marca de última modificación del contacto, que le dice a todas las demás apps que alguien ha cambiado cuando no ha sido así.
- **La gente que se borra en la app también sale de la agenda.** Un espejo que solo añade es lo que acaba llenando el marcador de gente borrada hace meses.

Todo lo que se escribe va identificado por el UID de la ficha, así que cambiar el nombre de alguien es un cambio de nombre y no una persona nueva más un huérfano.

## Dos fichas para una misma persona

En Más, **Buscar duplicados** lista pares de fichas de la libreta abierta que comparten un teléfono o un correo (un número escrito de dos formas cuenta como uno). Nunca solo por el nombre: que dos personas se llamen igual es normal. No se fusiona nada solo. Al tocar un par, pregunta qué ficha se queda y dice qué gana, cuántas entradas pasan a ella y que la otra ficha se borrará.

La fusión es un único paso. La ficha que se queda recibe todos los números, correos, direcciones, webs y campos desconocidos de la otra, conservando su propio nombre, cumpleaños y ritmo cuando los tiene, y las dos notas cuando son distintas. Todas las entradas sobre la otra ficha pasan a ella, se reescriben las personas mencionadas en actividades, eventos vitales y entradas del diario, y se quita una relación entre las dos. Lo que llega al servidor es sincronización normal: una ficha editada, una ficha borrada y, por cada entrada movida, un borrado de la antigua y una creación de la nueva, así que tanto el módulo como los ficheros por WebDAV lo reciben como reciben cualquier otra cosa.

Tres límites, a propósito:

- **Una sola libreta.** Dos fichas en dos libretas son, además de una fusión, un traslado entre libretas, y eso no se ofrece.
- **No por encima de cambios pendientes.** Si la ficha que se va, o una entrada sobre ella, tiene un cambio que aún espera a enviarse o que el servidor ha rechazado, o si alguna de las dos fichas se cambió en dos sitios, la fusión se rechaza hasta que eso se sincronice o se decida.
- **No se puede deshacer.** Una entrada movida es una entrada nueva, así que un aplazamiento que tuviera antes de la fusión no la sigue.

## Requisitos en el servidor

- opencloud-contacts con el parche del enlace móvil (es el que genera el código). Es el único requisito: es lo que escribe el código de emparejamiento.
- Nada más. Con ocapps y su parche del registro de cambios (`006_changes.sql`, `GET changes`) las filas van en el módulo; sin él van en ficheros por WebDAV, y todas las funciones van de las dos maneras.
- Sin cuenta ninguna, todo funciona y se queda en el móvil.

## Compilar

Hace falta JDK 17 y el Android SDK con la plataforma `android-36`. Indica a
Gradle dónde está el SDK con un fichero `local.properties`
(`sdk.dir=/path/to/Android/Sdk`).

```sh
./gradlew :composeApp:assembleGithubDebug     # APK
./gradlew :composeApp:assembleGithubRelease   # APK minificado, el que se adjunta a las GitHub Releases
./gradlew :composeApp:assembleFdroidRelease   # APK minificado sin el actualizador, lo que compila F-Droid
./gradlew :composeApp:run                     # ventana de escritorio, para trabajar en las pantallas
./gradlew :shared:desktopTest                 # tests del núcleo
```

Las compilaciones de depuración aceptan `http://` para probar contra un servidor local.

La app de Android tiene dos variantes (*flavours*) que se diferencian en una
sola cosa. `github` puede buscar en GitHub una release más nueva e instalarla;
`fdroid` no puede, y no tiene ni el permiso `REQUEST_INSTALL_PACKAGES` ni el
código, porque la actualiza un cliente de F-Droid. La release `fdroid`, firmada
con la misma clave que la de GitHub, es la que sirve el repositorio propio; se
publica desde [gnacho/cloudless-fdroid](https://github.com/gnacho/cloudless-fdroid),
el repositorio de todas las apps de cloudless.club. El APK de release es
`composeApp/build/outputs/apk/github/release/composeApp-github-release.apk`;
antes de las variantes era `composeApp/build/outputs/apk/release/composeApp-release.apk`,
y el fichero todavía se puede subir con ese nombre. Las notas de F-Droid están
en [docs/fdroid](docs/fdroid/README.es.md).

Sin Gradle, el núcleo se prueba solo con el compilador de Kotlin y JUnit 4:

```sh
KOTLINC_HOME=… JUNIT_JAR=… HAMCREST_JAR=… tools/test-core-standalone.sh
```

### Cambiar la base de datos

Un cambio de esquema es el único cambio que no se detecta probando lo que se
acaba de compilar: una instalación nueva siempre va bien, y solo se rompen los
móviles que ya tienen la app. Por eso el esquema vive en dos sitios que la
compilación mantiene de acuerdo.

1. Edita las sentencias `CREATE` de `shared/src/commonMain/sqldelight/club/cloudless/allo/db/Ocrm.sq`.
   Es lo que recibe una instalación nueva, y de ahí salen los tipos generados.
2. Añade el siguiente fichero numerado en `shared/src/commonMain/sqldelight/migrations/`
   (`1.sqm`, `2.sqm`, …) con el `ALTER`/`CREATE` que lleva una base de datos
   existente al mismo punto. Nunca edites una migración ya publicada: ya se ha
   ejecutado en los móviles de otra gente, y solo una nueva les llega.
3. Congela el esquema nuevo: `./gradlew :shared:generateCommonMainOcrmDatabaseSchema`,
   que escribe `shared/src/commonMain/sqldelight/databases/<version>.db`.

`./gradlew :shared:verifySqlDelightMigration` falla si los pasos 1 y 2 no
coinciden, y se ejecuta como parte de `check` y en la CI. `MigrationTest` parte
del `.db` congelado más antiguo, lo migra hasta arriba y vuelve a leer una fila,
que es lo que detecta que alguien ha editado a posteriori una migración ya
publicada.

## Estado

- **Compila:** el núcleo, `data/`, la app de Android (depuración y release
  minificada) y el objetivo de escritorio. Tests del núcleo: 34 en verde,
  incluida la paridad con el servidor.
- **Aún no se ha probado en un dispositivo.** Compilar no es lo mismo que
  funcionar: nada de esto se ha ejercitado contra un servidor OpenCloud real
  desde un móvil.

## Licencia

[AGPL-3.0-or-later](LICENSE).

Las pantallas y la web usan la tipografía [Onest](https://github.com/googlefonts/onest),
bajo la [SIL Open Font License](licenses/Onest-OFL.txt).
