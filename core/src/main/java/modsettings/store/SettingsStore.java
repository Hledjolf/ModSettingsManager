package modsettings.store;

import java.util.List;
import modsettings.model.Changes;

/**
 * Where one mod's settings are read from and applied to (CORE.md, section 2). The controller works only
 * through this interface: a JSON file ({@link JsonFileStore}), or a game's own settings object (an adapter's).
 */
public interface SettingsStore {
    /** The mod's settings now, in the mod's own order. */
    StoreRead read();

    /** Applies values that have already passed validation. Never throws; problems come back as outcomes. */
    StoreResult apply(List<Changes.Change> changes);

    /** Where the settings live, for the log and the window ("...\config.json", "examplemod.cfg"). */
    String location();

    /** True when a value written now could be overwritten by the mod later without anyone seeing it, so the put-back check applies. */
    boolean needsPutBackCheck();

    /** True when the settings exist now (a file is there, or the game holds an object), so the mod is listed without a sidecar. */
    boolean present();

    /** The last part of {@link #location()}, for short messages ("Saved 1 change to config.json."). */
    default String locationName() {
        String l = location();
        int cut = Math.max(l.lastIndexOf('/'), l.lastIndexOf('\\'));
        return cut < 0 ? l : l.substring(cut + 1);
    }
}
