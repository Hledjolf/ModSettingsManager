package modsettings.app;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import modsettings.json.Json;
import modsettings.model.ChangeLog;
import modsettings.model.Changes;
import modsettings.model.ConfigFile;
import modsettings.model.Control;
import modsettings.model.ControlInference;
import modsettings.model.Sidecar;
import modsettings.model.Sidecar.Tiers;
import modsettings.model.SidecarParser;
import modsettings.model.Tier;
import modsettings.model.Values;
import modsettings.model.WriteLedger;
import modsettings.store.JsonFileStore;
import modsettings.store.KeyOutcome;
import modsettings.store.SettingsStore;
import modsettings.store.StoreRead;
import modsettings.store.StoreResult;

/**
 * The heart of Mod Settings Manager, with no game types: discovers each mod's settings store and sidecar,
 * builds views for the window, validates and applies changes through the store, calls the live-apply hook and
 * keeps the restart and revert state. Both the window and the {@code /modsettings} commands go through it.
 */
public final class SettingsController {
    public static final String PERMISSION = "modsettings.edit";
    /** Hytale's moderator node (OP-ONLY.md, section 1); a server owner grants it to their moderators' group. */
    public static final String MODERATOR_PERMISSION = "modsettings.moderator";
    public static final String SELF_ID = "ModSettingsManager:ModSettingsManager";

    private final Platform platform;
    private final SidecarParser parser;
    private final ChangeLog changeLog;
    private final WriteLedger ledger;
    private final Clock clock;
    private final String bootId = UUID.randomUUID().toString();

    private volatile List<ModEntry> mods = List.of();
    private volatile boolean announce;
    private volatile AccessRules rules = AccessRules.NONE;
    /** plugin id -> key -> value waiting for a restart. */
    private final Map<String, Map<String, Object>> restartPending = new ConcurrentHashMap<>();
    /** For each restart key changed this session, the value the running mod still uses (its value before the first change). */
    private final Map<String, Map<String, Object>> runningValues = new ConcurrentHashMap<>();
    /** plugin id -> keys saved but rejected by the mod's hook (it threw). */
    private final Map<String, Set<String>> couldNotApply = new ConcurrentHashMap<>();
    /** plugin id -> values a mod put back after the last restart. */
    private final Map<String, List<WriteLedger.Revert>> reverts = new ConcurrentHashMap<>();

    public SettingsController(Platform platform, Path dataDir, SidecarParser parser, Clock clock) {
        this.platform = platform;
        this.parser = parser;
        this.changeLog = new ChangeLog(dataDir.resolve("changes.log"));
        this.ledger = new WriteLedger(dataDir.resolve("written.json"));
        this.clock = clock;
    }

    /** Whether applied changes are announced to online editors in chat. */
    public void setAnnounce(boolean announce) {
        this.announce = announce;
    }

    public Path changeLogFile() {
        return changeLog.file();
    }

    // ---- discovery ------------------------------------------------------------------------------------

    /** Finds every mod with settings (or a sidecar). {@code hidden}: mod ids to leave out, compared exactly. */
    public synchronized void discover(Set<String> hidden) {
        List<ModEntry> found = new ArrayList<>();
        for (Platform.PluginInfo p : platform.plugins()) {
            if (hidden.contains(p.id())) continue;
            ModEntry e = entryFor(p);
            if (e != null) found.add(e);
        }
        found.sort((a, b) -> a.displayName().compareToIgnoreCase(b.displayName()));
        mods = List.copyOf(found);
        long withSidecar = found.stream().filter(ModEntry::hasSidecar).count();
        long rejected = found.stream().filter(ModEntry::sidecarRejected).count();
        platform.info(String.format("[ModSettingsManager] %d plugins with settings (%d with a sidecar, %d sidecars rejected)", found.size(), withSidecar, rejected));
    }

