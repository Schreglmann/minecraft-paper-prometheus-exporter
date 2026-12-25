package lab.metrics;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.kyori.adventure.nbt.BinaryTagIO;
import net.kyori.adventure.nbt.NumberBinaryTag;

/** Read-only cache keyed by file identity plus mtime and size. Used on the worker only. */
final class PlayerFiles {
    static final int MAX_PROFILES = 512;
    private static final int MAX_ENTRIES = 4096; // per data directory
    private static final int MAX_CHANGED_PER_SCAN = 8; // independently per file kind
    private static final int MAX_JSON_BYTES = 2 * 1024 * 1024;
    private static final long MAX_NBT_BYTES = 8L * 1024 * 1024;
    private static final String[] GROUPS = {"mined", "crafted", "used", "broken", "picked_up", "dropped", "killed", "killed_by"};
    private static final Map<String, String> SAVED_KEYS = Map.of(
            "XpTotal", "saved_xp_total", "XpLevel", "saved_xp_level", "Score", "saved_score",
            "foodLevel", "saved_food_level", "Health", "saved_health_points", "XpP", "saved_xp_progress",
            "foodSaturationLevel", "saved_saturation", "food_saturation", "saved_saturation");

    private final Path world;
    private final Set<String> details;
    private final Cache<Stats> stats = new Cache<>("stats", "stats", ".json", this::stats);
    private final Cache<Advancements> advancements = new Cache<>("advancements", "advancements", ".json", PlayerFiles::advancements);
    private final Cache<PlayerData> data = new Cache<>("data", "playerdata", ".dat", PlayerFiles::playerData);

    PlayerFiles(Path world) {
        this.world = world;
        this.details = java.util.Arrays.stream(System.getProperty("paper.metrics.players.details", "").split(","))
                .map(String::strip).filter(key -> key.matches("[a-z0-9_.-]{1,40}:[a-z0-9_./-]{1,100}"))
                .distinct().limit(32).collect(java.util.stream.Collectors.toUnmodifiableSet());
    }

    static Path storageRoot(Path worldPath) {
        // 26.4 uses dimension paths for Bukkit#getWorldPath, but player files remain at save root.
        Path normalized = worldPath.toAbsolutePath().normalize();
        return normalized.endsWith(Path.of("dimensions", "minecraft", "overworld"))
                ? normalized.getParent().getParent().getParent() : normalized;
    }

    record Detail(String action, String type, long value) {}
    record Stats(Map<String, Long> custom, Map<String, Long> actions, java.util.List<Detail> details) {}
    record Advancements(long all, long excludingRecipes) {}
    record PlayerData(String name, Map<String, Number> values) {}
    record Fingerprint(Path path, FileTime modified, long size, Object fileKey) {}
    record Entry<T>(Fingerprint fingerprint, T value, long timestamp, boolean failed) {}
    record Saved(Map<UUID, Entry<Stats>> stats, Map<UUID, Entry<Advancements>> advancements,
                 Map<UUID, Entry<PlayerData>> data, boolean truncated, int errors, int pending) {}
    @FunctionalInterface interface ReadFile<T> { T read(Path path) throws IOException; }

    Saved scan() {
        stats.scan();
        advancements.scan();
        data.scan();
        return new Saved(stats.snapshot(), advancements.snapshot(), data.snapshot(),
                stats.truncated || advancements.truncated || data.truncated,
                stats.errors + advancements.errors + data.errors,
                stats.pending + advancements.pending + data.pending);
    }

    private final class Cache<T> {
        private final String modern;
        private final String legacy;
        private final String extension;
        private final ReadFile<T> read;
        private Map<UUID, Entry<T>> entries = new LinkedHashMap<>();
        private boolean truncated;
        private int errors;
        private int pending;
        private int changed;

        Cache(String modern, String legacy, String extension, ReadFile<T> read) {
            this.modern = modern;
            this.legacy = legacy;
            this.extension = extension;
            this.read = read;
        }

        Map<UUID, Entry<T>> snapshot() { return Map.copyOf(entries); }

        void scan() {
            errors = 0;
            pending = 0;
            changed = 0;
            truncated = false;
            Path root = world.resolve("players");
            Path current = root.resolve(modern);
            Path old = world.resolve(legacy);
            var next = new LinkedHashMap<UUID, Entry<T>>();
            boolean complete = true;
            try {
                if (directoryExists(root)) complete = readDirectory(current, next);
            } catch (IOException e) {
                errors++;
                complete = false;
            }
            complete &= readDirectory(old, next);
            if (complete) entries = next;
            else {
                // Preserve previous values on a directory-level I/O error.
                for (var entry : next.entrySet()) {
                    if (entries.size() < MAX_PROFILES || entries.containsKey(entry.getKey())) {
                        entries.put(entry.getKey(), entry.getValue());
                    }
                }
            }
            errors += (int) entries.values().stream().filter(Entry::failed).count();
        }

