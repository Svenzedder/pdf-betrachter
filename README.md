# PDF-Betrachter

Schlanke Android-App, die ein PDF seitenweise anzeigt.

## Funktionen
- PDF öffnen über das Ordner-Symbol oben rechts oder per „Öffnen mit …“ / „Teilen“ aus anderen Apps
- Drei Knöpfe oben rechts (von oben nach unten) drehen die **gerade sichtbare Seite**:
  1. 90° im Uhrzeigersinn
  2. 180°
  3. 90° gegen den Uhrzeigersinn
- Seitenwechsel mit den Pfeilen unten oder durch Wischen nach links/rechts
- Zoom per Zwei-Finger-Geste; unten links zwei Zoom-Knöpfe (Standard 50 % und 100 %, lange drücken = Wert ändern). 100 % = Seite füllt die Bildschirmbreite. Der zuletzt eingestellte Zoom bleibt gespeichert.
- Unten rechts: Drucken (mit den eingestellten Drehungen)
- Passwortgeschützte PDFs: Die App fragt nach dem Passwort.
- Dreh-Knöpfe per langem Druck frei verschiebbar; die Position bleibt gespeichert
- Langer Druck auf einen Zoom-Knopf: aktuelle Zoomstufe als Vorschlag, Eingabefeld und Schiebeleiste (10–800 %)
- Unten rechts: Löschen (mit Sicherheitsabfrage), Verschieben in einen anderen Ordner, Drucken
- Stern-Knopf oben: Favoriten und zuletzt genutzte Ordner (bis zu 10; jeder Favorit verringert die Zahl der letzten Ordner um 1, mindestens 3). Langer Druck setzt bzw. entfernt einen Favoriten.
- Per „Öffnen mit“ übergebene Dateien: Ist der Speicherort bekannt, löscht/verschiebt die App sie direkt (Recht „Zugriff auf alle Dateien“, wird beim ersten Mal abgefragt). Cloud-Dateien und Anhänge: Löschen ausgegraut, Verschieben legt eine Kopie ab.
- Das zuletzt geöffnete Dokument wird beim nächsten Start wieder geöffnet

Die Drehung betrifft nur Anzeige und Druck, die PDF-Datei selbst wird nicht verändert.

## Bauen
- Android Studio: Projekt öffnen, „Run“.
- Kommandozeile: `./gradlew assembleRelease` → `app/build/outputs/apk/release/app-release.apk`
- GitHub: Jeder Push startet die Aktion „APK bauen“; die APK liegt danach unter *Actions → letzter Lauf → Artifacts*.

Voraussetzungen: JDK 17+, Android SDK 35. Mindest-Android-Version: 8.0 (API 26).