    ModEntry entryFor(Platform.PluginInfo p) {
        String text = null, source = null;
        if (!p.sidecars().isEmpty()) {
            text = p.sidecars().get(0).text();
            source = p.sidecars().get(0).source();
        }

        Sidecar sidecar = Sidecar.none(p.id());
        List<String> errors = List.of(), warnings = List.of();
        if (text != null) {
            SidecarParser.Result r = parser.parse(text, p.id());
            warnings = r.warnings();
            if (r.ok()) {
                sidecar = r.sidecar();
                for (String w : warnings) platform.warn("[ModSettingsManager] sidecar " + source + ": " + w);
            } else {
                errors = r.errors();
                platform.warn("[ModSettingsManager] Rejected sidecar " + source + " for " + p.id() + ": " + String.join("; ", errors)
                    + ". Its settings are shown with inferred controls instead.");
            }
        }
        SettingsStore store = platform.storeFor(p, sidecar);
        if (store == null) return null;
        boolean exists = p.hasSettings() || store.present();
        if (!exists && (source == null || !errors.isEmpty())) return null;

        StringBuilder search = new StringBuilder(p.id()).append(' ').append(p.name()).append(' ');
        if (sidecar.title() != null) search.append(sidecar.title()).append(' ');
        if (p.displayName() != null) search.append(p.displayName()).append(' ');
        // Each key's search text on its own, so a key below someone's tier never matches for them.
        Map<String, String> keys = new LinkedHashMap<>();
        if (exists) {
            try {
                StoreRead r = store.read();
                if (r.error() == null) {
                    for (Control c : ControlInference.controls(r.values(), sidecar, r.hints())) keys.put(c.key(), (c.key() + " " + c.label()).toLowerCase(Locale.ROOT));
                }
            } catch (RuntimeException ignored) {
                // shown as an error when opened
            }
        }
        for (var k : sidecar.keys().entrySet()) {
            if (ControlInference.isHidden(sidecar, k.getKey())) continue;
            String label = k.getValue().label();
            keys.putIfAbsent(k.getKey(), (k.getKey() + (label == null ? "" : " " + label)).toLowerCase(Locale.ROOT));
        }
        String fallback = p.displayName() != null ? p.displayName() : p.name();
        return new ModEntry(p.id(), p.name(), fallback, p.version(), p.description(), store, sidecar, source,
            errors, warnings, platform.hasHook(p.id()), search.toString().toLowerCase(Locale.ROOT), Collections.unmodifiableMap(keys));
    }

    /** Every mod with settings, whoever is looking (the console's view). */
    public List<ModEntry> mods() {
        return mods;
    }

    /** The mods {@code actor} may see: a mod with no keys left for them isn't listed ({@code OP-ONLY.md}, section 4). */
    public List<ModEntry> mods(Actor actor) {
        Tier t = tierOf(actor);
        return mods.stream().filter(m -> visibleTo(m, t)).toList();
    }

    public List<ModEntry> search(String query) {
        return mods.stream().filter(m -> m.matches(query)).toList();
    }

    /** {@link #search(String)} for one person: only mods and keys they can see. */
    public List<ModEntry> search(String query, Actor actor) {
        Tier t = tierOf(actor);
        return mods.stream().filter(m -> visibleTo(m, t) && m.matches(query, k -> tiersOf(m, k).visibleTo(t))).toList();
    }

    /** {@link #mod(String)} among the mods {@code actor} may see. */
    public Optional<ModEntry> mod(String idOrName, Actor actor) {
        Tier t = tierOf(actor);
        return find(idOrName, mods.stream().filter(m -> visibleTo(m, t)).toList());
    }

    // ---- tiers (OP-ONLY.md) ---------------------------------------------------------------------------

    /** The server owner's {@code Access} and {@code WindowFor}. */
    public void setAccessRules(AccessRules rules) {
        this.rules = rules == null ? AccessRules.NONE : rules;
    }

    public AccessRules accessRules() {
        return rules;
    }

    /** The actor's tier, asked of the game now. The console is an operator. */
    public Tier tierOf(Actor actor) {
        if (actor.console()) return Tier.OPERATOR;
        Tier t = platform.tierOf(actor.uuid());
        return t == null ? Tier.EVERYONE : t;
    }

