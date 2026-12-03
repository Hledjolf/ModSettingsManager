package modsettings.ui;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import modsettings.app.Actor;
import modsettings.app.ApplyResult;
import modsettings.app.ModEntry;
import modsettings.app.ModView;
import modsettings.app.SettingsController;
import modsettings.model.Control;
import modsettings.model.Steps;

/**
 * The Hytale renderer of one player's settings window: draws the core's {@link WindowModel} as {@code .ui}
 * commands ({@link UiOps}) and turns the page's events into the model's actions.
 *
 * <p>Each control sends its value on change ({@code edit}), which marks the row as changed. Apply also
 * captures every control's current value in its own event, so an edit event dropped by the client's
 * acknowledgement gate never loses a value. Every re-render of the right side bumps a generation number;
 * events from an older render are ignored (a Hytale workaround for dropped events).
 */
public final class SettingsWindow {
    public static final String DIR = "ModSettings/";
    public static final String DOC = DIR + "Window.ui";
    public static final String MOD_ROW = DIR + "ModRow.ui";
    public static final String SECTION_ROW = DIR + "SectionRow.ui";
    public static final String NOTE_ROW = DIR + "NoteRow.ui";
    public static final String BOOL_ROW = DIR + "BoolRow.ui";
    public static final String INT_ROW = DIR + "IntRow.ui";
    public static final String FLOAT_ROW = DIR + "FloatRow.ui";
    public static final String INT_WIDE_ROW = DIR + "IntWideRow.ui";
    public static final String FLOAT_WIDE_ROW = DIR + "FloatWideRow.ui";
    public static final String TEXT_ROW = DIR + "TextRow.ui";
    public static final String ENUM_ROW = DIR + "EnumRow.ui";
    public static final String READONLY_ROW = DIR + "ReadOnlyRow.ui";
    public static final String FOOTER = DIR + "Footer.ui";

    /** Every document the window uses (the adapter checks they are registered). */
    public static final List<String> DOCUMENTS = List.of(DOC, MOD_ROW, SECTION_ROW, NOTE_ROW, BOOL_ROW, INT_ROW, FLOAT_ROW, INT_WIDE_ROW, FLOAT_WIDE_ROW, TEXT_ROW, ENUM_ROW, READONLY_ROW, FOOTER);

    static final int MAX_DISPLAY = WindowModel.MAX_DISPLAY;

    private final WindowModel model;
    /** Row index of each editable control in the current render. */
    private final Map<String, Integer> rowOf = new LinkedHashMap<>();
    private final java.util.Set<String> markedChanged = new HashSet<>();
    /** Stepper buttons shown disabled, as "key-" / "key+". */
    private final java.util.Set<String> stepDisabled = new HashSet<>();
    private int gen;

    public SettingsWindow(SettingsController controller, Actor actor, String initialMod) {
        this.model = new WindowModel(controller, actor, initialMod);
    }

    public WindowModel model() {
        return model;
    }

    public boolean canEdit() {
        return model.canEdit();
    }

    public ModEntry selected() {
        return model.selected();
    }

    public ModView view() {
        return model.view();
    }

    public Map<String, Object> draft() {
        return model.draft();
    }

    public int generation() {
        return gen;
    }

    public String status() {
        return model.status();
    }

    /** The last Apply's result, for scenarios. */
    public ApplyResult lastResult() {
        return model.lastResult();
    }

    /** Everything after the main document is appended: static bindings plus both panels. */
    public synchronized UiOps open() {
        UiOps ops = new UiOps();
        ops.set("#Search.Value", model.query());
        ops.bind("#Search", "ValueChanged", Map.of("Action", "search", "@Query", "#Search.Value"));
        renderModList(ops);
        model.reload();
        renderDetail(ops);
        return ops;
    }

