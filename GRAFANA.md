# Grafana: Parallelbetrieb und Abgleich

Diese Datei ist eine Zuordnung für einen späteren Test auf einer freigegebenen Kopie, keine Änderung an Grafana. Eine neue, eigene Prometheus-Job-ID benutzen; den bisherigen `minecraft_2026`-Job nicht umbenennen oder abschalten. Node Exporter bleibt für die VM, Alloy/Loki für Logs.

| Panel / bisheriges Signal | Neues Signal | Beim Vergleich beachten |
|---|---|---|
| TPS | `paper_server_tps{window="1m"}` | Paper-Zeitfenster statt des alten TPS-Pseudo-Histogramms; Vergleich bei identischer Tick-Rate. |
| MSPT | `paper_server_mspt`, `paper_server_recent_tick_duration_seconds{quantile="0.95"} * 1000` | Mittelwert und Sample-Perzentil nicht vermischen. |
| Online-Spieler | `paper_server_players_online` oder `paper_player_online` | Fehlende oder alte Probe nicht als 0 behandeln. |
| Spielzeit | `paper_player_play_time_ticks_total` | Gesamtwert in Vanilla-Ticks; für das bestehende Stunden-Panel wie bisher umrechnen. |
| Distanz | `paper_player_movement_meters_total` | `mode` ist der Vanilla-Bewegungstyp ohne `_one_cm`; `sum by(player_uuid)` für Summe über Modi. |
| Damage | `paper_player_damage_health_points_total` | `kind` folgt dem Vanilla-Namen ohne `damage_`. Für direkten Vergleich mit rohen Vanilla-Zählern den neuen Wert mit 10 multiplizieren. |
| World Time, Time Since Rest/Death | `paper_player_world_time_ticks_total`, `paper_player_time_since_rest_ticks`, `paper_player_time_since_death_ticks` | Die letzten beiden sind Gauges und können zurückspringen. |
| Deaths, Mob-/PvP-Kills, Sprünge, Interaktionen | `paper_player_custom_total{stat="deaths"}` und weitere `stat`-Werte | Namen aus der Vanilla-Statistik; einzelne Werte vor Panel-Wechsel vergleichen. |
| Blocks, Items, Mobs (Summen) | `paper_player_actions_total{action="mined"}` etc. | Alte Typ-Panels brauchen die Detailmetrik mit vorab passender Allowlist, sonst sind nur Summen verfügbar. |
| Blocks, Items, Mobs (Typen) | `paper_player_actions_by_type_total` | Max. 32 konfigurierte Registry-IDs, Labels `action`, `type`. Ohne Auftrag bleibt die Allowlist leer. |
| Advancements, XP, Score, Food und Health | `paper_player_advancements_complete`, `paper_player_saved_xp_total`, `paper_player_saved_xp_level`, `paper_player_saved_score`, `paper_player_saved_food_level`, `paper_player_saved_health_points` | Diese Werte sind gespeicherte Stände. Das zusätzliche `paper_player_advancements_without_recipes` ist nicht äquivalent zum alten Panel. |
| Neue Chunks je Dimension | `60 * rate(paper_world_chunks_generated_total[5m])` | Chunk-Load-Events ab Pluginstart; World-Bestand und DH-LOD-Aufträge sind separate Werte. |
| BlueMap | `paper_bluemap_renderer_running`, `paper_bluemap_render_queue`, `paper_bluemap_render_threads`, `paper_bluemap_maps_loaded` | Bei `paper_metrics_integration_available{integration="bluemap"} == 0` keine Queue anzeigen. |
| DHSupport Pre-gen | `paper_dhsupport_pregen_progress_ratio`, `paper_dhsupport_pregen_reported_lods_per_second` | Nur bei `paper_dhsupport_pregen_progress_valid == 1`. Roh gemeldete und geplante LODs separat zeigen; nicht als Minecraft-Chunkrate ausgeben. |

Namen bei Bedarf aus `paper_player_info` über `player_uuid` ergänzen, etwa:

```promql
paper_player_play_time_ticks_total{job="paper_metrics_lab"}
  * on (job, instance, player_uuid) group_left (name)
    paper_player_info{job="paper_metrics_lab"} or
paper_player_play_time_ticks_total{job="paper_metrics_lab"}
  unless on (job, instance, player_uuid)
    paper_player_info{job="paper_metrics_lab"}
```

Vor Ablösung: dieselben UUIDs und Einheiten in beiden Dashboards vergleichen, inklusive Offline-Profilen, fehlenden Dateien und mindestens einem Serverneustart; dann Lasttest (Leerlauf, Spieleraktivität, neue Chunks, BlueMap-Renderlast, DH-Pre-generation). Keine bisherige Zeitreihe oder historischen Counter umschreiben. Erst nach Freigabe den alten Exporter abschalten.
