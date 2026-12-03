package modsettings.store;

import java.util.List;
import modsettings.model.ValueType;

/**
 * What a store knows about one key that its value doesn't show (CORE.md, 2.2): Necesse's field types, enum
 * constants and defaults, for example. A sidecar entry always wins over a hint. Any part may be null.
 *
 * @param readOnly the store can't write this key (Necesse: a {@code SaveData} array, until lists come to Necesse),
 *                 so it's shown read-only whatever its value looks like
 */
public record KeyHint(ValueType type, Object defaultValue, List<String> options, Double min, Double max, boolean readOnly) {
    public static final KeyHint NONE = new KeyHint(null, null, null, null, null, false);

    public KeyHint(ValueType type, Object defaultValue, List<String> options, Double min, Double max) {
        this(type, defaultValue, options, min, max, false);
    }
}