    /** Handles one event from the page. The returned ops are sent as a partial update (possibly none). */
    public synchronized CompletableFuture<UiOps> onEvent(String action, Map<String, Object> data) {
        UiOps ops = new UiOps();
        if (action == null) return CompletableFuture.completedFuture(ops);
        switch (action) {
            case "search" -> {
                model.search(str(data.get("@Query")));
                renderModList(ops);
            }
            case "select" -> {
                if (model.select(str(data.get("Mod")))) {
                    renderModList(ops);
                    renderDetail(ops);
                }
            }
            case "edit" -> onEdit(ops, data);
            case "step" -> onStep(ops, data);
            case "revert" -> {
                if (!sameGen(data)) break;
                model.revert();
                renderDetail(ops);
            }
            case "reset" -> {
                if (!sameGen(data) || model.view() == null) break;
                model.reset();
                renderDetail(ops);
            }
            case "apply" -> {
                return onApply(data);
            }
            default -> {
                // unknown actions are ignored
            }
        }
        return CompletableFuture.completedFuture(ops);
    }

    private boolean sameGen(Map<String, Object> data) {
        return String.valueOf(gen).equals(str(data.get("Gen")));
    }

    private void onEdit(UiOps ops, Map<String, Object> data) {
        ModView view = model.view();
        if (!sameGen(data) || view == null) return;
        String key = str(data.get("Key"));
        Control c = view.control(key);
        Integer row = rowOf.get(key);
        if (c == null || row == null || !data.containsKey("@Value")) return;
        Object v = model.edit(key, data.get("@Value"));
        if (Steps.applies(c) && v instanceof Number n) stepButtons(ops, row, c, n.doubleValue(), false);
        boolean changed = model.changed(key);
        if (changed != markedChanged.contains(key)) {
            if (changed) markedChanged.add(key);
            else markedChanged.remove(key);
            ops.visible("#Rows[" + row + "] #Changed", changed);
            ops.text("#Status", changedSummary());
        }
    }

    /**
     * A -/+ click. The event carries the field's current value, so a value typed just before the click is
     * stepped from. The server sets the field to the result; a click the client dropped (the acknowledgement
     * gate) changes neither side, so field and draft never disagree. One step per acknowledged update.
     */
    private void onStep(UiOps ops, Map<String, Object> data) {
        ModView view = model.view();
        if (!sameGen(data) || view == null) return;
        String key = str(data.get("Key"));
        Control c = view.control(key);
        Integer row = rowOf.get(key);
        if (c == null || row == null || !Steps.applies(c)) return;
        int dir = "-1".equals(str(data.get("Dir"))) ? -1 : 1;
        Double next = model.step(key, dir, data.get("@Value"));
        if (next == null) return;
        String sel = "#Rows[" + row + "]";
        ops.set(sel + " #Input.Value", next);
        stepButtons(ops, row, c, next, false);
        boolean changed = model.changed(key);
        if (changed) markedChanged.add(key);
        else markedChanged.remove(key);
        ops.visible(sel + " #Changed", changed);
        ops.text("#Status", changedSummary());
    }

    /** Sets the -/+ buttons' Disabled state; only changes are sent unless {@code force}. */
    private void stepButtons(UiOps ops, int row, Control c, double value, boolean force) {
        for (int dir : new int[] {-1, 1}) {
            setStepDisabled(ops, row, c.key(), dir, !Steps.canStep(c, value, dir), force);
        }
    }

    private void setStepDisabled(UiOps ops, int row, String key, int dir, boolean disabled, boolean force) {
        String id = key + (dir < 0 ? "-" : "+");
        if (force || disabled != stepDisabled.contains(id)) {
            if (disabled) stepDisabled.add(id);
            else stepDisabled.remove(id);
            ops.set("#Rows[" + row + "] " + (dir < 0 ? "#Minus" : "#Plus") + ".Disabled", disabled);
        }
    }

    private String changedSummary() {
        return WindowModel.changedSummary(markedChanged.size());
    }

    private CompletableFuture<UiOps> onApply(Map<String, Object> data) {
        if (model.view() == null || model.selected() == null) return CompletableFuture.completedFuture(new UiOps());
        if (!sameGen(data)) {
            UiOps ops = new UiOps();
            model.setStatus("The page was redrawn before that click arrived. Press Apply again.");
            ops.text("#Status", model.status());
            return CompletableFuture.completedFuture(ops);
        }
        Map<String, Object> captured = new LinkedHashMap<>();
        for (var e : rowOf.entrySet()) {
            Object v = data.get("@V" + e.getValue());
            if (v != null) captured.put(e.getKey(), v);
        }
        return model.apply(captured).thenApply(r -> {
            synchronized (this) {
                return afterApply(r);
            }
        });
    }

