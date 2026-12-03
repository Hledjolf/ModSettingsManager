package modsettings.app;

import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Predicate;
import modsettings.model.Sidecar;
import modsettings.store.JsonFileStore;
import modsettings.store.SettingsStore;

/**
 * A mod with settings the window can show.
 *
 * @param fallbackName   the adapter's display name, used when the sidecar has no {@code title}
 * @param store          where its settings are read and applied
 * @param sidecar        the sidecar in use ({@link Sidecar#none} when there is none or it was rejected)
 * @param sidecarSource  where the sidecar came from, or null
 * @param sidecarErrors  why a sidecar was rejected (empty when it was accepted or absent)
 * @param searchBase     lower-case text the search box matches for everyone: the names and the id
 * @param searchKeys     each key found at discovery, in order, with the lower-case text it adds to the search (the key
 *                       and its label). A key is matched only for someone who can see it ({@code OP-ONLY.md}, section 4).
 */
public record ModEntry(String id, String name, String fallbackName, String version, String description, SettingsStore store,
                       Sidecar sidecar, String sidecarSource, List<String> sidecarErrors, List<String> sidecarWarnings,
                       boolean hasHook, String searchBase, Map<String, String> searchKeys) {
    /** The name to show people: the sidecar's {@code title}, else the adapter's name for the mod. */
    public String displayName() {
        String t = sidecar == null ? null : sidecar.title();
        return t != null ? t : fallbackName;
    }

    /** Where its settings live, for people. */
    public String location() {
        return store.location();
    }

    /** The JSON file, when the store is one; null for a game's own settings object. */
    public Path configFile() {
        return store instanceof JsonFileStore j ? j.file() : null;
    }

    public boolean hasSidecar() {
        return sidecarSource != null && sidecarErrors.isEmpty();
    }

    public boolean sidecarRejected() {
        return !sidecarErrors.isEmpty();
    }

    /** Case-insensitive match on the names, the id, and the keys and labels of all its settings. */
    public boolean matches(String query) {
        return matches(query, k -> true);
    }

    /** As {@link #matches(String)}, counting only the keys {@code visible} accepts. */
    public boolean matches(String query, Predicate<String> visible) {
        if (query == null || query.isBlank()) return true;
        StringBuilder text = new StringBuilder(searchBase);
        for (var e : searchKeys.entrySet()) if (visible.test(e.getKey())) text.append(' ').append(e.getValue());
        String all = text.toString();
        String q = query.trim().toLowerCase(Locale.ROOT);
        for (String part : q.split("\\s+")) if (!all.contains(part)) return false;
        return true;
    }
}