    /** True when the actor may open the window and run the subcommands ({@code WindowFor}). */
    public boolean windowOpenTo(Actor actor) {
        return tierOf(actor).atLeast(rules.windowFor());
    }

    /** What anyone below {@code WindowFor} is told. */
    public static final String NOT_AVAILABLE = "Mod settings aren't available to you on this server.";

    /**
     * A key's tiers: the sidecar's (the whole mod operator-only while its sidecar is rejected: fail closed), raised to
     * the server owner's floor.
     */
    public Tiers tiersOf(ModEntry mod, String key) {
        Tiers base = mod.sidecarRejected() ? Tiers.OPERATOR_ONLY : mod.sidecar().tiers(key);
        return base.raise(rules.floor(mod.id(), key));
    }

    /** The whole mod's tiers, for a mod with no keys. */
    public Tiers modTiersOf(ModEntry mod) {
        Tiers base = mod.sidecarRejected() ? Tiers.OPERATOR_ONLY : mod.sidecar().modTiers();
        return base.raise(rules.modFloor(mod.id()));
    }

    /** True when the tier can see at least one of the mod's keys (or the mod itself, when it has none). */
    public boolean visibleTo(ModEntry mod, Tier tier) {
        if (mod.searchKeys().isEmpty()) return modTiersOf(mod).visibleTo(tier);
        for (String k : mod.searchKeys().keySet()) if (tiersOf(mod, k).visibleTo(tier)) return true;
        return false;
    }

    /** The keys of {@code keys} that {@code actor} can see, in order. */
    public List<String> visibleKeys(ModEntry mod, Actor actor, List<String> keys) {
        Tier t = tierOf(actor);
        return keys.stream().filter(k -> tiersOf(mod, k).visibleTo(t)).toList();
    }

    /** "Only operators, or players with the modsettings.edit permission," and so on, before "can change ...". */
    public static String onlyWho(Tier edit) {
        return switch (edit) {
            case MODERATOR -> "Only moderators (the " + MODERATOR_PERMISSION + " permission) and operators";
            default -> "Only operators, or players with the " + PERMISSION + " permission,";
        };
    }

    /** A mod by id ({@code Group:Name}) or by name, ignoring case; a unique prefix of either works too. */
    public Optional<ModEntry> mod(String idOrName) {
        return find(idOrName, mods);
    }

    private static Optional<ModEntry> find(String idOrName, List<ModEntry> mods) {
        if (idOrName == null) return Optional.empty();
        String q = idOrName.toLowerCase(Locale.ROOT);
        for (ModEntry m : mods) if (m.id().equalsIgnoreCase(q) || m.name().equalsIgnoreCase(q) || m.displayName().equalsIgnoreCase(q)) return Optional.of(m);
        List<ModEntry> prefix = mods.stream().filter(m -> m.id().toLowerCase(Locale.ROOT).startsWith(q) || m.name().toLowerCase(Locale.ROOT).startsWith(q) || m.displayName().toLowerCase(Locale.ROOT).startsWith(q)).toList();
        return prefix.size() == 1 ? Optional.of(prefix.get(0)) : Optional.empty();
    }

    // ---- views ----------------------------------------------------------------------------------------

    /** Reads the mod's settings now and lays out its controls, as an operator sees them. */
    public ModView view(ModEntry mod) {
        return view(mod, Tier.OPERATOR);
    }

    /** {@link #view(ModEntry)} as {@code actor} sees it: keys below their tier are left out. */
    public ModView view(ModEntry mod, Actor actor) {
        return view(mod, tierOf(actor));
    }

