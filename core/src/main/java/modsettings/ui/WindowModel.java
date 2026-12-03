package modsettings.ui;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import modsettings.app.Actor;
import modsettings.app.ApplyResult;
import modsettings.app.ModEntry;
import modsettings.app.ModView;
import modsettings.app.SettingsController;
import modsettings.app.TextCommands;
import modsettings.json.Json;
import modsettings.model.Control;
import modsettings.model.ControlInference;
import modsettings.model.Steps;
import modsettings.model.Values;
import modsettings.model.WriteLedger;

/**
 * One player's settings window, as state and actions with no drawing (CORE.md, section 5). Mods are listed on
 * the left (filtered by the search text), the selected mod's sections and controls on the right, with Apply,
 * Revert and Reset to default at the bottom. Each game's renderer reads {@link #snapshot()} and calls the actions.
 *
 * <p>Everything is for one viewer ({@code OP-ONLY.md}): mods, rows, search, banners and marks leave out the keys
 * below their tier before a renderer sees them, and a row they can see but not change comes as read-only.
 *
 * <p>Apply is the one asynchronous step: {@link #apply} returns the controller's future, and the renderer
 * hands its result back with {@link #applied}.
 */
public final class WindowModel {
    /** Longest text, in characters, a read-only value shows. */
    public static final int MAX_DISPLAY = 160;

    private final SettingsController controller;
    private final Actor actor;
    private String query = "";
    private ModEntry selected;
    private ModView view;
    private final Map<String, Object> draft = new LinkedHashMap<>();
    private String status = "";
    private ApplyResult lastResult;

    public WindowModel(SettingsController controller, Actor actor, String initialMod) {
        this.controller = controller;
        this.actor = actor;
        List<ModEntry> mine = controller.mods(actor);
        Optional<ModEntry> first = initialMod != null ? controller.mod(initialMod, actor) : Optional.empty();
        this.selected = first.orElse(mine.isEmpty() ? null : mine.get(0));
    }

    // ---- state ----------------------------------------------------------------------------------------

    /** True when the viewer may change at least one setting of the selected mod. */
    public boolean canEdit() {
        if (selected == null) return false;
        if (view == null || !view.mod().id().equals(selected.id())) reload();
        return view.canChangeAny();
    }

    public ModEntry selected() {
        return selected;
    }

    public ModView view() {
        return view;
    }

    public Map<String, Object> draft() {
        return Map.copyOf(draft);
    }

    public String status() {
        return status;
    }

    public String query() {
        return query;
    }

    /** The last Apply's result. */
    public ApplyResult lastResult() {
        return lastResult;
    }

    public Actor actor() {
        return actor;
    }

    // ---- actions --------------------------------------------------------------------------------------

    /** Reads the selected mod's settings again (or clears the view when nothing is selected). */
    public void reload() {
        view = selected == null ? null : controller.view(selected, actor);
    }

    public void search(String text) {
        query = text == null ? "" : text;
    }

    /** Selects a mod by id or name. Returns false (and changes nothing) if none matches. */
    public boolean select(String idOrName) {
        Optional<ModEntry> m = controller.mod(idOrName, actor);
        if (m.isEmpty()) return false;
        selected = m.get();
        draft.clear();
        status = "";
        reload();
        return true;
    }

    /** Sets the status line (for a renderer's own messages, such as a click that arrived late). */
    public void setStatus(String text) {
        status = text == null ? "" : text;
    }

    /**
     * A control sent a value. Returns the value now in the draft (parsed when it parses, else as sent), or null
     * if there is no such editable control.
     */
    public Object edit(String key, Object raw) {
        if (view == null) return null;
        Control c = view.control(key);
        if (c == null || !view.canChange(key)) return null;
        Values.Parsed p = Values.parse(c, raw);
        Object v = p.ok() ? p.value() : raw;
        draft.put(key, v);
        return v;
    }

    /**
     * A -/+ press. {@code fromField} is what the field holds now (a value typed just before the press is stepped
     * from), or null. Returns the new value, or null if nothing changed.
     */
    public Double step(String key, int dir, Object fromField) {
        if (view == null) return null;
        Control c = view.control(key);
        if (c == null || !Steps.applies(c) || !view.canChange(key)) return null;
        Double typed = number(fromField);
        Object base = typed != null ? typed : draft.containsKey(key) ? draft.get(key) : c.value();
        double current = base instanceof Number n ? n.doubleValue() : 0.0;
        if (!Steps.canStep(c, current, dir) && Steps.clamp(c, current) == current) return null;
        double next = Steps.next(c, current, dir);
        Values.Parsed p = Values.parse(c, next);
        if (!p.ok()) return null;
        draft.put(key, p.value());
        return next;
    }

