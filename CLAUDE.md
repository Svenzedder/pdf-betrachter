# PDF-Betrachter – Projektkontext für Claude

Sprache: Deutsch, knapp und präzise.

## Arbeitsweise
- Anweisungen des Auftraggebers zunächst sammeln und erst umsetzen, wenn er dazu auffordert.
- **Design-Vorschau zuerst:** Ganz am Anfang und bei jeder Design-Änderung zunächst eine Vorschau der
  Oberfläche als Artefakt liefern (Beispieldaten, gleiche Kacheln, Farben und Layout wie geplant),
  bevor die Änderungen im Code umgesetzt werden. Die Vorschau bei Änderungen aktualisieren, damit sichtbar ist,
  ob sie eingeflossen sind.
- Versionsnummer (`versionName`/`versionCode` in `app/build.gradle.kts`) nur erhöhen, wenn Änderungen wirklich
  umgesetzt werden – nicht schon beim Erfassen neuer oder geänderter Funktionen.
- Nach jedem Build die fertige APK direkt im Chat bereitstellen; zusätzlich baut die GitHub-Aktion „APK bauen“ bei jedem Push.

## Design-Vorgaben
- Version immer zentriert, mindestens in der letzten Zeile der Einstellungen.
- Einstellungen: Symbol immer Zahnrad. Die Kacheln in den Einstellungen sind
  - per Gedrückthalten und Ziehen verschiebbar,
  - ein- und ausklappbar (Symbol: Dreieck), Standard eingeklappt,
  - gemeinsam ein-/ausklappbar („Alle ein-/ausklappen“).
- Wenn eine Auswahl benötigt wird, die Knöpfe „Speichern“ und „Verwerfen“ beschriften.
- Farben: Primär `#1F3A68`, Hintergrund `#E7E9EE`, Weiß für Leisten und Knöpfe. Symbole als schlichte Linien-Vektoren.

## Technik
- Android, Kotlin, ohne AndroidX-Oberflächenbibliotheken (Framework-`Activity`), minSdk 26, targetSdk 35.
- PDF-Darstellung über PDFium (`io.legere:pdfiumandroid`), damit auch passwortgeschützte PDFs gehen.
  PDFium braucht zur Laufzeit `kotlinx-coroutines-android` (wird nicht mitgeliefert) und Kotlin ≥ 2.2.
- Build: `./gradlew assembleRelease` (Release mit Debug-Schlüssel signiert). Vor Abgabe `./gradlew lintRelease` ohne Fehler.
- Android 15 ist randlos: Kopf- und Fußzeile über Window-Insets freihalten.

## Funktionen (Stand 1.4.0)
PDF öffnen (Ordner-Symbol, „Öffnen mit“, Teilen), drei verschiebbare Dreh-Knöpfe (90° rechts, 180°, 90° links) je Seite,
Zoom per Geste und zwei belegbare Zoom-Knöpfe (10–800 %, zuletzt gewählter Zoom bleibt), Seitenanzeige passt sich der Breite an,
Löschen, Verschieben, Drucken (mit Drehungen), Favoriten und zuletzt genutzte Ordner, Passwortabfrage.
Übergebene Dateien mit bekanntem Speicherort werden über den Pfad gelöscht/verschoben (Recht „Zugriff auf alle Dateien“);
Cloud-Dateien/Anhänge: Löschen ausgegraut, Verschieben legt eine Kopie ab.
Einstellungen (Zahnrad) mit Kacheln Zoom, Dreh-Knöpfe, Ordner, Dateizugriff; Version zentriert in der letzten Zeile.

## Offen (nächste Version)
- (nichts)