    private ModView view(ModEntry mod, Tier viewer) {
        StoreRead r;
        try {
            r = mod.store().read();
        } catch (RuntimeException e) {
            r = StoreRead.failed("Cannot read " + mod.location() + ": " + e);
        }
        if (r.error() != null) return new ModView(mod, Map.of(), "  ", List.of(), List.of(), r.error(), viewer, Map.of());
        List<ControlInference.Group> groups = new ArrayList<>();
        List<Control> flat = new ArrayList<>();
        Map<String, Tiers> tiers = new LinkedHashMap<>();
        for (var g : ControlInference.layout(r.values(), mod.sidecar(), r.hints())) {
            List<Control> shown = new ArrayList<>();
            for (Control c : g.controls()) {
                Tiers t = tiersOf(mod, c.key());
                if (!t.visibleTo(viewer)) continue;
                shown.add(c);
                tiers.put(c.key(), t);
            }
            if (shown.isEmpty()) continue;
            groups.add(new ControlInference.Group(g.id(), g.title(), g.description(), List.copyOf(shown)));
            flat.addAll(shown);
        }
        // "Other" is only a header when other groups are left above it.
        if (groups.size() == 1 && groups.get(0).id() == null && groups.get(0).title() != null) {
            groups.set(0, new ControlInference.Group(null, null, null, groups.get(0).controls()));
        }
        return new ModView(mod, r.values(), r.indent(), List.copyOf(groups), List.copyOf(flat), null, viewer, Collections.unmodifiableMap(tiers));
    }

    // ---- permissions ----------------------------------------------------------------------------------

    /** The adapter's "after ..." phrase for restart changes, or {@code fallback}. */
    public String restartWhen(String fallback) {
        String w = platform.restartWhen();
        return w == null ? fallback : w;
    }

    public String windowNote() {
        return platform.windowNote();
    }

    /** The actor is an operator (the console always is): {@code reload} and {@code access} need it. */
    public boolean isOperator(Actor actor) {
        return tierOf(actor) == Tier.OPERATOR;
    }

    // ---- applying -------------------------------------------------------------------------------------

    /**
     * Validates {@code raw} (key to the value a control or command sent) against the controls the player saw,
     * writes the changed keys into the file as it is now, logs them, and calls the mod's hook. Never completes
     * exceptionally.
     */
    public CompletableFuture<ApplyResult> apply(Actor actor, ModView seen, Map<String, Object> raw) {
        return apply(actor, seen, raw, Map.of());
    }

