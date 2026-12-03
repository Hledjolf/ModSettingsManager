package modsettings.model;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import modsettings.json.Json;
import modsettings.model.Control.Kind;
import modsettings.store.KeyHint;

/**
 * Chooses a control for every key of a config, using the sidecar where it has an entry:
 *
 * <table>
 *   <tr><th>Value</th><th>Control</th></tr>
 *   <tr><td>true / false</td><td>checkbox</td></tr>
 *   <tr><td>whole number</td><td>integer field</td></tr>
 *   <tr><td>number with a fraction</td><td>number field</td></tr>
 *   <tr><td>string</td><td>text field (a dropdown when the sidecar gives options)</td></tr>
 *   <tr><td>list, object, null</td><td>read-only</td></tr>
 * </table>
 *
 * A nested object is one read-only row unless the sidecar names a dotted key inside it; then each of its
 * values gets its own row. Hidden keys (and everything under a hidden object) are left out. Keys only in
 * the sidecar are shown when they have a default.
 *
 * <p>A store may add a {@link KeyHint} per key (Necesse: the field's type, an enum's constants, the default).
 * Each part of a control comes from the first source that has it: the sidecar, then the hint, then the value.
 */
public final class ControlInference {
    private ControlInference() {}

    /** A titled group of rows. {@code id} is null for the unsectioned group; {@code title} is null when it has no header. */
    public record Group(String id, String title, String description, List<Control> controls) {}

    public static final String OTHER_TITLE = "Other";

    public static List<Group> layout(Map<String, Object> config, Sidecar sidecar) {
        return layout(config, sidecar, Map.of());
    }

    public static List<Group> layout(Map<String, Object> config, Sidecar sidecar, Map<String, KeyHint> hints) {
        List<Control> controls = controls(config, sidecar, hints);
        List<Group> groups = new ArrayList<>();
        Set<String> known = new LinkedHashSet<>();
        for (Sidecar.Section s : sidecar.sections()) {
            known.add(s.id());
            List<Control> in = controls.stream().filter(c -> s.id().equals(c.sectionId())).toList();
            if (!in.isEmpty()) groups.add(new Group(s.id(), s.displayLabel(), s.description(), in));
        }
        List<Control> rest = controls.stream().filter(c -> c.sectionId() == null || !known.contains(c.sectionId())).toList();
        if (!rest.isEmpty()) groups.add(new Group(null, groups.isEmpty() ? null : OTHER_TITLE, null, rest));
        return groups;
    }

    /** All visible controls: sidecar-declared keys in sidecar order, then the rest in file order. */
    public static List<Control> controls(Map<String, Object> config, Sidecar sidecar) {
        return controls(config, sidecar, Map.of());
    }

    public static List<Control> controls(Map<String, Object> config, Sidecar sidecar, Map<String, KeyHint> hints) {
        Map<String, Boolean> candidates = new LinkedHashMap<>(); // key -> in file
        for (var e : config.entrySet()) {
            String top = e.getKey();
            if (e.getValue() instanceof Map<?, ?> m && !m.isEmpty() && sidecarReachesInto(config, sidecar, top)) {
                @SuppressWarnings("unchecked")
                Map<String, Object> child = (Map<String, Object>) m;
                for (String leaf : KeyPath.leaves(child, top)) candidates.put(leaf, true);
            } else {
                candidates.put(top, true);
            }
        }
        for (var e : sidecar.keys().entrySet()) {
            // A list key that isn't in the file yet counts as an empty list (CORE.md, 9.6).
            boolean shownMissing = e.getValue().defaultValue() != null || e.getValue().type() == ValueType.LIST;
            if (!KeyPath.has(config, e.getKey()) && shownMissing) candidates.putIfAbsent(e.getKey(), false);
        }

        List<Control> declared = new ArrayList<>();
        for (String key : sidecar.keys().keySet()) {
            if (candidates.containsKey(key) && !hidden(sidecar, key)) declared.add(control(config, sidecar, key, candidates.get(key), hintOf(hints, key)));
        }
        List<Control> out = new ArrayList<>(declared);
        for (var c : candidates.entrySet()) {
            if (sidecar.keys().containsKey(c.getKey()) || hidden(sidecar, c.getKey())) continue;
            out.add(control(config, sidecar, c.getKey(), c.getValue(), hintOf(hints, c.getKey())));
        }
        return out;
    }

    private static boolean sidecarReachesInto(Map<String, Object> config, Sidecar sidecar, String top) {
        for (String k : sidecar.keys().keySet()) {
            if (k.startsWith(top + ".") && KeyPath.topKey(config, k).equals(top)) return true;
        }
        return false;
    }

    /** Hidden ({@code hidden: true}, from everyone) by its own entry or by a hidden parent object. */
    public static boolean isHidden(Sidecar sidecar, String key) {
        return hidden(sidecar, key);
    }

    static boolean hidden(Sidecar sidecar, String key) {
        if (sidecar.key(key).hidden()) return true;
        int dot = key.lastIndexOf('.');
        while (dot > 0) {
            if (sidecar.key(key.substring(0, dot)).hidden()) return true;
            dot = key.lastIndexOf('.', dot - 1);
        }
        return false;
    }

