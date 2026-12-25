package lab.metrics;

import java.time.Instant;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.bukkit.Server;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerKickEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.world.ChunkLoadEvent;
import org.bukkit.event.world.ChunkUnloadEvent;

/** Accesses Paper only on the server thread. Its snapshots do not contain Bukkit objects. */
final class PaperRuntime implements Listener {
    private static final String[] TPS_WINDOWS = {"1m", "5m", "15m"};
    private static final double[] QUANTILES = {0.50, 0.95, 0.99, 1.0};
    private static final String[] QUANTILE_LABELS = {"0.5", "0.95", "0.99", "1"};
    private final Map<String, ChunkCounts> chunks = new HashMap<>();
    private long joins;
    private long quits;
    private long kicks;

    private static final class ChunkCounts { long loads, unloads, generated; }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onChunkLoad(ChunkLoadEvent event) {
        var count = chunks.computeIfAbsent(event.getWorld().getKey().asString(), ignored -> new ChunkCounts());
        count.loads++;
        if (event.isNewChunk()) count.generated++;
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onChunkUnload(ChunkUnloadEvent event) {
        chunks.computeIfAbsent(event.getWorld().getKey().asString(), ignored -> new ChunkCounts()).unloads++;
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) { joins++; }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) { quits++; }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onKick(PlayerKickEvent event) { kicks++; }

    Snapshot capture(Server server) {
        var worlds = server.getWorlds().stream().map(world -> {
            String key = world.getKey().asString();
            var count = chunks.computeIfAbsent(key, ignored -> new ChunkCounts());
            return new WorldSnapshot(key, count.loads, count.unloads, count.generated,
                    world.getChunkCount(), world.getViewDistance(), world.getSimulationDistance());
        }).toList();
        return new Snapshot(Instant.now().getEpochSecond(), server.getVersion(), server.getMinecraftVersion(),
                server.getTPS().clone(), server.getTickTimes().clone(), server.getAverageTickTime(),
                server.getServerTickManager().getTickRate(), server.getServerTickManager().isFrozen(),
                server.getOnlinePlayers().size(), server.getMaxPlayers(), server.getViewDistance(),
                server.getSimulationDistance(), joins, quits, kicks, worlds);
    }

    record Snapshot(long timestamp, String version, String minecraft, double[] tps, long[] tickNanos,
                    double mspt, float tickRate, boolean frozen, int players, int slots, int viewDistance,
                    int simulationDistance, long joins, long quits, long kicks, List<WorldSnapshot> worlds) {
        void write(PromText out) {
            out.gauge("paper_server_info", 1, "version", version, "minecraft", minecraft);
            out.gauge("paper_server_snapshot_timestamp_seconds", timestamp);
            for (int i = 0; i < Math.min(tps.length, TPS_WINDOWS.length); i++) {
                out.gauge("paper_server_tps", tps[i], "window", TPS_WINDOWS[i]);
            }
            out.gauge("paper_server_mspt", mspt);
            long[] sorted = Arrays.stream(tickNanos).filter(nanos -> nanos > 0).sorted().toArray();
            if (sorted.length > 0) {
                for (int i = 0; i < QUANTILES.length; i++) {
                    int rank = (int) Math.ceil(QUANTILES[i] * sorted.length) - 1;
                    out.gauge("paper_server_recent_tick_duration_seconds", sorted[rank] / 1e9,
                            "quantile", QUANTILE_LABELS[i]);
                }
            }
            out.gauge("paper_server_target_tps", tickRate);
            out.gauge("paper_server_frozen", frozen ? 1 : 0);
            out.gauge("paper_server_players_online", players);
            out.gauge("paper_server_player_slots", slots);
            out.gauge("paper_server_worlds_loaded", worlds.size());
            out.gauge("paper_server_view_distance_chunks", viewDistance);
            out.gauge("paper_server_simulation_distance_chunks", simulationDistance);
            out.counter("paper_server_player_joins_total", joins);
            out.counter("paper_server_player_quits_total", quits);
            out.counter("paper_server_player_kicks_total", kicks);
            worlds.forEach(world -> world.write(out));
        }
    }

    record WorldSnapshot(String key, long loads, long unloads, long generated, int loaded,
                         int viewDistance, int simulationDistance) {
        void write(PromText out) {
            out.gauge("paper_world_chunks_loaded", loaded, "world", key);
            out.counter("paper_world_chunks_load_events_total", loads, "world", key);
            out.counter("paper_world_chunks_unloaded_total", unloads, "world", key);
            out.counter("paper_world_chunks_generated_total", generated, "world", key);
            out.gauge("paper_world_view_distance_chunks", viewDistance, "world", key);
            out.gauge("paper_world_simulation_distance_chunks", simulationDistance, "world", key);
        }
    }
}
