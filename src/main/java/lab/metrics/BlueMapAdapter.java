package lab.metrics;

import java.lang.reflect.Method;
import java.util.Collection;
import java.util.Optional;
import java.util.function.Consumer;
import org.bukkit.Server;
import org.bukkit.plugin.Plugin;

/** Only methods from BlueMap's public API, resolved through the optional plugin's loader. */
final class BlueMapAdapter implements OptionalIntegrations.Adapter {
    private final Method instance;
    private final Method renderManager;
    private final Method maps;
    private final Method running;
    private final Method queue;
    private final Method threads;

    BlueMapAdapter(Plugin plugin) throws ReflectiveOperationException {
        ClassLoader loader = plugin.getClass().getClassLoader();
        var api = Class.forName("de.bluecolored.bluemap.api.BlueMapAPI", false, loader);
        var render = Class.forName("de.bluecolored.bluemap.api.RenderManager", false, loader);
        instance = api.getMethod("getInstance");
        renderManager = api.getMethod("getRenderManager");
        maps = api.getMethod("getMaps");
        running = render.getMethod("isRunning");
        queue = render.getMethod("renderQueueSize");
        threads = render.getMethod("renderThreadCount");
    }

    @Override public Consumer<PromText> capture(Server unused) throws ReflectiveOperationException {
        var api = ((Optional<?>) instance.invoke(null)).orElse(null);
        if (api == null) return null; // BlueMap initializes and reloads asynchronously.
        var render = renderManager.invoke(api);
        boolean started = (boolean) running.invoke(render);
        int queued = (int) queue.invoke(render);
        int workers = (int) threads.invoke(render);
        int mapCount = ((Collection<?>) maps.invoke(api)).size();
        return out -> {
            out.gauge("paper_bluemap_renderer_running", started ? 1 : 0);
            out.gauge("paper_bluemap_render_queue", queued);
            out.gauge("paper_bluemap_render_threads", workers);
            out.gauge("paper_bluemap_maps_loaded", mapCount);
        };
    }
}