    private static KeyHint hintOf(Map<String, KeyHint> hints, String key) {
        KeyHint h = hints == null ? null : hints.get(key);
        return h == null ? KeyHint.NONE : h;
    }

    public static Control control(Map<String, Object> config, Sidecar sidecar, String key, boolean inFile) {
        return control(config, sidecar, key, inFile, KeyHint.NONE);
    }

    public static Control control(Map<String, Object> config, Sidecar sidecar, String key, boolean inFile, KeyHint hint) {
        Sidecar.KeySpec spec = sidecar.key(key);
        Optional<Object> found = KeyPath.get(config, key);
        Object defaultValue = spec.defaultValue() != null ? spec.defaultValue() : hint.defaultValue();
        List<String> specOptions = spec.options() != null ? spec.options() : hint.options();
        Double min = spec.min() != null ? spec.min() : hint.min();
        Double max = spec.max() != null ? spec.max() : hint.max();
        ValueType declared = spec.type() != null ? spec.type() : hint.type();
        Object value = inFile ? found.orElse(null) : defaultValue != null ? defaultValue : declared == ValueType.LIST ? List.of() : null;
        String label = spec.label() != null && !spec.label().isBlank() ? spec.label() : humanize(key);
        String note = inFile ? null : "not in the file yet";
        Kind kind;
        List<String> options = null;
        ValueType type = declared;
        if (hint.readOnly()) {
            kind = Kind.READONLY;
        } else if (type == null) {
            kind = inferred(value);
        } else {
            kind = switch (type) {
                case BOOL -> Kind.BOOL;
                case INT -> Kind.INT;
                case FLOAT -> Kind.FLOAT;
                case ENUM -> Kind.ENUM;
                case STRING -> Kind.STRING;
                case LIST -> Kind.LIST;
            };
            // A value of the wrong type still gets the declared control, so it can be fixed.
            boolean fits = switch (type) {
                case BOOL -> value instanceof Boolean;
                case INT -> value instanceof Long || value instanceof Integer || value instanceof Double d && d == Math.rint(d) && !d.isInfinite();
                case FLOAT -> value instanceof Number;
                case ENUM, STRING -> value instanceof String;
                case LIST -> isStringList(value);
            };
            if (!fits) note = "the file holds " + Json.write(value) + ", not " + type.described() + "; fix this value";
        }
        if (kind == Kind.ENUM) {
            options = new ArrayList<>(specOptions == null ? List.of() : specOptions);
            if (value instanceof String s && !options.contains(s)) {
                options.add(0, s);
                note = "current value is not one of the options";
            }
        }
        if (kind == Kind.LIST) note = note == null ? LIST_HINT : LIST_HINT + "; " + note;
        if (kind == Kind.READONLY && note == null) note = value instanceof List ? "list, edit the file" : value instanceof Map ? "object, edit the file" : null;
        boolean numeric = kind == Kind.INT || kind == Kind.FLOAT;
        return new Control(key, label, spec.description(), spec.section(), kind,
            numeric ? min : null, numeric ? max : null, numeric ? spec.step() : null,
            options == null ? null : List.copyOf(options), spec.optionLabels() == null ? Map.of() : spec.optionLabels(),
            kind == Kind.READONLY ? null : defaultValue, spec.restart(), value, inFile, note);
    }

    /** The window's hint on a list row. */
    public static final String LIST_HINT = "Change with /modsettings add or remove.";

    /** A list whose items are all strings. */
    public static boolean isStringList(Object value) {
        return value instanceof List<?> l && l.stream().allMatch(x -> x instanceof String);
    }

    static Kind inferred(Object value) {
        // A non-empty list of strings is a list setting (CORE.md, 9.6); an empty one needs the sidecar's "type": "list".
        if (value instanceof List<?> l && !l.isEmpty() && isStringList(l)) return Kind.LIST;
        if (value instanceof Boolean) return Kind.BOOL;
        if (value instanceof Long || value instanceof Integer) return Kind.INT;
        if (value instanceof Number) return Kind.FLOAT;
        if (value instanceof String) return Kind.STRING;
        return Kind.READONLY;
    }

    /** {@code "DaySeconds"} becomes "Day Seconds", {@code "Seeder.cell_size"} becomes "Seeder / Cell Size". */
    public static String humanize(String key) {
        List<String> parts = new ArrayList<>();
        for (String seg : key.split("\\.")) parts.add(words(seg));
        return String.join(" / ", parts);
    }

    private static String words(String s) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '_' || c == '-') {
                if (!b.isEmpty() && b.charAt(b.length() - 1) != ' ') b.append(' ');
                continue;
            }
            boolean boundary = i > 0 && Character.isUpperCase(c)
                && (Character.isLowerCase(s.charAt(i - 1)) || Character.isDigit(s.charAt(i - 1))
                    || i + 1 < s.length() && Character.isLowerCase(s.charAt(i + 1)) && Character.isUpperCase(s.charAt(i - 1)));
            if (boundary && !b.isEmpty() && b.charAt(b.length() - 1) != ' ') b.append(' ');
            boolean wordStart = b.isEmpty() || b.charAt(b.length() - 1) == ' ';
            b.append(wordStart ? Character.toUpperCase(c) : c);
        }
        return b.toString().trim();
    }
}
