package lab.metrics;

import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.bukkit.Server;
import org.bukkit.Statistic;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;

final class PlayerMetrics implements Listener {
    private static final int PLAYERS_PER_TICK_BATCH = 8;
    private static final Statistic[] LIVE_STATS = {
            Statistic.PLAY_ONE_MINUTE, Statistic.TOTAL_WORLD_TIME, Statistic.SNEAK_TIME, Statistic.TIME_SINCE_DEATH,
            Statistic.TIME_SINCE_REST, Statistic.JUMP, Statistic.DEATHS, Statistic.MOB_KILLS, Statistic.PLAYER_KILLS,
            Statistic.WALK_ONE_CM, Statistic.CROUCH_ONE_CM, Statistic.SPRINT_ONE_CM, Statistic.SWIM_ONE_CM,
            Statistic.FALL_ONE_CM, Statistic.FLY_ONE_CM, Statistic.AVIATE_ONE_CM, Statistic.CLIMB_ONE_CM,
            Statistic.WALK_ON_WATER_ONE_CM, Statistic.WALK_UNDER_WATER_ONE_CM, Statistic.BOAT_ONE_CM,
            Statistic.MINECART_ONE_CM, Statistic.PIG_ONE_CM, Statistic.HORSE_ONE_CM, Statistic.STRIDER_ONE_CM,
            Statistic.DAMAGE_DEALT, Statistic.DAMAGE_TAKEN
    };
    private static final Map<String, String> TICKS = Map.of(
            "play_time", "play_time_ticks_total", "total_world_time", "world_time_ticks_total",
            "sneak_time", "sneak_time_ticks_total", "time_since_death", "time_since_death_ticks",
            "time_since_rest", "time_since_rest_ticks");
    private record Live(String name, long timestamp, String mode, double ping, double health, int food,
                        float saturation, int level, float xpProgress, int totalXp, Map<String, Long> totals) {}
    private record Session(String name, long join, long quit, double duration) {}
    private final Server server;
    private final PlayerFiles files;
    private final Map<UUID, Live> online = new ConcurrentHashMap<>();
    private final LinkedHashMap<UUID, Session> sessions = new LinkedHashMap<>(); // main thread only
    private volatile Map<UUID, Session> sessionSnapshot = Map.of();
    private volatile PlayerFiles.Saved saved;
    private volatile long lastScanTimestamp;
    private int cursor;

    PlayerMetrics(Server server, Path defaultWorld) {
        this.server = server;
        files = new PlayerFiles(defaultWorld);
    }

    void captureOnlineBatch() {
        List<? extends Player> players = new ArrayList<>(server.getOnlinePlayers());
        if (players.isEmpty()) return;
        if (cursor >= players.size()) cursor = 0;
        for (int i = 0; i < Math.min(PLAYERS_PER_TICK_BATCH, players.size()); i++) {
            capture(players.get(cursor));
            cursor = (cursor + 1) % players.size();
        }
    }

    private void capture(Player player) {
        if (online.size() >= PlayerFiles.MAX_PROFILES && !online.containsKey(player.getUniqueId())) return;
        var totals = new HashMap<String, Long>();
        for (var stat : LIVE_STATS) totals.put(stat.getKey().getKey(), (long) player.getStatistic(stat));
        online.put(player.getUniqueId(), new Live(player.getName(), Instant.now().getEpochSecond(),
                player.getGameMode().name().toLowerCase(java.util.Locale.ROOT), player.getPing() / 1000.0,
                player.getHealth(), player.getFoodLevel(), player.getSaturation(), player.getLevel(), player.getExp(),
                player.getTotalExperience(), Map.copyOf(totals)));
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        var player = event.getPlayer();
        var id = player.getUniqueId();
        var last = sessions.get(id);
        remember(id, new Session(player.getName(), Instant.now().getEpochSecond(), last == null ? 0 : last.quit,
                last == null ? -1 : last.duration));
        capture(player);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        var player = event.getPlayer();
        var id = player.getUniqueId();
        online.remove(id);
        var last = sessions.get(id);
        long now = Instant.now().getEpochSecond();
        remember(id, new Session(player.getName(), last == null ? 0 : last.join, now,
                last == null ? -1 : Math.max(0, now - last.join)));
    }

    private void remember(UUID id, Session session) {
        sessions.remove(id);
        sessions.put(id, session);
        if (sessions.size() > PlayerFiles.MAX_PROFILES) sessions.pollFirstEntry();
        sessionSnapshot = Map.copyOf(sessions);
    }

    void scanFiles() {
        saved = files.scan();
        lastScanTimestamp = Instant.now().getEpochSecond();
    }

