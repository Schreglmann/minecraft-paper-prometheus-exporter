# Build- und Teststatus

## 1 · Gradle Wrapper und `/metrics`

- **Letzter erfolgreicher Build:** `./gradlew --no-daemon clean build` mit Gradle 9.5.0 und Temurin 25.0.5.1. Artefakt: `build/libs/paper-metrics-0.1.0.jar`.
- **Bestanden:** Auf dem offiziellen Paper `26.4.1-81` (`28342c2`) startet das Plugin; `GET /metrics` → 200 mit Prometheus-Text; Unterpfad → 404; POST → 405. Paper stoppt sauber, Minecraft- und HTTP-Port sind geschlossen. Ohne Plugin schlug dieselbe Startprüfung erwartungsgemäß fehl.
- **Offen:** Paper/JVM, Chunks, Spieler, BlueMap und DHSupport. Noch kein Last- oder Dashboard-Abgleich. Live-Server unverändert.
- **Nächster ausführbarer Befehl:** `bash scripts/lab.sh --accept-eula` (Build 81 erneut bauen und lokal prüfen).

## 2 · Paper, JVM und Chunks

- **Letzter erfolgreicher Build:** `bash scripts/lab.sh --accept-eula` (`./gradlew --no-daemon clean build`), Gradle 9.5.0 / Temurin 25.0.5.1.
- **Bestanden:** Paper `26.4.1-81`: HTTP-Regression, TPS/MSPT, positiver Heap und Prozess-CPU, neue Chunks via `forceload`, Speichern, Entladen und erneutes Laden ohne Anstieg des New-Chunk-Counters. Sauberes Ende, beide Ports geschlossen.
- **Offen:** Spieler und Integrationen; später Lasttest, Dashboard-Abgleich, optionale Detailmetriken (u. a. Entity-/Region-Dateibestand). Chunk-Counter zählen beobachtete Events ab Pluginstart, nicht den World-Bestand.
- **Nächster ausführbarer Befehl:** `bash scripts/lab.sh --accept-eula` (Paper/JVM und echte Chunk-Lifecycle-Regression).