    /** Drops the draft and reads the settings again. */
    public void revert() {
        draft.clear();
        status = "Reverted to the values in the file.";
        reload();
    }

    /** Fills in every default. Returns how many settings that changes. */
    public int reset() {
        if (view == null) return 0;
        int n = 0;
        for (Control c : view.controls()) {
            if (c.hasDefault() && view.canChange(c.key())) {
                draft.put(c.key(), c.defaultValue());
                if (!Values.same(c, c.value(), c.defaultValue())) n++;
            }
        }
        status = n == 0 ? "Every setting already has its default value." : "Defaults filled in for " + n + (n == 1 ? " setting" : " settings") + ". Press Apply to save, or Revert.";
        return n;
    }

    /**
     * Applies the draft, with {@code captured} (key to the value each control holds now) on top. Hand the
     * result to {@link #applied}. Null when nothing is selected.
     */
    public CompletableFuture<ApplyResult> apply(Map<String, Object> captured) {
        if (view == null || selected == null) return null;
        Map<String, Object> raw = new LinkedHashMap<>(draft);
        if (captured != null) for (var e : captured.entrySet()) if (e.getValue() != null) raw.put(e.getKey(), e.getValue());
        return controller.apply(actor, view, raw);
    }

    /** Takes an Apply's result: after a save, the draft is dropped and the settings read again. */
    public void applied(ApplyResult r) {
        switch (r.status()) {
            case WRITTEN -> {
                draft.clear();
                status = r.message();
                reload();
            }
            case INVALID -> status = "Not saved. " + String.join(" ", r.errors().isEmpty() ? List.of(r.message()) : r.errors());
            default -> status = r.message();
        }
        lastResult = r;
    }

    // ---- what to show ---------------------------------------------------------------------------------

    /** The value a control shows: the draft's, else the stored one. */
    public Object shown(Control c) {
        return draft.containsKey(c.key()) ? draft.get(c.key()) : c.value();
    }

    /** True when the draft holds a value for the key that differs from the stored one. */
    public boolean changed(String key) {
        if (view == null || !draft.containsKey(key)) return false;
        Control c = view.control(key);
        return c != null && !Values.same(c, c.value(), draft.get(key));
    }

    public int changedCount() {
        if (view == null) return 0;
        int n = 0;
        for (Control c : view.controls()) if (changed(c.key())) n++;
        return n;
    }

    /** "2 unsaved changes. Press Apply to save." or empty. */
    public static String changedSummary(int n) {
        return n == 0 ? "" : n + (n == 1 ? " unsaved change" : " unsaved changes") + ". Press Apply to save.";
    }

    public List<ModEntry> visibleMods() {
        return controller.search(query, actor);
    }

    /** "3 mods", or "1 of 3 mods" while searching. */
    public String modCount() {
        int shown = visibleMods().size(), total = controller.mods(actor).size();
        return shown == total ? total + (total == 1 ? " mod" : " mods") : shown + " of " + total + " mods";
    }

    /** The mod list's label for a mod: its name, plus a mark when something needs attention. */
    public String modLabel(ModEntry m) {
        String mark = !controller.visibleKeys(m, actor, controller.restartPendingKeys(m.id())).isEmpty() ? "  (restart)"
            : !controller.visibleKeys(m, actor, controller.couldNotApplyKeys(m.id())).isEmpty() ? "  (not applied)"
            : !visibleReverts(m).isEmpty() ? "  (warning)" : "";
        return m.displayName() + mark;
    }

