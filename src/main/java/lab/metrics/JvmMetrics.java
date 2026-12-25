package lab.metrics;

import com.sun.management.OperatingSystemMXBean;
import com.sun.management.UnixOperatingSystemMXBean;
import java.lang.management.BufferPoolMXBean;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryUsage;
import java.time.Instant;

final class JvmMetrics {
    private JvmMetrics() {}

    static byte[] capture() {
        var out = new PromText();
        var runtime = ManagementFactory.getRuntimeMXBean();
        var memory = ManagementFactory.getMemoryMXBean();
        var threads = ManagementFactory.getThreadMXBean();
        out.gauge("paper_jvm_snapshot_timestamp_seconds", Instant.now().getEpochSecond());
        out.gauge("paper_jvm_start_time_seconds", runtime.getStartTime() / 1000.0);
        out.gauge("paper_jvm_uptime_seconds", runtime.getUptime() / 1000.0);
        memory(out, "paper_jvm_memory", memory.getHeapMemoryUsage(), "area", "heap");
        memory(out, "paper_jvm_memory", memory.getNonHeapMemoryUsage(), "area", "nonheap");
        for (var pool : ManagementFactory.getMemoryPoolMXBeans()) {
            var usage = pool.getUsage();
            if (usage != null) memory(out, "paper_jvm_memory_pool", usage, "pool", pool.getName());
        }
        for (var pool : ManagementFactory.getPlatformMXBeans(BufferPoolMXBean.class)) {
            String name = pool.getName();
            if (pool.getMemoryUsed() >= 0) out.gauge("paper_jvm_buffer_memory_used_bytes", pool.getMemoryUsed(), "pool", name);
            if (pool.getTotalCapacity() >= 0) out.gauge("paper_jvm_buffer_capacity_bytes", pool.getTotalCapacity(), "pool", name);
            if (pool.getCount() >= 0) out.gauge("paper_jvm_buffer_count", pool.getCount(), "pool", name);
        }
        for (var gc : ManagementFactory.getGarbageCollectorMXBeans()) {
            if (gc.getCollectionCount() >= 0) out.counter("paper_jvm_gc_collections_total", gc.getCollectionCount(), "gc", gc.getName());
            if (gc.getCollectionTime() >= 0) out.counter("paper_jvm_gc_collection_seconds_total", gc.getCollectionTime() / 1000.0, "gc", gc.getName());
        }
        out.gauge("paper_jvm_threads_live", threads.getThreadCount());
        out.gauge("paper_jvm_threads_daemon", threads.getDaemonThreadCount());
        out.gauge("paper_jvm_threads_peak", threads.getPeakThreadCount());
        var os = ManagementFactory.getOperatingSystemMXBean();
        if (os instanceof OperatingSystemMXBean process && process.getProcessCpuTime() >= 0) {
            out.counter("paper_process_cpu_seconds_total", process.getProcessCpuTime() / 1e9);
        }
        if (os instanceof UnixOperatingSystemMXBean unix) {
            out.gauge("paper_process_open_fds", unix.getOpenFileDescriptorCount());
            out.gauge("paper_process_max_fds", unix.getMaxFileDescriptorCount());
        }
        return out.encode();
    }

    private static void memory(PromText out, String prefix, MemoryUsage usage, String label, String name) {
        out.gauge(prefix + "_used_bytes", usage.getUsed(), label, name);
        out.gauge(prefix + "_committed_bytes", usage.getCommitted(), label, name);
        if (usage.getMax() >= 0) out.gauge(prefix + "_max_bytes", usage.getMax(), label, name);
    }
}
