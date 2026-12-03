package modsettings.app;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import modsettings.model.Tier;

/**
 * The server owner's controls in Mod Settings Manager's own settings ({@code OP-ONLY.md}, section 3):
 * {@code Access}, a floor per mod or per key that only raises, and {@code WindowFor}, the tier below which
 * the window and every {@code /modsettings} subcommand are closed.
 *
 * @param entries  entry to tier, in the file's order; an entry is a mod id, or {@code <mod id>/<key>} with the id
 *                 running to the last {@code /} ({@code MOD-FOLDER-STANDARD.md}, "Mod ids", rule 5)
 * @param windowFor who may use Mod Settings Manager at all
 */
public record AccessRules(Map<String, Tier> entries, Tier windowFor) {
    public static final AccessRules NONE = new AccessRules(Map.of(), Tier.EVERYONE);

    /** One {@code Access} entry, split into its mod id and key (null for the whole mod). */
    public record Entry(String modId, String key) {
        public static Entry parse(String entry) {
            int slash = entry.lastIndexOf('/');
            if (slash < 0) return new Entry(entry, null);
            return new Entry(entry.substring(0, slash), entry.substring(slash + 1));
        }
    }

    /**
     * Reads the two settings from MSM's config. Unknown tiers, and {@code everyone} (which can't raise anything),
     * are left out with a problem line each.
     */
    public static AccessRules from(Object access, Object windowFor, List<String> problems) {
        Map<String, Tier> entries = new LinkedHashMap<>();
        if (access instanceof Map<?, ?> m) {
            for (var e : m.entrySet()) {
                String entry = String.valueOf(e.getKey());
                Tier t = e.getValue() instanceof String s ? Tier.of(s) : null;
                if (t == null || t == Tier.EVERYONE || entry.isBlank() || entry.endsWith("/") || entry.startsWith("/")) {
                    problems.add(OwnConfig.ACCESS + ": entry \"" + entry + "\" = " + modsettings.json.Json.write(e.getValue())
                        + " is ignored; an entry is a mod id or <mod id>/<key>, and its value \"moderator\" or \"operator\"");
                    continue;
                }
                entries.put(entry, t);
            }
        } else if (access != null) {
            problems.add(OwnConfig.ACCESS + " is not an object; ignored");
        }
        Tier wf = windowFor instanceof String s ? Tier.of(s) : null;
        if (wf == null) {
            if (windowFor != null) problems.add(OwnConfig.WINDOW_FOR + " = " + modsettings.json.Json.write(windowFor) + " is not everyone, moderator or operator; using everyone");
            wf = Tier.EVERYONE;
        }
        return new AccessRules(java.util.Collections.unmodifiableMap(entries), wf);
    }

    /**
     * The floor for one key of a mod: the highest of the whole-mod entry and every entry for the key or an object
     * it's inside. Null when no entry applies. Ids and keys are compared exactly.
     */
    public Tier floor(String modId, String key) {
        Tier floor = null;
        for (var e : entries.entrySet()) {
            Entry en = Entry.parse(e.getKey());
            if (!en.modId().equals(modId)) continue;
            if (en.key() == null || key != null && (key.equals(en.key()) || key.startsWith(en.key() + "."))) floor = Tier.max(floor, e.getValue());
        }
        return floor;
    }

    /** The whole mod's floor (its own entry), or null. */
    public Tier modFloor(String modId) {
        return entries.get(modId);
    }

    /** "  <entry>  operator" lines, for {@code /modsettings access}. */
    public List<String> describe() {
        List<String> out = new ArrayList<>();
        for (var e : entries.entrySet()) out.add("  " + e.getKey() + "  " + e.getValue().id);
        return out;
    }
}