    /** The settings window, ready to draw. */
    public Snapshot snapshot() {
        List<ModRow> mods = new ArrayList<>();
        for (ModEntry m : visibleMods()) mods.add(new ModRow(m.id(), modLabel(m), selected != null && selected.id().equals(m.id())));
        if (selected == null) {
            return new Snapshot(mods, modCount(), "Mod Settings", "No mods with a config file were found.", "", controller.windowNote(), null,
                false, "", false, "", List.of(), status, false, false, false);
        }
        if (view == null || !view.mod().id().equals(selected.id())) reload();
        String meta = selected.id() + (selected.version() == null ? "" : "  v" + selected.version()) + "   " + selected.location();

        List<String> pending = controller.visibleKeys(selected, actor, controller.restartPendingKeys(selected.id()));
        List<String> rejected = controller.visibleKeys(selected, actor, controller.couldNotApplyKeys(selected.id()));
        StringBuilder banner = new StringBuilder();
        if (!rejected.isEmpty()) banner.append("Saved, but ").append(selected.displayName()).append(" could not apply: ").append(labels(rejected)).append(". See the server log.");
        if (!pending.isEmpty()) {
            if (banner.length() > 0) banner.append(' ');
            banner.append("Restart needed for: ").append(labels(pending)).append(". These changes are saved and take effect ").append(controller.restartWhen("after the server restarts")).append('.');
        }
        List<WriteLedger.Revert> reverts = visibleReverts(selected);

        String note = view.error() != null ? view.error() : view.controls().isEmpty() ? "This config has no settings to show." : null;
        List<Group> groups = new ArrayList<>();
        boolean anyEditable = false, anyChangeable = false;
        modsettings.model.Tier lookOnly = null;
        for (ControlInference.Group g : view.groups()) {
            List<Row> rows = new ArrayList<>();
            for (Control c : g.controls()) {
                rows.add(row(c));
                anyEditable |= c.editable();
                boolean mine = view.canChange(c.key());
                anyChangeable |= mine;
                if (c.editable() && !mine) lookOnly = lookOnly == null ? view.tiers(c.key()).edit() : modsettings.model.Tier.max(lookOnly, view.tiers(c.key()).edit());
            }
            groups.add(new Group(g.title(), g.description(), rows));
        }
        boolean ok = view.error() == null;
        String line = !status.isEmpty() ? status : changedCount() > 0 ? changedSummary(changedCount())
            : ok && anyEditable && !anyChangeable && lookOnly != null ? lookOnlyText(lookOnly) : "";
        return new Snapshot(mods, modCount(), selected.displayName(), meta, sidecarNote(selected), controller.windowNote(), note,
            !pending.isEmpty() || !rejected.isEmpty(), banner.toString(), !reverts.isEmpty(), reverts.isEmpty() ? "" : revertText(reverts),
            groups, line, ok && anyChangeable, ok && anyEditable,
            ok && view.controls().stream().anyMatch(c -> c.hasDefault() && view.canChange(c.key())));
    }

    /** "You can look at these settings. Changing them needs ..." for someone who can't change any of them. */
    public static String lookOnlyText(modsettings.model.Tier edit) {
        return edit == modsettings.model.Tier.MODERATOR
            ? "You can look at these settings. Changing them needs the " + SettingsController.MODERATOR_PERMISSION + " permission or operator status."
            : "You can look at these settings. Changing them needs operator status or the " + SettingsController.PERMISSION + " permission.";
    }

    private List<WriteLedger.Revert> visibleReverts(ModEntry m) {
        modsettings.model.Tier t = controller.tierOf(actor);
        return controller.reverts(m.id()).stream().filter(r -> controller.tiersOf(m, r.key()).visibleTo(t)).toList();
    }

    private Row row(Control c) {
        Object shown = shown(c);
        boolean mine = view.canChange(c.key());
        boolean stepper = mine && Steps.applies(c);
        double at = shown instanceof Number n ? n.doubleValue() : 0.0;
        String tag = TextCommands.tag(view.tiers(c.key()));
        String hint = tag == null ? c.hint() : c.hint().isEmpty() ? tag : tag + ", " + c.hint();
        // A row they can see but not change shows its value as text, with no control to change it.
        String text = c.kind() == Control.Kind.READONLY ? truncate(Json.write(shown), MAX_DISPLAY)
            : c.kind() == Control.Kind.LIST ? listText(shown)
            : mine ? null
            : c.kind() == Control.Kind.ENUM && shown instanceof String sv ? truncate(c.optionLabel(sv), MAX_DISPLAY)
            : truncate(Values.display(shown), MAX_DISPLAY);
        return new Row(c, c.key(), c.label(), tooltip(c), hint, c.kind(), shown, changed(c.key()), c.editable(), stepper,
            stepper && Steps.canStep(c, at, -1), stepper && Steps.canStep(c, at, 1), text, mine, tag);
    }

    private String labels(List<String> keys) {
        List<String> out = new ArrayList<>();
        for (String k : keys) {
            Control c = view == null ? null : view.control(k);
            out.add(c == null ? k : c.label());
        }
        return String.join(", ", out);
    }

