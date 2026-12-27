# Web

<p align="center">
  <a href="README.es.md">Español</a> |
  <a href="README.md">English</a>
</p>

Código de [allo.cloudless.club](https://allo.cloudless.club). HTML, CSS y
JavaScript sin más, sin paso de compilación: la carpeta se sirve tal cual.

- `index.html` contiene la página en inglés, que es lo que leen los buscadores.
- `i18n.js` tiene todos los textos en inglés y en español bajo las mismas
  claves. `app.js` elige el idioma (`?lang=` en la URL, luego la última elección
  del visitante, luego el idioma del navegador y, si no, inglés), lo aplica y
  dibuja los ejemplos animados.
- `allo-promo-en.mp4` y `allo-promo.mp4` son el vídeo promocional en inglés y en
  español; `portada-en.jpg` y `portada.jpg` son sus carteles (un fotograma de
  cada vídeo). El cartel inglés es también la imagen que se ve al compartir el
  enlace.
- Las visitas a esta página se cuentan con GoatCounter y con Umami. Ninguno de
  los dos pone cookies, así que la página no necesita banner de consentimiento.
  La app en sí no tiene analítica.

Para probarla en local:

```sh
python3 -m http.server -d web 8000
```

Cuando cambie un texto, cámbialo en los dos idiomas en `i18n.js` y mantén al
día el inglés de `index.html`.

`i18n.js` y `app.js` se cachean una semana, así que sube su `?v=` en
`index.html` cada vez que cambie cualquiera de los dos.

El repositorio de F-Droid al que apunta la página, `fdroid.cloudless.club`, lo
comparten todas las apps de cloudless.club y vive en
[gnacho/cloudless-fdroid](https://github.com/gnacho/cloudless-fdroid). Su
código QR de aquí, `fdroid-qr.svg`, codifica su dirección y su huella.
