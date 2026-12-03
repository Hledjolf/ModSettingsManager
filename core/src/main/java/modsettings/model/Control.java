package modsettings.model;

import java.util.List;

/**
 * One row of the settings window: a config key with the control chosen for it.
 *
 * @param key         dotted key path into the config
 * @param label       what the row shows (sidecar label, else the key made readable)
 * @param description tooltip text, may be null
 * @param sectionId   the sidecar section, or null for the unsectioned group
 * @param kind        the control
 * @param options     dropdown entries for {@link Kind#ENUM}: the values
 * @param optionLabels value to the name the dropdown shows, for the options that have one ({@code CORE.md}, 9.5)
 * @param defaultValue the sidecar default, or null
 * @param restart     the sidecar's {@code restart} flag, null when not given
 * @param value       the current value in the file (the default if {@code inFile} is false)
 * @param inFile      false when the key is only in the sidecar
 * @param note        a short explanation shown on the row (for example why it is read-only), or null
 */
public record Control(String key, String label, String description, String sectionId, Kind kind, Double min, Double max, Double step,
                      List<String> options, java.util.Map<String, String> optionLabels, Object defaultValue, Boolean restart, Object value,
                      boolean inFile, String note) {
    /** {@link #LIST}: a list of strings, shown read-only and changed with {@code /modsettings add} and {@code remove}. */
    public enum Kind { BOOL, INT, FLOAT, ENUM, STRING, READONLY, LIST }

    /** Has a control in the window. A {@link Kind#LIST} has none: it's changed by command. */
    public boolean editable() {
        return kind != Kind.READONLY && kind != Kind.LIST;
    }

    /** The option's display name, or the value itself when it has none. */
    public String optionLabel(String value) {
        String l = optionLabels == null ? null : optionLabels.get(value);
        return l == null ? value : l;
    }

    /** {@code wall (Wall calendar)}, or the value alone when it has no label. */
    public String optionText(String value) {
        String l = optionLabels == null ? null : optionLabels.get(value);
        return l == null ? value : value + " (" + l + ")";
    }

    /** The value matching {@code typed}: an option's value exactly, else one option's label ignoring case. Null if none. */
    public String optionFor(String typed) {
        if (options == null || typed == null) return null;
        if (options.contains(typed)) return typed;
        String hit = null;
        for (String v : options) {
            String l = optionLabels == null ? null : optionLabels.get(v);
            if (l != null && l.equalsIgnoreCase(typed.trim())) {
                if (hit != null && !hit.equals(v)) return null;
                hit = v;
            }
        }
        return hit;
    }

    public boolean hasDefault() {
        return defaultValue != null && editable();
    }

    /** The hint shown after the control: range, step, default, restart. */
    public String hint() {
        StringBuilder b = new StringBuilder();
        if (min != null && max != null) b.append(num(min)).append(" to ").append(num(max));
        else if (min != null) b.append("at least ").append(num(min));
        else if (max != null) b.append("at most ").append(num(max));
        if (step != null && kind != Kind.BOOL) append(b, "step " + num(step));
        if (Boolean.TRUE.equals(restart)) append(b, "restart");
        if (note != null) append(b, note);
        return b.toString();
    }

    private static void append(StringBuilder b, String s) {
        if (!b.isEmpty()) b.append(", ");
        b.append(s);
    }

    static String num(double d) {
        return d == Math.rint(d) && Math.abs(d) < 1e15 ? Long.toString((long) d) : Double.toString(d);
    }
}
