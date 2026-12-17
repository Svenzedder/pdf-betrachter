# PDF-Betrachter

Schlanke Android-App, die ein PDF seitenweise anzeigt.

## Funktionen
- PDF öffnen über das Ordner-Symbol oben rechts oder per „Öffnen mit …“ / „Teilen“ aus anderen Apps
- Drei Knöpfe oben rechts (von oben nach unten) drehen die **gerade sichtbare Seite**:
  1. 90° im Uhrzeigersinn
  2. 180°
  3. 90° gegen den Uhrzeigersinn
- Seitenwechsel mit den Pfeilen unten oder durch Wischen nach links/rechts
- Das zuletzt geöffnete Dokument wird beim nächsten Start wieder geöffnet

Die Drehung betrifft nur die Anzeige, die PDF-Datei selbst wird nicht verändert.

## Bauen
- Android Studio: Projekt öffnen, „Run“.
- Kommandozeile: `./gradlew assembleRelease` → `app/build/outputs/apk/release/app-release.apk`
- GitHub: Jeder Push startet die Aktion „APK bauen“; die APK liegt danach unter *Actions → letzter Lauf → Artifacts*.

Voraussetzungen: JDK 17+, Android SDK 35. Mindest-Android-Version: 8.0 (API 26).