        boolean readDirectory(Path dir, Map<UUID, Entry<T>> next) {
            try {
                if (!directoryExists(dir)) return true;
            } catch (IOException e) {
                errors++;
                return false;
            }
            try (var files = Files.newDirectoryStream(dir, "*" + extension)) {
                int examined = 0;
                for (Path file : files) {
                    if (Thread.currentThread().isInterrupted()) return false;
                    if (++examined > MAX_ENTRIES || next.size() >= MAX_PROFILES) {
                        truncated = true;
                        break;
                    }
                    String name = file.getFileName().toString();
                    UUID id;
                    try {
                        String token = name.substring(0, name.length() - extension.length());
                        id = UUID.fromString(token);
                        if (!token.equalsIgnoreCase(id.toString())) continue;
                    } catch (IllegalArgumentException ex) { continue; }
                    if (next.containsKey(id)) continue;
                    Entry<T> last = entries.get(id);
                    try {
                        var attrs = Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                        if (!attrs.isRegularFile()) {
                            next.put(id, bad(last, new Fingerprint(file, attrs.lastModifiedTime(), attrs.size(), attrs.fileKey())));
                            continue;
                        }
                        var stamp = new Fingerprint(file, attrs.lastModifiedTime(), attrs.size(), attrs.fileKey());
                        if (last != null && stamp.equals(last.fingerprint)) {
                            next.put(id, last);
                        } else if (changed >= MAX_CHANGED_PER_SCAN) {
                            pending++;
                            next.put(id, last == null ? new Entry<>(null, null, 0, false) : last);
                        } else {
                            changed++;
                            if (attrs.size() > (extension.equals(".dat") ? MAX_NBT_BYTES : MAX_JSON_BYTES)) {
                                next.put(id, bad(last, stamp));
                            } else {
                                try {
                                    next.put(id, new Entry<>(stamp, read.read(file), attrs.lastModifiedTime().toInstant().getEpochSecond(), false));
                                } catch (IOException | RuntimeException e) {
                                    next.put(id, bad(last, stamp));
                                }
                            }
                        }
                    } catch (IOException e) {
                        next.put(id, bad(last, null));
                    }
                }
                return true;
            } catch (IOException | java.nio.file.DirectoryIteratorException e) {
                errors++;
                return false;
            }
        }
    }

    private static boolean directoryExists(Path path) throws IOException {
        BasicFileAttributes attrs;
        try {
            attrs = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        } catch (java.nio.file.NoSuchFileException e) {
            return false;
        }
        if (!attrs.isDirectory()) throw new IOException("Player data path is not a directory: " + path);
        return true;
    }

    private static <T> Entry<T> bad(Entry<T> old, Fingerprint fingerprint) {
        // If migration changed the selected path, don't pretend the new file was read successfully.
        return new Entry<>(fingerprint, old == null ? null : old.value, old == null ? 0 : old.timestamp, true);
    }

    private static JsonObject json(Path path) throws IOException {
        try (var input = Files.newInputStream(path, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)) {
            byte[] bytes = input.readNBytes(MAX_JSON_BYTES + 1);
            if (bytes.length > MAX_JSON_BYTES) throw new IOException("JSON exceeds size limit");
            return JsonParser.parseString(new String(bytes, StandardCharsets.UTF_8)).getAsJsonObject();
        }
    }

    private Stats stats(Path path) throws IOException {
        JsonObject groups = json(path).getAsJsonObject("stats");
        if (groups == null) throw new IOException("Stats root missing");
        Map<String, Long> custom = new HashMap<>();
        JsonObject raw = groups.getAsJsonObject("minecraft:custom");
        if (raw != null) {
            for (var entry : raw.entrySet()) {
                if (custom.size() >= 160) break;
                String key = entry.getKey();
                if (!key.startsWith("minecraft:") || !key.substring(10).matches("[a-z0-9_]{1,70}")) continue;
                custom.put(key.substring(10), nonnegativeInteger(entry.getValue()));
            }
        }
        Map<String, Long> actions = new HashMap<>();
        var typed = new java.util.ArrayList<Detail>();
        for (String action : GROUPS) {
            JsonObject group = groups.getAsJsonObject("minecraft:" + action);
            if (group == null) continue;
            long sum = 0;
            for (var entry : group.entrySet()) {
                long n = nonnegativeInteger(entry.getValue());
                sum = Math.addExact(sum, n);
                if (details.contains(entry.getKey())) typed.add(new Detail(action, entry.getKey(), n));
            }
            actions.put(action, sum);
        }
        return new Stats(Map.copyOf(custom), Map.copyOf(actions), java.util.List.copyOf(typed));
    }

    private static long nonnegativeInteger(JsonElement value) throws IOException {
        if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber()) throw new IOException("Invalid stat");
        long n = value.getAsBigDecimal().longValueExact();
        if (n < 0) throw new IOException("Negative stat");
        return n;
    }

    private static Advancements advancements(Path path) throws IOException {
        long all = 0;
        long excludingRecipes = 0;
        for (var entry : json(path).entrySet()) {
            if (!entry.getValue().isJsonObject()) continue;
            JsonElement done = entry.getValue().getAsJsonObject().get("done");
            if (done == null || !done.isJsonPrimitive() || !done.getAsJsonPrimitive().isBoolean() || !done.getAsBoolean()) continue;
            all++;
            if (!entry.getKey().contains(":recipes/")) excludingRecipes++;
        }
        return new Advancements(all, excludingRecipes);
    }

    private static PlayerData playerData(Path path) throws IOException {
        try (var input = Files.newInputStream(path, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)) {
            var root = BinaryTagIO.reader(MAX_NBT_BYTES).read(input, BinaryTagIO.Compression.GZIP);
            var values = new HashMap<String, Number>();
            SAVED_KEYS.forEach((key, metric) -> {
                if (root.get(key) instanceof NumberBinaryTag value) values.put(metric, value.doubleValue());
            });
            String name = root.getCompound("bukkit").getString("lastKnownName", "");
            return new PlayerData(name.matches("[A-Za-z0-9_]{1,16}") ? name : "", Map.copyOf(values));
        }
    }
}