    byte[] encode() {
        var out = new PromText();
        var disk = saved;
        if (lastScanTimestamp > 0) out.gauge("paper_player_file_scan_timestamp_seconds", lastScanTimestamp);
        if (disk != null) {
            out.gauge("paper_player_file_errors", disk.errors());
            out.gauge("paper_player_files_pending", disk.pending());
        }
        var live = Map.copyOf(online);
        var recordedSessions = sessionSnapshot;
        var ids = new java.util.LinkedHashSet<>(live.keySet());
        if (disk != null) {
            disk.stats().keySet().stream().sorted().forEach(ids::add);
            disk.data().keySet().stream().sorted().forEach(ids::add);
            disk.advancements().keySet().stream().sorted().forEach(ids::add);
        }
        recordedSessions.keySet().stream().sorted().forEach(ids::add);
        out.gauge("paper_player_profiles_truncated", ids.size() > PlayerFiles.MAX_PROFILES || (disk != null && disk.truncated()) ? 1 : 0);
        out.gauge("paper_player_profiles_exported", Math.min(ids.size(), PlayerFiles.MAX_PROFILES));
        ids.stream().limit(PlayerFiles.MAX_PROFILES).forEach(id -> write(out, id, live.get(id), recordedSessions.get(id), disk));
        return out.encode();
    }

    private static void write(PromText out, UUID id, Live live, Session session, PlayerFiles.Saved saved) {
        var key = id.toString();
        var data = saved == null ? null : saved.data().get(id);
        out.gauge("paper_player_online", live == null ? 0 : 1, "player_uuid", key);
        if (live != null) {
            out.gauge("paper_player_live_snapshot_timestamp_seconds", live.timestamp, "player_uuid", key);
            out.gauge("paper_player_info", 1, "player_uuid", key, "name", live.name);
            out.gauge("paper_player_game_mode_info", 1, "player_uuid", key, "mode", live.mode);
            out.gauge("paper_player_ping_seconds", live.ping, "player_uuid", key);
            out.gauge("paper_player_health_points", live.health, "player_uuid", key);
            out.gauge("paper_player_food_level", live.food, "player_uuid", key);
            out.gauge("paper_player_saturation", live.saturation, "player_uuid", key);
            out.gauge("paper_player_xp_level", live.level, "player_uuid", key);
            out.gauge("paper_player_xp_progress", live.xpProgress, "player_uuid", key);
            out.gauge("paper_player_xp_total", live.totalXp, "player_uuid", key);
        } else if (session != null) {
            out.gauge("paper_player_info", 1, "player_uuid", key, "name", session.name);
        } else if (data != null && data.value() != null && !data.value().name().isEmpty()) {
            out.gauge("paper_player_info", 1, "player_uuid", key, "name", data.value().name());
        }
        if (session != null) {
            if (session.join > 0) out.gauge("paper_player_last_join_timestamp_seconds", session.join, "player_uuid", key);
            if (session.quit > 0) out.gauge("paper_player_last_quit_timestamp_seconds", session.quit, "player_uuid", key);
            if (session.duration >= 0) out.gauge("paper_player_last_session_seconds", session.duration, "player_uuid", key);
        }
        var stats = saved == null ? null : saved.stats().get(id);
        var advancements = saved == null ? null : saved.advancements().get(id);
        var custom = new HashMap<String, Long>();
        if (stats != null && stats.value() != null) {
            custom.putAll(stats.value().custom());
            stats.value().actions().forEach((action, count) -> out.counter("paper_player_actions_total", count, "player_uuid", key, "action", action));
            stats.value().details().forEach(detail -> out.counter("paper_player_actions_by_type_total", detail.value(),
                    "player_uuid", key, "action", detail.action(), "type", detail.type()));
            savedTimestamp(out, key, "stats", stats.timestamp());
        }
        if (!custom.containsKey("play_time") && custom.containsKey("play_one_minute")) {
            custom.put("play_time", custom.get("play_one_minute"));
        }
        if (live != null) custom.putAll(live.totals);
        custom.forEach((stat, value) -> writeCustom(out, key, stat, value));
        if (advancements != null && advancements.value() != null) {
            out.gauge("paper_player_advancements_complete", advancements.value().all(), "player_uuid", key);
            out.gauge("paper_player_advancements_without_recipes", advancements.value().excludingRecipes(), "player_uuid", key);
            savedTimestamp(out, key, "advancements", advancements.timestamp());
        }
        if (data != null && data.value() != null) {
            data.value().values().forEach((metric, value) -> out.gauge("paper_player_" + metric, value, "player_uuid", key));
            savedTimestamp(out, key, "data", data.timestamp());
        }
    }

    private static void writeCustom(PromText out, String key, String stat, long value) {
        String ticks = TICKS.get(stat);
        if (ticks != null) {
            if (ticks.endsWith("_total")) out.counter("paper_player_" + ticks, value, "player_uuid", key);
            else out.gauge("paper_player_" + ticks, value, "player_uuid", key);
        } else if (stat.endsWith("_one_cm")) {
            out.counter("paper_player_movement_meters_total", value / 100.0, "player_uuid", key,
                    "mode", stat.substring(0, stat.length() - "_one_cm".length()));
        } else if (stat.startsWith("damage_")) {
            out.counter("paper_player_damage_health_points_total", value / 10.0, "player_uuid", key,
                    "kind", stat.substring("damage_".length()));
        } else if (!stat.equals("play_one_minute")) {
            out.counter("paper_player_custom_total", value, "player_uuid", key, "stat", stat);
        }
    }

    private static void savedTimestamp(PromText out, String key, String kind, long timestamp) {
        out.gauge("paper_player_file_timestamp_seconds", timestamp, "player_uuid", key, "kind", kind);
    }
}