    // ---- text helpers ---------------------------------------------------------------------------------

    public static String tooltip(Control c) {
        StringBuilder b = new StringBuilder();
        if (c.description() != null && !c.description().isBlank()) b.append(c.description()).append("\n\n");
        b.append("Key: ").append(c.key());
        if (c.defaultValue() != null) b.append("\nDefault: ").append(Values.display(c.defaultValue()));
        if (c.kind() == Control.Kind.READONLY) b.append("\nValue: ").append(truncate(Json.write(c.value()), 1000));
        if (Boolean.TRUE.equals(c.restart())) b.append("\nTakes effect after a restart.");
        return b.toString();
    }

    public static String revertText(List<WriteLedger.Revert> reverts) {
        StringBuilder b = new StringBuilder("After the last restart this mod put back ");
        for (int i = 0; i < reverts.size(); i++) {
            WriteLedger.Revert r = reverts.get(i);
            if (i > 0) b.append(", ");
            b.append(r.describe());
        }
        return b.append(". It probably saves its config when the server stops: change these while the server is stopped.").toString();
    }

    public static String sidecarNote(ModEntry m) {
        if (m.sidecarRejected()) return "Its sidecar was rejected (" + truncate(m.sidecarErrors().get(0), 120) + "; see the server log), so controls are inferred.";
        String live = m.hasHook() ? "Changes apply live where the mod allows." : "Changes take effect after a restart unless marked otherwise.";
        if (m.hasSidecar()) return "Labels from the mod's sidecar. " + live;
        return "No sidecar: controls are inferred from the values. " + live;
    }

    /** Most items a list row shows before "and N more". */
    public static final int MAX_LIST_ITEMS = 12;

    /** A list's items, one per line ({@code CORE.md}, 9.6), or "(empty)". */
    public static String listText(Object value) {
        List<?> items = value instanceof List<?> l ? l : List.of();
        if (items.isEmpty()) return "(empty)";
        List<String> lines = new ArrayList<>();
        for (int i = 0; i < items.size() && i < MAX_LIST_ITEMS; i++) lines.add(truncate(String.valueOf(items.get(i)), MAX_DISPLAY));
        if (items.size() > MAX_LIST_ITEMS) lines.add("and " + (items.size() - MAX_LIST_ITEMS) + " more (/modsettings show <mod> <key> lists them all)");
        return String.join("\n", lines);
    }

    public static String truncate(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max - 3) + "...";
    }

    /** A number from an event value (range not checked), or null. */
    static Double number(Object o) {
        if (o instanceof Number n && !(o instanceof Boolean) && !Double.isNaN(n.doubleValue()) && !Double.isInfinite(n.doubleValue())) return n.doubleValue();
        if (o instanceof String s) {
            try {
                return Double.parseDouble(s.trim());
            } catch (NumberFormatException e) {
                return null;
            }
        }
        return null;
    }

    // ---- the snapshot ---------------------------------------------------------------------------------

    /** One entry of the mod list. */
    public record ModRow(String id, String label, boolean selected) {}

    /**
     * One settings row. {@code shown}: the draft's value, else the stored one. {@code minusEnabled}/{@code plusEnabled}:
     * only meaningful when {@code stepper}. {@code readOnlyText}: the value as text for a read-only row, and for a row
     * the viewer can't change. {@code changeable}: the viewer may change it (draw it as read-only when false).
     * {@code tag}: "Operators only", "Moderators only" or "Moderators change this", or null; {@code hint} already starts with it.
     */
    public record Row(Control control, String key, String label, String tooltip, String hint, Control.Kind kind, Object shown,
                      boolean changed, boolean editable, boolean stepper, boolean minusEnabled, boolean plusEnabled, String readOnlyText,
                      boolean changeable, String tag) {}

    /** A titled group of rows; {@code title} is null for a group without a header. */
    public record Group(String title, String description, List<Row> rows) {}

    /**
     * Everything a renderer draws. {@code note}: a single line instead of rows (a read error, or nothing to
     * show), or null. {@code windowNote}: the adapter's line above the settings, or null.
     */
    public record Snapshot(List<ModRow> mods, String modCount, String title, String meta, String sidecarNote, String windowNote, String note,
                           boolean restartBanner, String restartText, boolean revertBanner, String revertText,
                           List<Group> groups, String status, boolean applyEnabled, boolean revertEnabled, boolean resetEnabled) {}
}