    /**
     * {@link #apply(Actor, ModView, Map)} with a note per key for changes.log and the announcement ("added
     * &lt;item&gt;", for a list).
     */
    public CompletableFuture<ApplyResult> apply(Actor actor, ModView seen, Map<String, Object> raw, Map<String, String> notes) {
        ModEntry mod = seen.mod();
        // The tier now, not when the window opened: permissions can change while it's open.
        Tier tier = tierOf(actor);
        if (!windowOpenTo(actor)) return CompletableFuture.completedFuture(ApplyResult.of(ApplyResult.Status.REFUSED, NOT_AVAILABLE));
        if (seen.error() != null && tier != Tier.OPERATOR) {
            return CompletableFuture.completedFuture(refused(mod, actor, Tier.OPERATOR, List.of("settings")));
        }
        if (seen.error() != null) return CompletableFuture.completedFuture(ApplyResult.of(ApplyResult.Status.FAILED, seen.error()));

        Map<String, Object> parsed = new LinkedHashMap<>();
        List<String> errors = new ArrayList<>();
        List<String> refused = new ArrayList<>();
        Tier refusedTier = Tier.MODERATOR;
        for (var e : raw.entrySet()) {
            Control c = seen.control(e.getKey());
            // A list comes whole from add or remove; the window never sends one.
            boolean list = c != null && c.kind() == Control.Kind.LIST && e.getValue() instanceof List;
            if (c == null || !c.editable() && !list) continue;
            Tiers t = tiersOf(mod, c.key());
            // A key below the actor's tier doesn't exist for them: it's skipped like an unknown key.
            if (!t.visibleTo(tier)) continue;
            Values.Parsed p = Values.parse(c, e.getValue());
            if (!t.editableBy(tier)) {
                // The window sends every row it shows; only a real change to a row they can't change is refused.
                if (!p.ok() || !Values.same(c, c.value(), p.value())) {
                    refused.add(c.label());
                    refusedTier = Tier.max(refusedTier, t.edit());
                }
                continue;
            }
            if (p.ok()) parsed.put(c.key(), p.value());
            else errors.add(p.error());
        }
        if (!refused.isEmpty()) return CompletableFuture.completedFuture(refused(mod, actor, refusedTier, refused));
        if (!errors.isEmpty()) {
            return CompletableFuture.completedFuture(new ApplyResult(ApplyResult.Status.INVALID,
                errors.size() == 1 ? errors.get(0) : errors.size() + " values are not valid; nothing was saved.", errors, List.of(), Set.of(), Set.of(), null));
        }
        List<Changes.Change> wanted = Changes.diff(seen.controls(), parsed);
        if (wanted.isEmpty()) return CompletableFuture.completedFuture(ApplyResult.of(ApplyResult.Status.NOTHING, "Nothing to apply: no value differs from the file."));

        List<Changes.Change> applied = new ArrayList<>();
        Map<String, Object> adjusted = new LinkedHashMap<>();
        Map<String, String> storeFailed = new LinkedHashMap<>();
        SettingsStore store = mod.store();
        synchronized (this) {
            StoreResult res;
            try {
                res = store.apply(wanted);
            } catch (RuntimeException e) {
                res = StoreResult.failed("Could not apply to " + store.locationName() + ": " + e);
            }
            if (res.error() != null) {
                platform.warn("[ModSettingsManager] could not apply to " + mod.location() + ": " + res.error());
                return CompletableFuture.completedFuture(ApplyResult.of(ApplyResult.Status.FAILED, res.error()));
            }
            for (Changes.Change ch : wanted) {
                KeyOutcome o = res.outcomes().get(ch.key());
                Object old = res.before().get(ch.key());
                if (o == null || o.kind() == KeyOutcome.Kind.FAILED) {
                    String reason = o == null || o.reason() == null ? "the mod did not take it" : o.reason();
                    storeFailed.put(ch.key(), reason);
                    platform.warn("[ModSettingsManager] " + mod.id() + " could not apply " + ch.key() + ": " + reason);
                    continue;
                }
                Object kept = o.kind() == KeyOutcome.Kind.ADJUSTED ? o.kept() : ch.newValue();
                if (o.kind() == KeyOutcome.Kind.ADJUSTED) adjusted.put(ch.key(), kept);
                applied.add(new Changes.Change(ch.key(), old, kept));
            }
            if (applied.isEmpty()) {
                return CompletableFuture.completedFuture(new ApplyResult(ApplyResult.Status.FAILED, storeFailureText(mod, seen, storeFailed),
                    List.of(), List.of(), Set.of(), Set.copyOf(storeFailed.keySet()), null, Map.of(), Map.copyOf(storeFailed)));
            }
            Instant t = clock.instant();
            try {
                changeLog.append(t, actor.describe(), mod.id(), mod.location(), applied, notes);
            } catch (IOException e) {
                platform.warn("[ModSettingsManager] could not append to " + changeLog.file() + ": " + e.getMessage());
            }
            if (store.needsPutBackCheck() && store instanceof JsonFileStore json) {
                for (Changes.Change ch : applied) {
                    try {
                        ledger.record(bootId, t.toString(), mod.id(), json.file(), ch.key(), ch.newValue());
                    } catch (IOException e) {
                        platform.warn("[ModSettingsManager] could not update " + "written.json: " + e.getMessage());
                    }
                }
            }
        }

        Map<String, Object> arg = Collections.unmodifiableMap(Changes.hookArgument(applied));
        CompletableFuture<Changes.HookOutcome> hook = mod.hasHook()
            ? platform.callHook(mod.id(), arg).exceptionally(t -> Changes.HookOutcome.FAILED)
            : CompletableFuture.completedFuture(Changes.HookOutcome.MISSING);
        return hook.thenApply(outcome -> {
            Set<String> restart = Changes.restartKeys(applied, mod.sidecar(), outcome);
            Set<String> failed = Changes.failedKeys(applied, restart, outcome);
            Map<String, Object> pending = restartPending.computeIfAbsent(mod.id(), k -> Collections.synchronizedMap(new LinkedHashMap<>()));
            Set<String> failedNow = couldNotApply.computeIfAbsent(mod.id(), k -> Collections.synchronizedSet(new LinkedHashSet<>()));
            Map<String, Object> running = runningValues.computeIfAbsent(mod.id(), k -> new ConcurrentHashMap<>());
            for (Changes.Change ch : applied) {
                if (restart.contains(ch.key())) {
                    // Setting a restart key back to the value the mod is running with needs no restart.
                    if (!running.containsKey(ch.key()) && ch.oldValue() != null) running.put(ch.key(), ch.oldValue());
                    if (running.containsKey(ch.key()) && Values.same(null, running.get(ch.key()), ch.newValue())) pending.remove(ch.key());
                    else pending.put(ch.key(), ch.newValue());
                } else pending.remove(ch.key());
                if (failed.contains(ch.key())) failedNow.add(ch.key());
                else failedNow.remove(ch.key());
            }
            List<String> live = applied.stream().map(Changes.Change::key).filter(k -> !restart.contains(k) && !failed.contains(k)).toList();
            platform.info("[ModSettingsManager] " + actor.describe() + " changed " + mod.id() + ": "
                + String.join(", ", applied.stream().map(c -> c.key() + "=" + Json.write(c.newValue())).toList())
                + " (hook " + outcome.name().toLowerCase(Locale.ROOT) + "; live: " + (live.isEmpty() ? "none" : String.join(", ", live))
                + "; after restart: " + (restart.isEmpty() ? "none" : String.join(", ", restart))
                + (failed.isEmpty() ? "" : "; could not apply: " + String.join(", ", failed)) + ")");
            if (announce) {
                // To the people who could have made the change: they can see and change every key in it.
                Tier to = Tier.EVERYONE;
                for (Changes.Change ch : applied) to = Tier.max(to, tiersOf(mod, ch.key()).edit());
                platform.tell(to, "[Mod Settings] " + actor.name() + " changed " + mod.displayName() + ": "
                    + String.join(", ", applied.stream().map(c -> notes.containsKey(c.key()) ? c.key() + ": " + notes.get(c.key()) : c.key() + " = " + Values.display(c.newValue())).toList())
                    + (failed.isEmpty() ? "" : " (saved, but " + mod.displayName() + " could not apply it)") + (restart.isEmpty() ? "" : " (restart needed)"));
            }
            StringBuilder sb = new StringBuilder();
            Set<String> allFailed = new LinkedHashSet<>(failed);
            allFailed.addAll(storeFailed.keySet());
            if (!failed.isEmpty()) {
                sb.append("Saved, but ").append(mod.displayName()).append(" could not apply: ")
                    .append(String.join(", ", failed.stream().map(k -> labelOf(seen, k)).toList())).append(". See the server log.");
                if (!restart.isEmpty()) sb.append(' ').append(Changes.takeEffect(restart.size())).append(' ').append(restartWhen("after a restart")).append('.');
            } else {
                sb.append("Saved ").append(applied.size()).append(applied.size() == 1 ? " change" : " changes").append(" to ")
                    .append(mod.store().locationName()).append(". ");
                if (restart.isEmpty()) {
                    if (outcome == Changes.HookOutcome.MISSING) sb.append(mod.displayName()).append(" has no live hook. It takes effect ").append(restartWhen("after a restart")).append(", unless the mod re-reads its file while running.");
                    else sb.append("All in effect now.");
                }
                else if (restart.size() == applied.size()) sb.append(applied.size() == 1 ? "It takes effect " : "They take effect ").append(restartWhen("after a restart")).append('.');
                else sb.append(Changes.takeEffect(restart.size())).append(' ').append(restartWhen("after a restart")).append('.');
            }
            for (var a : adjusted.entrySet()) {
                sb.append(' ').append(mod.displayName()).append(" kept ").append(labelOf(seen, a.getKey())).append(" = ").append(Values.display(a.getValue())).append('.');
            }
            if (!storeFailed.isEmpty()) sb.append(' ').append(storeFailureText(mod, seen, storeFailed));
            String message = adjusted.isEmpty() && storeFailed.isEmpty() ? sb.toString() : sb.toString().trim();
            return new ApplyResult(ApplyResult.Status.WRITTEN, message, List.of(), List.copyOf(applied), Set.copyOf(restart), Set.copyOf(allFailed), outcome,
                Map.copyOf(adjusted), Map.copyOf(storeFailed));
        });
    }

