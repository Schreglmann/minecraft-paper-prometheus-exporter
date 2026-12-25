package lab.metrics;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import org.bukkit.plugin.java.JavaPlugin;

public final class PaperMetricsPlugin extends JavaPlugin {
    private static final String PATH = "/metrics";
    private static final String PORT = "paper.metrics.port";
    private static final byte[] UP = ("""
            # HELP paper_metrics_exporter_up Whether the PaperMetrics HTTP endpoint is serving scrapes.
            # TYPE paper_metrics_exporter_up gauge
            paper_metrics_exporter_up 1
            """).getBytes(StandardCharsets.UTF_8);

    private HttpServer server;
    private ScheduledExecutorService sampler;
    private final PaperRuntime runtime = new PaperRuntime();
    private volatile PaperRuntime.Snapshot paperSnapshot;
    private volatile byte[] snapshot = UP;
    // These fields are confined to the sampling worker.
    private byte[] jvmSnapshot = new byte[0];
    private int jvmDelay;
    private long jvmFailures;
    private volatile long paperFailures;

    private void capturePaper() {
        try {
            paperSnapshot = runtime.capture(getServer());
        } catch (RuntimeException e) {
            if (++paperFailures == 1) getLogger().log(Level.WARNING, "Paper metrics capture failed", e);
        }
    }

    private void publish() {
        if (jvmDelay-- <= 0) {
            jvmDelay = 14;
            try {
                jvmSnapshot = JvmMetrics.capture();
            } catch (RuntimeException e) {
                if (++jvmFailures == 1) getLogger().log(Level.WARNING, "JVM metrics capture failed", e);
            }
        }
        try {
            var out = new PromText();
            out.gauge("paper_metrics_exporter_up", 1);
            out.counter("paper_metrics_collection_failures_total", paperFailures, "module", "paper");
            out.counter("paper_metrics_collection_failures_total", jvmFailures, "module", "jvm");
            var captured = paperSnapshot;
            if (captured != null) captured.write(out);
            byte[] paper = out.encode();
            byte[] body = java.util.Arrays.copyOf(paper, paper.length + jvmSnapshot.length);
            System.arraycopy(jvmSnapshot, 0, body, paper.length, jvmSnapshot.length);
            snapshot = body;
        } catch (RuntimeException e) {
            getLogger().log(Level.WARNING, "Metrics snapshot not published", e);
        }
    }

    @Override
    public void onEnable() {
        int port = Integer.parseInt(System.getProperty(PORT, "9404"));
        if (port < 1 || port > 65535) throw new IllegalArgumentException(PORT + " must be in 1..65535");
        try {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", port), 16);
            server.createContext(PATH, exchange -> {
                try (exchange) {
                    if (!PATH.equals(exchange.getRequestURI().getRawPath())) {
                        exchange.sendResponseHeaders(404, -1);
                    } else if (!"GET".equals(exchange.getRequestMethod())) {
                        exchange.getResponseHeaders().set("Allow", "GET");
                        exchange.sendResponseHeaders(405, -1);
                    } else {
                        byte[] body = snapshot;
                        exchange.getResponseHeaders().set("Content-Type", "text/plain; version=0.0.4; charset=utf-8");
                        exchange.sendResponseHeaders(200, body.length);
                        exchange.getResponseBody().write(body);
                    }
                }
            });
            server.start();
            getServer().getPluginManager().registerEvents(runtime, this);
            capturePaper();
            getServer().getScheduler().runTaskTimer(this, this::capturePaper, 100, 100);
            sampler = Executors.newSingleThreadScheduledExecutor(task -> {
                var thread = new Thread(task, "PaperMetrics sampler");
                thread.setDaemon(true);
                return thread;
            });
            sampler.scheduleWithFixedDelay(this::publish, 0, 1, TimeUnit.SECONDS);
        } catch (IOException | RuntimeException e) {
            onDisable();
            throw new IllegalStateException("Could not bind PaperMetrics to 127.0.0.1:" + port, e);
        }
        getLogger().info("Prometheus endpoint: http://127.0.0.1:" + port + PATH);
    }

    @Override
    public void onDisable() {
        if (sampler != null) {
            sampler.shutdownNow();
            sampler = null;
        }
        if (server != null) {
            server.stop(0);
            server = null;
        }
    }
}
