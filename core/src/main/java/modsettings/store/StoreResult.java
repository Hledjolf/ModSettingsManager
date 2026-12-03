package modsettings.store;

import java.util.Map;

/**
 * What {@link SettingsStore#apply} did. {@code outcomes}: one per changed key. {@code before}: each changed
 * key's value just before the apply (absent when the key didn't exist), for the change log. {@code error}: the
 * whole apply failed before anything changed (the file couldn't be read or written); then {@code outcomes} is empty.
 */
public record StoreResult(Map<String, KeyOutcome> outcomes, Map<String, Object> before, String error) {
    public static StoreResult failed(String error) {
        return new StoreResult(Map.of(), Map.of(), error);
    }
}
