package modsettings.store;

import java.util.Map;

/**
 * A store's settings as read just now. {@code error} is set (and {@code values} empty) when they can't be
 * read. {@code indent} matters to the JSON store only; {@code hints} may be empty, never null.
 */
public record StoreRead(Map<String, Object> values, String indent, Map<String, KeyHint> hints, String error) {
    public static StoreRead failed(String error) {
        return new StoreRead(Map.of(), "  ", Map.of(), error);
    }

    public KeyHint hint(String key) {
        KeyHint h = hints.get(key);
        return h == null ? KeyHint.NONE : h;
    }
}
