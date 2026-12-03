package modsettings.store;

/** APPLIED: kept as sent. ADJUSTED: the mod kept {@code kept} instead. FAILED: not applied; {@code reason} says why. */
public record KeyOutcome(Kind kind, Object kept, String reason) {
    public enum Kind { APPLIED, ADJUSTED, FAILED }

    public static KeyOutcome applied(Object value) {
        return new KeyOutcome(Kind.APPLIED, value, null);
    }

    public static KeyOutcome adjusted(Object kept) {
        return new KeyOutcome(Kind.ADJUSTED, kept, null);
    }

    public static KeyOutcome failed(String reason) {
        return new KeyOutcome(Kind.FAILED, null, reason);
    }
}
