# Friday

**Ein freihändiger KI-Assistent für die Ray-Ban Meta Brille.** Sag "Hey Friday" und sprich einfach. Friday sieht durch die Brillenkamera, was du siehst, beantwortet Fragen, stellt Timer, ruft an, navigiert, spielt Musik und macht Fotos und Videos.

Friday läuft mit deinem eigenen, kostenlosen Google-Gemini-Schlüssel. Ein eigener Server ist freiwillig.

**[Einrichtung in 10 Minuten: Anleitung (Deutsch)](docs/ANLEITUNG.md)** · **[App herunterladen (APK)](https://github.com/severinwirz/friday/releases/latest/download/friday.apk)**

## Was Friday kann

| | Nur mit Gemini-Schlüssel | Mit eigenem Server |
|---|:---:|:---:|
| Gespräch per Stimme, "Hey Friday" als Weckwort | ✅ | ✅ |
| Sehen durch die Brille ("Was ist das?", "Lies das vor"), Live-Kamera | ✅ | ✅ |
| Fotos und Videos mit der Brille | ✅ | ✅ |
| Timer, Wecker, Navigation, Anrufe, Kalender, Spotify | ✅ | ✅ |
| Sich Dinge merken ("Merk dir, ich parke auf Ebene 3") | ✅ (auf dem Handy) | ✅ |
| Ernährungs- und Gewichtstagebuch, Gesprächsverlauf | | ✅ |
| Websuche für aktuelle Infos (News, Wetter, Resultate) | | ✅ |
| TV und Laptop steuern, Interview-Modus, Spiele-Hilfe | | ✅ |

## Was du brauchst

- Ray-Ban Meta Brille, in der Meta AI App mit dem Handy gekoppelt
- Ein Android-Handy mit Android 14 oder neuer
- Ein Google-Konto für den kostenlosen Gemini-Schlüssel

## Aufbau

- `android-app/`: die Android-App (Kotlin, Jetpack Compose). Spricht direkt mit Gemini Live oder über den Server.
- `brain/`: der optionale Server ("Brain", Python). Gedächtnis, Tools, Websuche, Geräte.
- `pc-companion/`: optionaler Laptop-Agent für den Server.
- `docs/SETUP.md`: Server-Einrichtung (Englisch).

Die App baut jeder Push auf `main` per GitHub Action (`.github/workflows/apk.yml`) als Release.

## Herkunft und Lizenz

Friday basiert auf [Ronie Go](https://github.com/raunakpatil/smart-glasses-ai-agent) von Raunak Patil (MIT) und ist auf Deutsch, Schweizerdeutsch und den Betrieb ohne Server angepasst. Das ursprüngliche README liegt unter [docs/RONIE-GO-README.md](docs/RONIE-GO-README.md).

MIT-Lizenz, siehe [LICENSE](LICENSE). Schriften unter der SIL Open Font License.

Nicht verbunden mit Meta Platforms, Ray-Ban oder Google und nicht von ihnen unterstützt. "Ray-Ban Meta" nennt nur die Brille, mit der Friday funktioniert.