    /** Records a change to Mod Settings Manager's own settings made by a command ({@code access}) in changes.log. */
    public void logOwnChange(Actor actor, String key, Object oldValue, Object newValue, String location) {
        try {
            changeLog.append(clock.instant(), actor.describe(), SELF_ID, location,
                List.of(new Changes.Change(key, oldValue, newValue == null ? "(removed)" : newValue)));
        } catch (IOException e) {
            platform.warn("[ModSettingsManager] could not append to " + changeLog.file() + ": " + e.getMessage());
        }
        platform.info("[ModSettingsManager] " + actor.describe() + " changed " + SELF_ID + ": " + key + " = " + (newValue == null ? "(removed)" : newValue));
    }

    private ApplyResult refused(ModEntry mod, Actor actor, Tier edit, List<String> labels) {
        platform.warn("[ModSettingsManager] refused a settings change to " + mod.id() + " by " + actor.describe() + ": "
            + String.join(", ", labels) + " need " + edit.id + " (" + actor.describe() + " is " + tierOf(actor).id + ")");
        return ApplyResult.of(ApplyResult.Status.REFUSED, onlyWho(edit) + " can change " + String.join(", ", labels) + ". Nothing was saved.");
    }

    /** "<mod> could not apply <key>: <reason>. Nothing was saved." for the keys the store refused. */
    private static String storeFailureText(ModEntry mod, ModView seen, Map<String, String> failed) {
        StringBuilder b = new StringBuilder();
        for (var f : failed.entrySet()) {
            if (!b.isEmpty()) b.append(' ');
            b.append(mod.displayName()).append(" could not apply ").append(labelOf(seen, f.getKey())).append(": ").append(f.getValue());
            if (b.charAt(b.length() - 1) != '.') b.append('.');
        }
        return b.append(" Nothing was saved.").toString();
    }

