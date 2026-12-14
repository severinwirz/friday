# Friday einrichten

So richtest du Friday in etwa 10 Minuten auf deinem Handy ein. Du brauchst keinen Server, nur einen kostenlosen Schlüssel von Google Gemini.

## Was du brauchst

- Ray-Ban Meta Brille, in der **Meta AI App** mit deinem Handy gekoppelt
- Android-Handy mit **Android 14** oder neuer
- Ein **Google-Konto**

## 1. Gemini-Schlüssel holen (gratis)

1. Öffne [aistudio.google.com/apikey](https://aistudio.google.com/apikey) und melde dich mit deinem Google-Konto an.
2. Tippe auf **Create API key** (API-Schlüssel erstellen).
3. Kopiere den Schlüssel. Er beginnt mit `AIza…`.

Der Schlüssel ist wie ein Passwort: Gib ihn niemandem weiter. Die kostenlose Stufe reicht für den Alltag. Beachte: In der kostenlosen Stufe darf Google Eingaben zur Verbesserung seiner Dienste verwenden.

## 2. App installieren

1. Lade auf dem Handy die App herunter: [friday.apk](https://github.com/severinwirz/friday/releases/latest/download/friday.apk)
2. Öffne die Datei. Android fragt, ob dein Browser Apps installieren darf: **Zulassen**, dann **Installieren**.
3. Falls Google Play Protect warnt: **Trotzdem installieren**. Die App kommt nicht aus dem Play Store, der Quellcode ist hier offen einsehbar.

## 3. Entwicklermodus in der Meta AI App

Damit Friday die Brillenkamera nutzen darf:

1. Öffne die **Meta AI App** → **Einstellungen** → **Informationen zur App**.
2. Tippe **5-mal auf die Versionsnummer**, bis der Entwicklermodus an ist.

## 4. Friday einrichten

Öffne Friday. Die App führt dich durch die Einrichtung:

1. **Name:** Wie Friday dich nennen soll (freiwillig).
2. **Wie willst du Friday nutzen?** Wähle **Nur mit Gemini-Schlüssel**.
3. **Schlüssel:** Füge deinen Gemini-Schlüssel ein und tippe auf **Schlüssel prüfen und speichern**.
4. **Brille:** Tippe auf **Brille verbinden** und erlaube Friday in der Meta AI App.
5. Erlaube Mikrofon, Bluetooth und Benachrichtigungen, wenn Android fragt.

Beim ersten Start lädt Friday das Weckwort-Modell (ca. 40 MB) herunter. Am besten im WLAN.

## 5. Loslegen

Setz die Brille auf und sag **"Hey Friday"**. Ein kurzer Ton zeigt, dass Friday zuhört. Probier zum Beispiel:

- "Hey Friday, was sehe ich gerade?"
- "Hey Friday, stell einen Timer auf 10 Minuten."
- "Hey Friday, navigier nach Zürich HB."
- "Hey Friday, mach ein Foto." oder einfach **"Friday Foto"**
- "Hey Friday, merk dir, ich parke auf Ebene 3."
- "Friday Stopp" oder "Danke Friday" beendet das Gespräch.

Ohne Brille geht es auch: Tippe in der App auf den Sprechknopf und rede ins Handy.

## Gut zu wissen

- **Wo ist mein Schlüssel?** Nur auf deinem Handy, in Fridays privatem Speicher. Er wird nur an Google gesendet.
- **Anleitung in der App:** Unter **Geräte** → **Anleitung**. Dort kannst du auch den Gemini-Schlüssel ändern.
- **Was geht ohne Server nicht?** Ernährungstagebuch, Gesprächsverlauf, Websuche, TV und Laptop. Dafür kannst du einen eigenen Server einrichten (siehe unten).
- **Friday antwortet nicht:** Prüfe Internet und Schlüssel. Ist das Gratis-Kontingent für heute aufgebraucht, geht es am nächsten Tag wieder.
- **Die Kamera geht nicht:** Ist der Entwicklermodus in der Meta AI App an? Sonst in Friday unter **Geräte** → **Mit Meta AI neu verbinden**.

## Für Fortgeschrittene: eigener Server

Mit einem eigenen Server (gratis auf Oracle Cloud oder auf deinem Computer) bekommt Friday ein grösseres Gedächtnis, ein Ernährungstagebuch, Websuche und kann TV und Laptop steuern. Die Schritte stehen in [SETUP.md](SETUP.md) (Englisch). In der App wählst du dann **Mit eigenem Server** und koppelst ihn mit dem Pairing-Code.

## Selbst bauen

Die App lässt sich mit Android Studio aus dem Ordner `android-app/` bauen (`./gradlew assembleDebug`). Ohne das Google-Home-SDK in `android-app/libs/m2` baut sie automatisch ohne Google-Home-Steuerung.
