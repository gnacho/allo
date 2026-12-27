# Website

<p align="center">
  <a href="README.md">English</a> |
  <a href="README.es.md">Español</a>
</p>

Source of [allo.cloudless.club](https://allo.cloudless.club). Plain HTML, CSS and
JavaScript with no build step: the folder is served as it is.

- `index.html` holds the page in English, which is what search engines read.
- `i18n.js` has every text in English and Spanish under the same keys. `app.js`
  picks the language (`?lang=` in the URL, then the visitor's last choice, then
  the browser language, then English), applies it and draws the animated
  examples.
- `allo-promo-en.mp4` and `allo-promo.mp4` are the promo video in English and
  Spanish; `portada-en.jpg` and `portada.jpg` are their posters (a frame of each
  video). The English poster is also the image shown when the link is shared.
- Visits to this page are counted with GoatCounter and Umami. Neither sets a
  cookie, so the page needs no consent banner. The app itself has no analytics.

To try it locally:

```sh
python3 -m http.server -d web 8000
```

When a text changes, change it in both languages in `i18n.js` and keep the
English one in `index.html` in sync.

`i18n.js` and `app.js` are cached for a week, so bump their `?v=` in
`index.html` whenever either one changes.

The F-Droid repository the page points to, `fdroid.cloudless.club`, is shared
by all the cloudless.club apps and lives in
[gnacho/cloudless-fdroid](https://github.com/gnacho/cloudless-fdroid). Its QR
code here, `fdroid-qr.svg`, encodes its address and fingerprint.
