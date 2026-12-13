package modsettings.adapter;

import com.hypixel.hytale.codec.builder.BuilderCodec;
import com.hypixel.hytale.component.Ref;
import com.hypixel.hytale.component.Store;
import com.hypixel.hytale.logger.HytaleLogger;
import com.hypixel.hytale.protocol.packets.interface_.CustomPage;
import com.hypixel.hytale.protocol.packets.interface_.CustomPageLifetime;
import com.hypixel.hytale.server.core.entity.entities.Player;
import com.hypixel.hytale.server.core.entity.entities.player.pages.InteractiveCustomUIPage;
import com.hypixel.hytale.server.core.entity.entities.player.pages.PageManager;
import com.hypixel.hytale.server.core.ui.builder.UICommandBuilder;
import com.hypixel.hytale.server.core.ui.builder.UIEventBuilder;
import com.hypixel.hytale.server.core.universe.PlayerRef;
import com.hypixel.hytale.server.core.universe.world.World;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;
import com.hypixel.hytale.server.core.HytaleServer;
import java.util.LinkedHashMap;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.Map;
import java.util.function.Supplier;
import modsettings.json.Json;
import modsettings.ui.SettingsWindow;
import modsettings.ui.UiOps;

/**
 * The settings window as a raw {@code .ui} page. All state and layout live in {@link SettingsWindow}; this
 * class only builds the page, decodes the client's events and sends the window's updates.
 */
public final class SettingsPage extends InteractiveCustomUIPage<SettingsPage.NoEvent> {
    /** Events are decoded from the raw JSON, so the typed codec is never used. */
    public static final class NoEvent {
        static final BuilderCodec<NoEvent> CODEC = BuilderCodec.builder(NoEvent.class, NoEvent::new).build();
    }

    static final long SEARCH_DELAY_MS = 300;

    private final SettingsWindow window;
    private final HytaleLogger logger;
    private volatile ScheduledFuture<?> pendingSearch;
    private volatile boolean closed;

    public SettingsPage(PlayerRef player, SettingsWindow window, HytaleLogger logger) {
        super(player, CustomPageLifetime.CanDismiss, NoEvent.CODEC);
        this.window = window;
        this.logger = logger;
    }

    /** Opens the page for a player, on the player's world thread. Returns false if the player is not in a world. */
    public static boolean open(PlayerRef player, SettingsWindow window, HytaleLogger logger) {
        Ref<EntityStore> ref = player.getReference();
        if (ref == null || !ref.isValid()) return false;
        World world = ref.getStore().getExternalData().getWorld();
        Runnable r = () -> {
            Ref<EntityStore> now = player.getReference();
            if (now == null || !now.isValid()) return;
            Store<EntityStore> store = now.getStore();
            Player p = store.getComponent(now, Player.getComponentType());
            if (p != null) p.getPageManager().openCustomPage(now, store, new SettingsPage(player, window, logger));
        };
        if (world.isInThread()) r.run();
        else world.execute(r);
        return true;
    }

    @Override
    public void build(Ref<EntityStore> ref, UICommandBuilder cmd, UIEventBuilder events, Store<EntityStore> store) {
        cmd.append(SettingsWindow.DOC);
        UiTranslate.into(window.open(), cmd, events);
    }

    @Override
    public void handleDataEvent(Ref<EntityStore> ref, Store<EntityStore> store, String rawData) {
        Map<String, Object> data;
        try {
            data = new LinkedHashMap<>(Json.parseObject(rawData));
        } catch (RuntimeException bad) {
            logger.atWarning().log("[ModSettingsManager] undecodable page event %s", rawData);
            return;
        }
        Object action = data.remove("Action");
        if ("search".equals(action)) {
            // Each keystroke sends an event, and every page update must be acknowledged before the client
            // sends the next one. Redraw the list once typing pauses, so keystrokes are not dropped.
            window.onEvent("search", data);
            ScheduledFuture<?> old = pendingSearch;
            if (old != null) old.cancel(false);
            pendingSearch = HytaleServer.get().getTaskScheduler().schedule(() -> onWorld(window::modListOps), SEARCH_DELAY_MS, TimeUnit.MILLISECONDS);
            return;
        }
        window.onEvent(action == null ? null : action.toString(), data).whenComplete((ops, err) -> {
            if (err != null) {
                logger.atSevere().withCause(err).log("[ModSettingsManager] settings window failed on %s", action);
                return;
            }
            onWorld(() -> ops);
        });
    }

    @Override
    public void onDismiss(Ref<EntityStore> ref, Store<EntityStore> store) {
        closed = true;
        ScheduledFuture<?> f = pendingSearch;
        if (f != null) f.cancel(false);
        super.onDismiss(ref, store);
    }

    /**
     * Builds an update and sends it on the player's world thread, where clicks are handled and pages are opened and
     * closed, so nothing can come between the check that this page is still open and the send.
     */
    private void onWorld(Supplier<UiOps> update) {
        Ref<EntityStore> ref = playerRef.getReference();
        if (closed || ref == null || !ref.isValid()) return;
        Runnable r = () -> {
            try {
                if (openPages() != null) send(update.get());
            } catch (RuntimeException e) {
                logger.atSevere().withCause(e).log("[ModSettingsManager] settings window update failed");
            }
        };
        try {
            World world = ref.getStore().getExternalData().getWorld();
            if (world.isInThread()) r.run();
            else world.execute(r);
        } catch (RuntimeException e) {
            logger.atFine().withCause(e).log("[ModSettingsManager] no window update: the player's world takes no more tasks");
        }
    }

    /** The player's page manager while this is the page they have open, else null. On the world thread. */
    private PageManager openPages() {
        Ref<EntityStore> ref = playerRef.getReference();
        if (closed || ref == null || !ref.isValid()) return null;
        Player p = ref.getStore().getComponent(ref, Player.getComponentType());
        return p != null && p.getPageManager().getCustomPage() == this ? p.getPageManager() : null;
    }

    /**
     * Sends an update, on the world thread, while this page is open. The client gives an update to whatever page it has
     * open, and disconnects on an element that page doesn't have. Not through {@code sendUpdate}: an interactive page's
     * only queues it on the world, and a page opened in between gets it (scenario {@code window-other-page}).
     */
    private void send(UiOps ops) {
        if (ops == null || ops.isEmpty()) return;
        PageManager pages = openPages();
        if (pages == null) return;
        UICommandBuilder cmd = new UICommandBuilder();
        UIEventBuilder ev = new UIEventBuilder();
        UiTranslate.into(ops, cmd, ev);
        pages.updateLegacyCustomPage(new CustomPage(getClass().getName(), false, false, getLifetime(), cmd.getCommands(), ev.getEvents()));
    }
}
