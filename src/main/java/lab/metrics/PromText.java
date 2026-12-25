package lab.metrics;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

/** A family is rendered in one contiguous group with exactly one TYPE line. */
final class PromText {
    private record Family(String type, StringBuilder samples) {}
    private final Map<String, Family> families = new LinkedHashMap<>();

    void gauge(String name, Number value, String... labels) { sample(name, "gauge", value, labels); }
    void counter(String name, Number value, String... labels) { sample(name, "counter", value, labels); }

    private void sample(String name, String type, Number value, String[] labels) {
        if (!Double.isFinite(value.doubleValue())) return;
        var family = families.computeIfAbsent(name, ignored -> new Family(type, new StringBuilder()));
        if (!family.type.equals(type)) throw new IllegalStateException("Conflicting metric types: " + name);
        var out = family.samples.append(name);
        if (labels.length > 0) {
            out.append('{');
            for (int i = 0; i < labels.length; i += 2) {
                if (i > 0) out.append(',');
                out.append(labels[i]).append("=\"").append(escape(labels[i + 1])).append('"');
            }
            out.append('}');
        }
        out.append(' ').append(value).append('\n');
    }

    private static String escape(String text) {
        return text.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n");
    }

    byte[] encode() {
        var result = new StringBuilder();
        families.forEach((name, family) -> result.append("# TYPE ").append(name).append(' ')
                .append(family.type).append('\n').append(family.samples));
        return result.toString().getBytes(StandardCharsets.UTF_8);
    }
}
