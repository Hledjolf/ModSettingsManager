package modsettings.app;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import modsettings.model.Changes.HookOutcome;
import modsettings.model.Sidecar;
import modsettings.model.Tier;
import modsettings.store.SettingsStore;

/**
 * What the controller needs from the game. Each game's adapter implements it; tests use a fake.
 */
public interface Platform {
    /**
     * One loaded mod (CORE.md, section 3).
     *
     * @param id          the game's own id, verbatim ({@code Group:Name} on Hytale, a bare id on Necesse)
     * @param fileStem    the id made safe for file names
     * @param name        the mod's own name, as the game reports it
     * @param displayName the name to show when the sidecar has no {@code title}
     * @param sidecars    candidate sidecar texts, best first; the core parses the first
     * @param hasSettings the mod has something to show without a sidecar (the store may also say so)
     */
    record PluginInfo(String id, String fileStem, String name, String displayName, String version, String description,
                      List<SidecarText> sidecars, boolean hasSettings) {}

    /** A sidecar's text and where it came from (a path, or {@code jar!/entry}). */
    record SidecarText(String text, String source) {}

    List<PluginInfo> plugins();

    /** The mod's settings store, given its accepted sidecar ({@link Sidecar#none} if none), or null if it has none. */
    SettingsStore storeFor(PluginInfo plugin, Sidecar sidecar);

    /**
     * The player's tier ({@code OP-ONLY.md}, section 1), asked once per request. Hytale: operator with
     * {@code modsettings.edit} (operators hold every node) or as the singleplayer owner, moderator with
     * {@code modsettings.moderator}. Necesse: from {@code PermissionLevel}. The console is never asked: it is an operator.
     */
    Tier tierOf(UUID player);

    /** True if the mod has {@code public boolean onSettingsChanged(Map<String, Object>)} where this game looks for it. */
    boolean hasHook(String pluginId);

    /**
     * Calls the mod's hook. Completes with {@link HookOutcome#MISSING} if there is no hook, never exceptionally.
     */
    CompletableFuture<HookOutcome> callHook(String pluginId, Map<String, Object> changed);

    /** Sends a chat line to every online player at tier {@code atLeast} or above. */
    void tell(Tier atLeast, String message);

    /**
     * When a restart change takes effect, as a phrase that follows "takes effect" (for example "after you restart
     * Necesse"), or null for the default wording. Necesse's client needs it: leaving a world doesn't reload mod
     * settings, only restarting the game does.
     */
    default String restartWhen() {
        return null;
    }

    /** An optional line the window shows above the settings (Necesse: a guest on someone else's server), or null. */
    default String windowNote() {
        return null;
    }

    void info(String message);

    void warn(String message);
}
