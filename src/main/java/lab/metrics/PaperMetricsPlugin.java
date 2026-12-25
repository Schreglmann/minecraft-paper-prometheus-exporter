package lab.metrics;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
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
    private volatile byte[] snapshot = UP;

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
        } catch (IOException | RuntimeException e) {
            onDisable();
            throw new IllegalStateException("Could not bind PaperMetrics to 127.0.0.1:" + port, e);
        }
        getLogger().info("Prometheus endpoint: http://127.0.0.1:" + port + PATH);
    }

    @Override
    public void onDisable() {
        if (server != null) {
            server.stop(0);
            server = null;
        }
    }
}
