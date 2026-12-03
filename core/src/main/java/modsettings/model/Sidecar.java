package modsettings.model;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A parsed, validated sidecar ({@code Settings/<Group>_<Name>.settings.json}, format 1). See
 * {@code docs/SIDECAR.md} and {@code schema/settings-sidecar.schema.json}.
 *
 * @param configGiven true when the sidecar named its {@code config}; {@code config} then holds it, else the default.
 *                    On Necesse it chooses the store: a JSON file when given, the mod's own settings object when not.
 * @param access      the top level's {@code access} (who sees the mod's settings), or null when not given
 * @param edit        the top level's {@code edit} (who changes them), or null when not given
 */
public record Sidecar(int format, String plugin, String title, String config, boolean configGiven, List<Section> sections, Map<String, KeySpec> keys,
                      Tier access, Tier edit) {
    public static final int FORMAT = 1;
    public static final String DEFAULT_CONFIG = "config.json";

    public record Section(String id, String label, String description, Tier access, Tier edit) {
        public Section(String id, String label, String description) {
            this(id, label, description, null, null);
        }

        public String displayLabel() {
            return label == null || label.isBlank() ? id : label;
        }
    }

    /** One key's entry. Every field is optional; {@code null} means "not given". */
    public record KeySpec(String label, String description, String section, ValueType type, Double min, Double max, Double step,
                          List<String> options, Map<String, String> optionLabels, Object defaultValue, Boolean restart, boolean hidden,
                          Tier access, Tier edit) {
        public static final KeySpec NONE = new KeySpec(null, null, null, null, null, null, null, null, Map.of(), null, null, false, null, null);
    }

    /**
     * Who sees and who changes a setting ({@code OP-ONLY.md}, section 2). {@code edit} is never below {@code access}:
     * {@link #of} raises it.
     */
    public record Tiers(Tier access, Tier edit) {
        /** The 1.0 behaviour: everyone sees, operators change. */
        public static final Tiers DEFAULT = new Tiers(Tier.EVERYONE, Tier.OPERATOR);
        public static final Tiers OPERATOR_ONLY = new Tiers(Tier.OPERATOR, Tier.OPERATOR);

        /** From the nearest explicit values (null: not given), with the defaults and {@code edit} raised to {@code access}. */
        public static Tiers of(Tier access, Tier edit) {
            Tier a = access == null ? Tier.EVERYONE : access;
            Tier e = edit == null ? Tier.OPERATOR : edit;
            return new Tiers(a, Tier.max(a, e));
        }

        /** Both raised to at least {@code floor} (the server owner's {@code Access}); never lowered. */
        public Tiers raise(Tier floor) {
            if (floor == null) return this;
            return new Tiers(Tier.max(access, floor), Tier.max(edit, floor));
        }

        public boolean visibleTo(Tier viewer) {
            return viewer.atLeast(access);
        }

        public boolean editableBy(Tier viewer) {
            return viewer.atLeast(edit);
        }
    }

    public Sidecar(int format, String plugin, String title, String config, boolean configGiven, List<Section> sections, Map<String, KeySpec> keys) {
        this(format, plugin, title, config, configGiven, sections, keys, null, null);
    }

    public KeySpec key(String key) {
        return keys.getOrDefault(key, KeySpec.NONE);
    }

    public Section section(String id) {
        for (Section s : sections) if (s.id().equals(id)) return s;
        return null;
    }

    /**
     * The tiers for a key, from the sidecar alone: the nearest explicit value wins, first the key's own entry, then the
     * entries of the objects it's inside (as {@code hidden} works), then its section, then the top level. Each field is
     * looked up on its own; the section is the first one given along the way.
     */
    public Tiers tiers(String key) {
        Tier a = null, e = null;
        String sectionId = null;
        for (String k = key; k != null; k = parent(k)) {
            KeySpec s = keys.get(k);
            if (s == null) continue;
            if (a == null) a = s.access();
            if (e == null) e = s.edit();
            if (sectionId == null) sectionId = s.section();
        }
        Section sec = sectionId == null ? null : section(sectionId);
        if (sec != null) {
            if (a == null) a = sec.access();
            if (e == null) e = sec.edit();
        }
        if (a == null) a = access;
        if (e == null) e = edit;
        return Tiers.of(a, e);
    }

    /** The whole mod's tiers (the top level's), for a mod with no keys to show. */
    public Tiers modTiers() {
        return Tiers.of(access, edit);
    }

    private static String parent(String key) {
        int dot = key.lastIndexOf('.');
        return dot > 0 ? key.substring(0, dot) : null;
    }

    /** An empty sidecar (no labels): what a mod without one gets. */
    public static Sidecar none(String plugin) {
        return new Sidecar(FORMAT, plugin, null, DEFAULT_CONFIG, false, List.of(), new LinkedHashMap<>(), null, null);
    }
}
