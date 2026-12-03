package modsettings.app;

import java.util.List;
import java.util.Map;
import modsettings.model.Control;
import modsettings.model.ControlInference;
import modsettings.model.Sidecar.Tiers;
import modsettings.model.Tier;

/**
 * A mod's settings as read from its store just now, as one viewer may see them: keys below the viewer's tier are
 * already left out ({@code OP-ONLY.md}, section 4). {@code error} is set (and the lists are empty) when they can't be
 * read: no config file yet, not valid JSON.
 *
 * @param viewer the tier the view was made for
 * @param tiers  each shown key's tiers (with the server owner's {@code Access} applied)
 */
public record ModView(ModEntry mod, Map<String, Object> config, String indent, List<ControlInference.Group> groups, List<Control> controls, String error,
                      Tier viewer, Map<String, Tiers> tiers) {
    public Control control(String key) {
        for (Control c : controls) if (c.key().equals(key)) return c;
        return null;
    }

    /** The key's tiers; the 1.0 default for a key the view doesn't know. */
    public Tiers tiers(String key) {
        Tiers t = tiers.get(key);
        return t == null ? Tiers.DEFAULT : t;
    }

    /** True when the viewer may change this shown, editable key. */
    public boolean canChange(String key) {
        Control c = control(key);
        return c != null && c.editable() && tiers(key).editableBy(viewer);
    }

    /** True when the viewer may change at least one shown key. */
    public boolean canChangeAny() {
        for (Control c : controls) if (canChange(c.key())) return true;
        return false;
    }
}
