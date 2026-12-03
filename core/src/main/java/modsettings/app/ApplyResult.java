package modsettings.app;

import java.util.List;
import java.util.Map;
import java.util.Set;
import modsettings.model.Changes;

/**
 * What happened on Apply.
 *
 * @param errors        validation problems (status INVALID), one per bad value
 * @param changes       the keys the store applied (APPLIED or ADJUSTED), with the value kept as the new value
 * @param restartKeys   the applied keys that take effect only after a restart
 * @param failedKeys    the keys that didn't take: the store refused them, or the mod's hook threw on them
 * @param adjusted      keys the mod kept a different value for, with the value it kept
 * @param storeFailures keys the store refused, with the reason (not saved)
 */
public record ApplyResult(Status status, String message, List<String> errors, List<Changes.Change> changes,
                          Set<String> restartKeys, Set<String> failedKeys, Changes.HookOutcome hook,
                          Map<String, Object> adjusted, Map<String, String> storeFailures) {
    public enum Status {
        /** The player may not change settings. Nothing was written. */
        REFUSED,
        /** A value failed validation. Nothing was written. */
        INVALID,
        /** No value differs from the store. Nothing was written. */
        NOTHING,
        /** The store applied at least one key. */
        WRITTEN,
        /** Reading or writing failed, or the store refused every key. */
        FAILED
    }

    public ApplyResult(Status status, String message, List<String> errors, List<Changes.Change> changes,
                       Set<String> restartKeys, Set<String> failedKeys, Changes.HookOutcome hook) {
        this(status, message, errors, changes, restartKeys, failedKeys, hook, Map.of(), Map.of());
    }

    public boolean written() {
        return status == Status.WRITTEN;
    }

    static ApplyResult of(Status s, String message) {
        return new ApplyResult(s, message, List.of(), List.of(), Set.of(), Set.of(), null);
    }
}