    private static String labelOf(ModView v, String key) {
        Control c = v.control(key);
        return c == null ? key : c.label();
    }

    /** Keys of the mod whose last apply was saved but rejected by its hook (it threw). Ordered, for display. */
    public List<String> couldNotApplyKeys(String modId) {
        Set<String> s = couldNotApply.get(modId);
        if (s == null) return List.of();
        synchronized (s) {
            return List.copyOf(s);
        }
    }

    /** What {@code add}, {@code remove} and {@code set} answer for a key that doesn't exist, or that the actor can't see. */
    public static String noSetting(ModEntry mod, String key) {
        return "No setting " + key + " in " + mod.displayName() + ".";
    }

    /**
     * {@code /modsettings add} ({@code adding}) or {@code remove}: one item of a list of strings ({@code CORE.md}, 9.6).
     * The item is compared exactly, case included; {@code add} appends, and order is kept.
     */
    public CompletableFuture<ApplyResult> changeList(Actor actor, ModEntry mod, String key, String item, boolean adding) {
        ModView v = view(mod, actor);
        if (v.error() != null) return CompletableFuture.completedFuture(ApplyResult.of(ApplyResult.Status.FAILED, v.error()));
        Control c = v.control(key);
        if (c == null) return CompletableFuture.completedFuture(ApplyResult.of(ApplyResult.Status.INVALID, noSetting(mod, key)));
        if (c.kind() != Control.Kind.LIST) {
            return CompletableFuture.completedFuture(ApplyResult.of(ApplyResult.Status.INVALID, key + " is not a list; change it with /modsettings set."));
        }
        List<String> items = new ArrayList<>();
        if (c.value() instanceof List<?> l) for (Object o : l) items.add((String) o);
        if (adding && items.contains(item)) return CompletableFuture.completedFuture(ApplyResult.of(ApplyResult.Status.NOTHING, "Already in " + key + "."));
        if (!adding && !items.contains(item)) return CompletableFuture.completedFuture(ApplyResult.of(ApplyResult.Status.NOTHING, "Not in " + key + "."));
        if (adding) items.add(item);
        else items.remove(item);
        Map<String, Object> raw = new LinkedHashMap<>();
        raw.put(key, List.copyOf(items));
        return apply(actor, v, raw, Map.of(key, (adding ? "added " : "removed ") + Json.write(item)));
    }

