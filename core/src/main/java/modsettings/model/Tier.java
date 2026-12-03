package modsettings.model;

import java.util.Locale;

/**
 * Who someone is, for settings: everyone &lt; moderator &lt; operator. A person
 * is at the highest tier they qualify for; the console is always an operator. A setting's {@code access} is the tier
 * that sees it, and its {@code edit} the tier that changes it.
 */
public enum Tier {
    EVERYONE("everyone"),
    MODERATOR("moderator"),
    OPERATOR("operator");

    /** As written in sidecars, config files and commands. */
    public final String id;

    Tier(String id) {
        this.id = id;
    }

    /** The tier named {@code s} (ignoring case), or null. */
    public static Tier of(String s) {
        if (s == null) return null;
        String t = s.trim().toLowerCase(Locale.ROOT);
        for (Tier x : values()) if (x.id.equals(t)) return x;
        return null;
    }

    public boolean atLeast(Tier other) {
        return compareTo(other) >= 0;
    }

    public static Tier max(Tier a, Tier b) {
        if (a == null) return b;
        if (b == null) return a;
        return a.compareTo(b) >= 0 ? a : b;
    }
}
