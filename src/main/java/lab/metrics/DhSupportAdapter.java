package lab.metrics;

import java.lang.reflect.Method;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import org.bukkit.Server;
import org.bukkit.plugin.Plugin;

/** Experimental, version-gated getters. No commands, database reads, or access to private fields. */
final class DhSupportAdapter implements OptionalIntegrations.Adapter {
    private static final String VERSION = "0.16.0-SNAPSHOT";
    private final Plugin plugin;
    private final Method dhSupport;
    private final Method players;
    private final Method world;
    private final Method pregen;
    private final Method paused;
    private final Method running;
    private final Method target;
    private final Method completed;
    private final Method elapsed;

    DhSupportAdapter(Plugin plugin) throws ReflectiveOperationException {
        if (!VERSION.equals(plugin.getPluginMeta().getVersion())) {
            throw new IllegalStateException("Unsupported DHSupport version (expected " + VERSION + ")");
        }
        this.plugin = plugin;
        ClassLoader loader = plugin.getClass().getClassLoader();
        String base = "no.jckf.dhsupport.core.";
        var core = Class.forName(base + "DhSupport", false, loader);
        var worldInterface = Class.forName(base + "world.WorldInterface", false, loader);
        var generator = Class.forName(base + "PreGenerator", false, loader);
        dhSupport = plugin.getClass().getMethod("getDhSupport");
        players = core.getMethod("getPlayerConfigurations");
        world = core.getMethod("getWorldInterface", UUID.class);
        pregen = core.getMethod("getPreGenerator", worldInterface);
        paused = core.getMethod("isPaused");
        running = generator.getMethod("isRunning");
        target = generator.getMethod("getTargetRequests");
        completed = generator.getMethod("getCompletedRequests");
        elapsed = generator.getMethod("getElapsedTime");
    }

    @Override public Consumer<PromText> capture(Server server) throws ReflectiveOperationException {
        Object core = dhSupport.invoke(plugin);
        if (core == null) return null;
        int clients = ((Map<?, ?>) players.invoke(core)).size();
        boolean generationPaused = (boolean) paused.invoke(core);
        var worlds = new ArrayList<Pregen>();
        // Read the same non-blocking getters as the status command. Do not call getPingsPerSecond():
        // it prunes shared plugin state and its startup window arithmetic is not suitable for export.
        for (var bukkitWorld : server.getWorlds()) {
            Object apiWorld = world.invoke(core, bukkitWorld.getUID());
            if (apiWorld == null) continue;
            Object generator = pregen.invoke(core, apiWorld);
            String key = bukkitWorld.getKey().asString();
            if (generator == null) {
                worlds.add(new Pregen(key, false, 0, -1, -1));
                continue;
            }
            Duration age = (Duration) elapsed.invoke(generator);
            worlds.add(new Pregen(key, (boolean) running.invoke(generator), (int) target.invoke(generator),
                    (int) completed.invoke(generator), age.isNegative() ? -1 : age.getSeconds() + age.getNano() / 1e9));
        }
        return out -> {
            out.gauge("paper_dhsupport_clients", clients);
            out.gauge("paper_dhsupport_paused", generationPaused ? 1 : 0);
            worlds.forEach(sample -> sample.write(out));
        };
    }

    private record Pregen(String key, boolean running, int planned, int reported, double seconds) {
        void write(PromText out) {
            out.gauge("paper_dhsupport_pregen_running", running ? 1 : 0, "world", key);
            if (planned <= 0) return;
            out.gauge("paper_dhsupport_pregen_lods_planned", planned, "world", key);
            out.gauge("paper_dhsupport_pregen_lods_reported", reported, "world", key);
            // Preserve upstream diagnostics, but do not publish inconsistent values as valid progress.
            boolean valid = reported >= 0 && reported <= planned;
            out.gauge("paper_dhsupport_pregen_progress_valid", valid ? 1 : 0, "world", key);
            if (!valid) return;
            out.gauge("paper_dhsupport_pregen_progress_ratio", (double) reported / planned, "world", key);
            if (seconds > 0) {
                out.gauge("paper_dhsupport_pregen_elapsed_seconds", seconds, "world", key);
                out.gauge("paper_dhsupport_pregen_reported_lods_per_second", reported / seconds, "world", key);
            }
        }
    }
}
