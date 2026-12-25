package lab.metrics;

import java.time.Instant;
import java.util.function.Consumer;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.Server;
import org.bukkit.plugin.Plugin;

/** Optional plugin access and Bukkit lookups happen on the server thread, never during a scrape. */
final class OptionalIntegrations {
    private final Module blue;
    private final Module dh;

    OptionalIntegrations(Logger logger) {
        blue = new Module("bluemap", "BlueMap", enabled("bluemap", true), BlueMapAdapter::new, logger);
        dh = new Module("dhsupport", "DHSupport", enabled("dhsupport", false), DhSupportAdapter::new, logger);
    }

    private static boolean enabled(String name, boolean defaultValue) {
        return Boolean.parseBoolean(System.getProperty("paper.metrics." + name + ".enabled", Boolean.toString(defaultValue)));
    }

    byte[] capture(Server server) {
        var out = new PromText();
        blue.capture(server, out);
        dh.capture(server, out);
        return out.encode();
    }

    @FunctionalInterface interface Adapter {
        // null means the integration is not ready; returned samples contain no plugin objects.
        Consumer<PromText> capture(Server server) throws ReflectiveOperationException;
    }

    @FunctionalInterface private interface Bind {
        Adapter create(Plugin plugin) throws ReflectiveOperationException;
    }

    private static final class Module {
        private final String label;
        private final String name;
        private final boolean configured;
        private final Bind bind;
        private final Logger logger;
        private Plugin attachedTo;
        private Adapter adapter;
        private boolean incompatible;
        private long failures;

        Module(String label, String name, boolean configured, Bind bind, Logger logger) {
            this.label = label;
            this.name = name;
            this.configured = configured;
            this.bind = bind;
            this.logger = logger;
        }

        void capture(Server server, PromText out) {
            Plugin plugin = server.getPluginManager().getPlugin(name);
            boolean active = plugin != null && plugin.isEnabled();
            if (plugin != attachedTo || !active) {
                attachedTo = plugin;
                adapter = null;
                incompatible = false;
            }
            Consumer<PromText> samples = null;
            if (configured && active && !incompatible) {
                try {
                    if (adapter == null) adapter = bind.create(plugin);
                    samples = adapter.capture(server);
                } catch (ReflectiveOperationException | LinkageError | RuntimeException e) {
                    // A failed binding is not retried per sample; a transient capture failure can recover.
                    if (adapter == null) incompatible = true;
                    if (++failures == 1) logger.log(Level.WARNING, "Cannot collect " + name + " metrics", e);
                }
            }
            String key = "integration";
            out.gauge("paper_metrics_integration_configured", configured ? 1 : 0, key, label);
            out.gauge("paper_metrics_integration_plugin_enabled", active ? 1 : 0, key, label);
            out.gauge("paper_metrics_integration_available", samples != null ? 1 : 0, key, label);
            out.counter("paper_metrics_integration_failures_total", failures, key, label);
            if (plugin != null) out.gauge("paper_metrics_integration_plugin_info", 1, key, label,
                    "version", plugin.getPluginMeta().getVersion());
            if (samples != null) {
                out.gauge("paper_metrics_integration_snapshot_timestamp_seconds", Instant.now().getEpochSecond(), key, label);
                samples.accept(out);
            }
        }
    }
}