    /** {@code /modsettings set}: one key from typed text. */
    public CompletableFuture<ApplyResult> set(Actor actor, ModEntry mod, String key, String text) {
        ModView v = view(mod, actor);
        if (v.error() == null && v.control(key) == null) {
            return CompletableFuture.completedFuture(ApplyResult.of(ApplyResult.Status.INVALID, "No editable setting " + key + " in " + mod.displayName() + "."));
        }
        Control c = v.control(key);
        if (c != null && c.kind() == Control.Kind.LIST) {
            return CompletableFuture.completedFuture(ApplyResult.of(ApplyResult.Status.INVALID, key + " is a list: change it with /modsettings add or remove."));
        }
        if (c != null && !c.editable()) {
            return CompletableFuture.completedFuture(ApplyResult.of(ApplyResult.Status.INVALID, key + " is read-only here (" + c.hint() + ")."));
        }
        Map<String, Object> raw = new LinkedHashMap<>();
        raw.put(key, text);
        return apply(actor, v, raw);
    }

    // ---- restart state --------------------------------------------------------------------------------

    /** Keys of the mod changed this session that wait for a restart, with their new values. */
    public Map<String, Object> restartPending(String modId) {
        Map<String, Object> m = restartPending.get(modId);
        if (m == null) return Map.of();
        synchronized (m) {
            return Map.copyOf(new LinkedHashMap<>(m));
        }
    }

    /** Ordered keys waiting for a restart (for display). */
    public List<String> restartPendingKeys(String modId) {
        Map<String, Object> m = restartPending.get(modId);
        if (m == null) return List.of();
        synchronized (m) {
            return List.copyOf(m.keySet());
        }
    }

    public boolean anyRestartPending() {
        return restartPending.values().stream().anyMatch(m -> !m.isEmpty());
    }

    public List<WriteLedger.Revert> reverts(String modId) {
        return reverts.getOrDefault(modId, List.of());
    }

    public Map<String, List<WriteLedger.Revert>> allReverts() {
        return Map.copyOf(reverts);
    }

    /**
     * At boot: re-reads every file written before the last restart and warns about each value a mod put
     * back. Run it after all plugins have started.
     */
    public List<WriteLedger.Revert> checkAfterRestart() {
        String problem = ledger.load();
        if (problem != null) platform.warn("[ModSettingsManager] " + problem);
        List<WriteLedger.Revert> found;
        try {
            found = ledger.checkAfterRestart(bootId, path -> {
                try {
                    return Optional.of(ConfigFile.read(path).config());
                } catch (IOException | RuntimeException e) {
                    return Optional.empty();
                }
            });
        } catch (IOException e) {
            platform.warn("[ModSettingsManager] could not update written.json: " + e.getMessage());
            return List.of();
        }
        reverts.clear();
        for (WriteLedger.Revert r : found) {
            reverts.computeIfAbsent(r.plugin(), k -> new ArrayList<>()).add(r);
            platform.warn("[ModSettingsManager] After the restart, " + r.plugin() + " has " + r.key() + " = "
                + (r.missing() ? "(missing)" : Json.write(r.now())) + " in " + r.file() + ", but Mod Settings Manager wrote " + Json.write(r.wrote())
                + ". The mod probably saves its config when the server stops; change this setting while the server is stopped.");
        }
        return found;
    }

    public String bootId() {
        return bootId;
    }
}