    private UiOps afterApply(ApplyResult r) {
        UiOps ops = new UiOps();
        model.applied(r);
        if (r.status() == ApplyResult.Status.WRITTEN) {
            renderModList(ops);
            renderDetail(ops);
        } else {
            ops.text("#Status", model.status());
        }
        return ops;
    }

    /** The mod list for the current search text (the page sends it once typing pauses). */
    public synchronized UiOps modListOps() {
        UiOps ops = new UiOps();
        renderModList(ops);
        return ops;
    }

    // ---- rendering --------------------------------------------------------------------------------------

    void renderModList(UiOps ops) {
        List<ModEntry> list = model.visibleMods();
        ops.clear("#ModList");
        ModEntry selected = model.selected();
        for (int i = 0; i < list.size(); i++) {
            ModEntry m = list.get(i);
            String sel = "#ModList[" + i + "]";
            ops.append("#ModList", MOD_ROW);
            ops.text(sel + " #Button", model.modLabel(m));
            ops.set(sel + " #Button.Disabled", selected != null && selected.id().equals(m.id()));
            ops.bind(sel + " #Button", "Activating", Map.of("Action", "select", "Mod", m.id()));
        }
        ops.text("#ModCount", model.modCount());
    }

    /** Redraws the right side from the model's current view (actions that change it read the store first). */
    void renderDetail(UiOps ops) {
        gen++;
        rowOf.clear();
        markedChanged.clear();
        stepDisabled.clear();
        ops.clear("#Rows");
        ops.clear("#Footer");
        WindowModel.Snapshot s = model.snapshot();
        if (model.selected() == null) {
            ops.text("#ModName", s.title());
            ops.text("#ModMeta", s.meta());
            ops.text("#SidecarNote", "");
            ops.visible("#RestartBanner", false);
            ops.visible("#RevertBanner", false);
            ops.text("#Status", s.status());
            return;
        }
        ops.text("#ModName", s.title());
        ops.text("#ModMeta", s.meta());
        ops.text("#SidecarNote", s.sidecarNote());
        ops.visible("#RestartBanner", s.restartBanner());
        ops.text("#RestartText", s.restartText());
        ops.visible("#RevertBanner", s.revertBanner());
        ops.text("#RevertText", s.revertText());

        int row = 0;
        if (s.note() != null) {
            ops.append("#Rows", NOTE_ROW);
            ops.text("#Rows[" + row + "] #Text", s.note());
            row++;
        }
        for (WindowModel.Group g : s.groups()) {
            if (g.title() != null) {
                ops.append("#Rows", SECTION_ROW);
                ops.text("#Rows[" + row + "] #Title", g.title());
                ops.text("#Rows[" + row + "] #Description", g.description() == null ? "" : g.description());
                row++;
            }
            for (WindowModel.Row r : g.rows()) {
                renderControl(ops, row, r);
                row++;
            }
        }

        ops.append("#Footer", FOOTER);
        Map<String, String> applyData = new LinkedHashMap<>();
        applyData.put("Action", "apply");
        applyData.put("Gen", String.valueOf(gen));
        for (var e : rowOf.entrySet()) applyData.put("@V" + e.getValue(), "#Rows[" + e.getValue() + "] #Input.Value");
        ops.bind("#Footer[0] #ApplyButton", "Activating", applyData);
        ops.bind("#Footer[0] #RevertButton", "Activating", Map.of("Action", "revert", "Gen", String.valueOf(gen)));
        ops.bind("#Footer[0] #ResetButton", "Activating", Map.of("Action", "reset", "Gen", String.valueOf(gen)));
        ops.set("#Footer[0] #ApplyButton.Disabled", !s.applyEnabled());
        ops.set("#Footer[0] #ResetButton.Disabled", !s.resetEnabled());
        ops.set("#Footer[0] #RevertButton.Disabled", !s.revertEnabled());
        ops.text("#Status", s.status());
    }

