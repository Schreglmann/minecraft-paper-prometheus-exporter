# Paper Metrics

Eigenständiges Plugin für Paper `26.4.1-81` (Java 25). Exportiert Prometheus-Text unter `http://127.0.0.1:9404/metrics`; per JVM-Option `-Dpaper.metrics.port=9404` ist der Port änderbar. Nur auf IPv4-Loopback gebunden. Für einen entfernten Prometheus ist vor einem späteren Rollout ein privater bzw. authentifizierter Zugriff einzurichten; den HTTP-Port nicht öffentlich weiterleiten.

## Messung

Paper-Snapshots werden alle 100 Ticks auf dem Server-Thread erfasst. JVM- und Prozesswerte werden ungefähr alle 15 Sekunden im Hintergrund erfasst; auch das Sortieren der Tick-Zeiten läuft dort. HTTP liefert ausschließlich das zuletzt fertig codierte Byte-Array. Snapshot-Zeitstempel erlauben die Erkennung veralteter Daten. Die Tick-Quantile sind Momentwerte aus Papers zuletzt gemessenen Ticks, kein kumulatives Histogramm. Chunks werden nur beobachtet: `paper_world_chunks_generated_total` zählt Loads, die Paper als neu meldet. Kein Chunk wird vom Plugin geladen; kein alter Bestand wird nachgezählt. World-Labels sind Resource Keys, z. B. `minecraft:overworld`.

### Spielerdaten

Der Export nutzt `player_uuid` als stabilen Schlüssel und `paper_player_info{name=…}` für bekannte Namen. Lebende Werte wie Ping/Health werden nur für Online-Spieler erzeugt. Offline-Gesamtstände kommen read-only aus `players/{stats,advancements,data}` am Save-Root, mit Fallback auf `stats`, `advancements`, `playerdata` für alte Dateien. Unveränderte Dateien werden nicht geöffnet; bei einem unvollständigen Write bleibt der letzte gültige Stand erhalten. Eine Aktualisierung vergleicht Dateimetadaten und liest bis zu acht neue oder geänderte Dateien je Art pro Runde (zehn Sekunden), bis zu 512 exportierte Profile. `paper_player_files_pending`/`paper_player_file_errors` zeigen Rückstand und Fehler; Zeitreihen für gespeicherte Werte enthalten ihren Datei-Zeitstempel. Während des Speicherns können gespeicherte und Live-Werte zeitweise auseinanderliegen. `-Dpaper.metrics.players.enabled=false` deaktiviert das Modul; `-Dpaper.metrics.players.details=minecraft:stone,minecraft:zombie` erlaubt gezielt höchstens 32 Typ-IDs für `paper_player_actions_by_type_total` (standardmäßig aus).

Spielzeit in Ticks, Distanz in Metern, Schaden als Health Points (Vanilla-Wert ÷ 10); `time_since_*` sind Gauges. `paper_player_advancements_complete` enthält wie beim bisherigen Dirien-Exporter auch Rezepte; `paper_player_advancements_without_recipes` nicht. Gespeichertes `XpTotal`, XP-Level und Fortschritt sind getrennt. Bestehende Grafana-Panels brauchen eine PromQL-/Label-Migration und einen Vergleich derselben Profile im Parallelbetrieb. Dieses Plugin ersetzt den alten Exporter noch nicht, und es ändert seine Zeitreihen nicht.

### BlueMap und DHSupport

- **BlueMap** (`5.31` getestet): Queue, gestarteter/gestoppter Renderer, Render-Threads und geladene Maps. Der Status „gestartet“ bedeutet nicht, dass alle Threads beschäftigt sind. Deaktivieren: `-Dpaper.metrics.bluemap.enabled=false`.
- **DHSupport** (`0.16.0-SNAPSHOT`, exakter CI-Build im Labor): experimentell, standardmäßig aus. Aktivieren: `-Dpaper.metrics.dhsupport.enabled=true`. Exportiert die Anzahl erkannter DH-Clients, den Pause-/Pre-gen-Status sowie geplante und gemeldete LODs je World. LODs sind keine Minecraft-Chunks. Fortschritt und der mittlere LOD-Durchsatz für den Job werden nur bei konsistenten Upstream-Daten publiziert. Der getestete Snapshot meldete nach einem kleinen Job 17 von 16 LODs; das Plugin lässt den Rohwert sichtbar, setzt `paper_dhsupport_pregen_progress_valid` auf `0` und gibt dafür keinen Prozent- oder Durchsatzwert aus. Keine Logauswertung und kein Schreiben oder Lesen der LOD-Datenbank durch PaperMetrics. Nicht als stabilen Adapter für andere DHSupport-Snapshots behandeln.
- `paper_metrics_integration_available` unterscheidet „keine Daten“ von einer echten Null. `paper_metrics_integration_configured`, `paper_metrics_integration_plugin_enabled`, `paper_metrics_integration_plugin_info` und `paper_metrics_integration_failures_total` erklären, wo es hängt.

## Bauen und lokal prüfen

```sh
export JAVA_HOME=/pfad/zum/jdk-25
./gradlew --no-daemon clean build
python3 scripts/smoke.py --accept-eula --paper-jar /pfad/zu/paper-26.4.1-81.jar
```

`--accept-eula` nur angeben, wenn du der [Minecraft-EULA](https://www.minecraft.net/eula) zustimmst. Das Skript arbeitet in einem neuen Verzeichnis unter `TMPDIR` (bzw. dem System-Temp-Verzeichnis), prüft die Paper-JAR auf den exakten Build und startet ohne RCON/Query ausschließlich auf Loopback. GNU `timeout` begrenzt Java auf 150 Sekunden plus 10 Sekunden bis `SIGKILL`. Bei `SIGTERM` versucht der Runner zunächst `stop`; ein hartes Ende des Runners lässt den unabhängigen Watchdog weiterlaufen. `--mojang-jar` kann einen lokalen, unveränderten Mojang-Download bereitstellen. Testlogs und eine Beispielantwort `metrics.prom` landen im pro Lauf ausgegebenen Verzeichnis; diese Datei ist kein Teil des Metrikpfads. Status und Fortsetzung: [STATUS.md](STATUS.md).

Auf diesem Lab-Host startet der komplette Test aus dem Repo mit den separat abgelegten Fixtures:

```sh
bash scripts/lab.sh --accept-eula \
  --bluemap-jar ../paper-metrics-fixtures/bluemap-5.31-paper.jar \
  --dhsupport-jar ../paper-metrics-fixtures/DistantHorizonsSupport-0.16.0-SNAPSHOT.jar
```

Die Plugin-JARs werden nicht mitgeliefert und nicht deployt. Testquellen: [BlueMap 5.31 Paper](https://modrinth.com/plugin/bluemap/version/5.31-paper), [DHSupport `develop`-CI](https://gitlab.com/distant-horizons-team/distant-horizons-server-plugin/-/artifacts). `scripts/check_integrations.py` prüft die genauen SHA-256-Werte; ein neueres CI-Artefakt ist nicht dasselbe. BlueMap darf im Test Minecraft-Client-Ressourcen herunterladen; Webserver, Web-App und Spielermarker bleiben für das Labor aus.

Abbruch separat prüfen (nach dem Build; ohne `--hard-kill` wird der normale `SIGTERM`-Pfad getestet):

```sh
JAVA_HOME=../runtime/jdk python3 scripts/check_abort.py --accept-eula --hard-kill \
  --paper-jar ../paper-metrics-fixtures/paper-26.4.1-81.jar \
  --mojang-jar ../instance-26.4.1/cache/mojang_26.4.1.jar
```
