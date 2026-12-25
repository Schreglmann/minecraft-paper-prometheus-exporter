# Paper Metrics

Eigenständiges Plugin für Paper `26.4.1-81` (Java 25). Exportiert Prometheus-Text unter `http://127.0.0.1:9404/metrics`; per JVM-Option `-Dpaper.metrics.port=9404` ist der Port änderbar. Nur auf IPv4-Loopback gebunden. Für einen entfernten Prometheus ist vor einem späteren Rollout ein privater bzw. authentifizierter Zugriff einzurichten; den HTTP-Port nicht öffentlich weiterleiten.

## Messung

Paper-Snapshots werden alle 100 Ticks auf dem Server-Thread erfasst. JVM- und Prozesswerte werden ungefähr alle 15 Sekunden im Hintergrund erfasst; auch das Sortieren der Tick-Zeiten läuft dort. HTTP liefert ausschließlich das zuletzt fertig codierte Byte-Array. Snapshot-Zeitstempel erlauben die Erkennung veralteter Daten. Die Tick-Quantile sind Momentwerte aus Papers zuletzt gemessenen Ticks, kein kumulatives Histogramm. Chunks werden nur beobachtet: `paper_world_chunks_generated_total` zählt Loads, die Paper als neu meldet. Kein Chunk wird vom Plugin geladen; kein alter Bestand wird nachgezählt. World-Labels sind Resource Keys, z. B. `minecraft:overworld`.

### Spielerdaten

Der Export nutzt `player_uuid` als stabilen Schlüssel und `paper_player_info{name=…}` für bekannte Namen. Lebende Werte wie Ping/Health werden nur für Online-Spieler erzeugt. Offline-Gesamtstände kommen read-only aus `players/{stats,advancements,data}` am Save-Root, mit Fallback auf `stats`, `advancements`, `playerdata` für alte Dateien. Unveränderte Dateien werden nicht geöffnet; bei einem unvollständigen Write bleibt der letzte gültige Stand erhalten. Eine Aktualisierung vergleicht Dateimetadaten und liest bis zu acht neue oder geänderte Dateien je Art pro Runde (zehn Sekunden), bis zu 512 exportierte Profile. `paper_player_files_pending`/`paper_player_file_errors` zeigen Rückstand und Fehler; Zeitreihen für gespeicherte Werte enthalten ihren Datei-Zeitstempel. Während des Speicherns können gespeicherte und Live-Werte zeitweise auseinanderliegen. `-Dpaper.metrics.players.enabled=false` deaktiviert das Modul; `-Dpaper.metrics.players.details=minecraft:stone,minecraft:zombie` erlaubt gezielt höchstens 32 Typ-IDs für `paper_player_actions_by_type_total` (standardmäßig aus).

Spielzeit in Ticks, Distanz in Metern, Schaden als Health Points (Vanilla-Wert ÷ 10); `time_since_*` sind Gauges. `paper_player_advancements_complete` enthält wie beim bisherigen Dirien-Exporter auch Rezepte; `paper_player_advancements_without_recipes` nicht. Gespeichertes `XpTotal`, XP-Level und Fortschritt sind getrennt. Bestehende Grafana-Panels brauchen eine PromQL-/Label-Migration und einen Vergleich derselben Profile im Parallelbetrieb. Dieses Plugin ersetzt den alten Exporter noch nicht, und es ändert seine Zeitreihen nicht.

## Bauen und lokal prüfen

```sh
export JAVA_HOME=/pfad/zum/jdk-25
./gradlew --no-daemon clean build
python3 scripts/smoke.py --accept-eula --paper-jar /pfad/zu/paper-26.4.1-81.jar
```

`--accept-eula` nur angeben, wenn du der [Minecraft-EULA](https://www.minecraft.net/eula) zustimmst. Das Skript arbeitet in einem neuen Verzeichnis unter `TMPDIR` (bzw. dem System-Temp-Verzeichnis), prüft die Paper-JAR auf den exakten Build und startet ohne RCON/Query ausschließlich auf Loopback. GNU `timeout` begrenzt Java auf 150 Sekunden plus 10 Sekunden bis `SIGKILL`. `--mojang-jar` kann einen lokalen, unveränderten Mojang-Download bereitstellen. Testlogs stehen im vom Skript ausgegebenen Verzeichnis. Status und Fortsetzung: [STATUS.md](STATUS.md).