    /** Longest text, in characters, the normal number field shows whole. */
    static final int NARROW_CHARS = 9;

    /** The row document for a number control: the wide variant when its value, min or max needs more than {@link #NARROW_CHARS}. */
    static String numberRow(Control c, Object shown) {
        boolean wide = chars(shown instanceof Number n ? n.doubleValue() : null) > NARROW_CHARS
                || chars(c.min()) > NARROW_CHARS || chars(c.max()) > NARROW_CHARS;
        if (c.kind() == Control.Kind.INT) return wide ? INT_WIDE_ROW : INT_ROW;
        return wide ? FLOAT_WIDE_ROW : FLOAT_ROW;
    }

    private static int chars(Double d) {
        if (d == null || d.isNaN() || d.isInfinite()) return 0;
        return new java.math.BigDecimal(d).stripTrailingZeros().toPlainString().length();
    }

    private void renderControl(UiOps ops, int row, WindowModel.Row r) {
        String sel = "#Rows[" + row + "]";
        Control c = r.control();
        Object shown = r.shown();
        // A row the viewer can see but not change is drawn read-only, with its value as text.
        switch (r.changeable() ? r.kind() : Control.Kind.READONLY) {
            case BOOL -> {
                ops.append("#Rows", BOOL_ROW);
                ops.set(sel + " #Input.Value", Boolean.TRUE.equals(shown));
            }
            case INT, FLOAT -> {
                ops.append("#Rows", numberRow(c, shown));
                ops.set(sel + " #Input.Value", shown instanceof Number n ? n.doubleValue() : 0.0);
            }
            case ENUM -> {
                ops.append("#Rows", ENUM_ROW);
                List<UiOps.Entry> entries = new ArrayList<>();
                for (String o : c.options()) entries.add(new UiOps.Entry(c.optionLabel(o), o));
                ops.entries(sel + " #Input", entries);
                ops.set(sel + " #Input.Value", shown == null ? "" : shown.toString());
            }
            case STRING -> {
                ops.append("#Rows", TEXT_ROW);
                ops.set(sel + " #Input.Value", shown == null ? "" : shown.toString());
            }
            case READONLY -> {
                ops.append("#Rows", READONLY_ROW);
                ops.text(sel + " #Value", r.readOnlyText());
            }
        }
        ops.text(sel + " #Label", r.label());
        ops.set(sel + " #Label.TooltipText", r.tooltip());
        ops.text(sel + " #Hint", r.hint());
        ops.visible(sel + " #Changed", r.changed());
        if (r.changed()) markedChanged.add(r.key());
        if (r.editable() && r.changeable()) {
            rowOf.put(r.key(), row);
            ops.bind(sel + " #Input", "ValueChanged", Map.of("Action", "edit", "Key", r.key(), "Gen", String.valueOf(gen), "@Value", sel + " #Input.Value"));
        }
        if (r.stepper()) {
            setStepDisabled(ops, row, r.key(), -1, !r.minusEnabled(), true);
            setStepDisabled(ops, row, r.key(), 1, !r.plusEnabled(), true);
            for (String dir : List.of("-1", "1")) {
                ops.bind(sel + (dir.equals("-1") ? " #Minus" : " #Plus"), "Activating",
                    Map.of("Action", "step", "Key", r.key(), "Dir", dir, "Gen", String.valueOf(gen), "@Value", sel + " #Input.Value"));
            }
        }
    }

    static String tooltip(Control c) {
        return WindowModel.tooltip(c);
    }

    static String sidecarNote(ModEntry m) {
        return WindowModel.sidecarNote(m);
    }

    static String truncate(String s, int max) {
        return WindowModel.truncate(s, max);
    }

    private static String str(Object o) {
        if (o == null) return "";
        if (o instanceof Double d && d == Math.rint(d) && !d.isInfinite()) return Long.toString(d.longValue());
        return o.toString();
    }
}
