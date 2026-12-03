package modsettings.app;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import modsettings.json.Json;
import modsettings.model.Control;
import modsettings.model.ControlInference;
import modsettings.model.Sidecar;
import modsettings.model.Tier;
import modsettings.model.WriteLedger;

/**
 * The text side of {@code /modsettings}, for the server console and for players who prefer typing:
 * {@code list}, {@code show <mod>}, {@code set <mod> <key> <value>}, {@code reload}, {@code access}. Each adapter splits the
 * typed line by its game's rules and passes the arguments here; what the bare command does (open the window,
 * or print the usage) is the adapter's business too.
 */
public final class TextCommands {
    private final SettingsController controller;
    private final Runnable rediscover;
    private final List<String> usage;
    private final OwnConfig own;

    /** {@code usage}: the help lines, naming the commands the adapter registered. */
    public TextCommands(SettingsController controller, Runnable rediscover, List<String> usage) {
        this(controller, rediscover, usage, null);
    }

    /** {@code own}: Mod Settings Manager's own config, for {@code access}; null where the game keeps it elsewhere. */
    public TextCommands(SettingsController controller, Runnable rediscover, List<String> usage, OwnConfig own) {
        this.controller = controller;
        this.rediscover = rediscover;
        this.usage = List.copyOf(usage);
        this.own = own;
    }

    public List<String> usage() {
        return usage;
    }

    public CompletableFuture<List<String>> run(Actor actor, List<String> args) {
        // Below WindowFor, every subcommand gives the same answer (OP-ONLY.md, section 3).
        if (!controller.windowOpenTo(actor)) return done(List.of(SettingsController.NOT_AVAILABLE));
        if (args.isEmpty() || args.get(0).equalsIgnoreCase("help")) return done(usage);
        String sub = args.get(0).toLowerCase(Locale.ROOT);
        switch (sub) {
            case "list" -> {
                List<String> out = new ArrayList<>();
                List<ModEntry> mods = controller.mods(actor);
                out.add(mods.size() + (mods.size() == 1 ? " mod" : " mods") + " with settings:");
                for (ModEntry m : mods) {
                    String tags = (m.hasSidecar() ? " [sidecar]" : m.sidecarRejected() ? " [sidecar rejected]" : "") + (m.hasHook() ? " [live]" : "")
                        + (controller.visibleKeys(m, actor, controller.restartPendingKeys(m.id())).isEmpty() ? "" : " [restart needed]")
                        + (controller.visibleKeys(m, actor, controller.couldNotApplyKeys(m.id())).isEmpty() ? "" : " [could not apply]")
                        + (visibleReverts(m, actor).isEmpty() ? "" : " [put back]");
                    out.add("  " + m.id() + (m.version() == null ? "" : " " + m.version()) + tags);
                }
                return done(out);
            }
            case "show" -> {
                if (args.size() < 2) return done(List.of("Usage: /modsettings show <mod> [<key>]"));
                Optional<ModEntry> m = controller.mod(args.get(1), actor);
                if (m.isEmpty()) return done(List.of(notFound(args.get(1))));
                ModView v = controller.view(m.get(), actor);
                if (args.size() >= 3) return done(showKey(m.get(), v, String.join(" ", args.subList(2, args.size()))));
                List<String> out = new ArrayList<>();
                out.add(m.get().id() + "  " + m.get().location());
                if (v.error() != null) out.add("  " + v.error());
                for (ControlInference.Group g : v.groups()) {
                    if (g.title() != null) out.add("[" + g.title() + "]");
                    for (Control c : g.controls()) {
                        String hint = c.hint();
                        String tag = tag(v.tiers(c.key()));
                        String shown = c.kind() == Control.Kind.ENUM && c.value() instanceof String sv ? Json.write(sv) + optionLabelSuffix(c, sv) : Json.write(c.value());
                        out.add("  " + c.key() + " = " + shown + "  (" + c.kind().name().toLowerCase(Locale.ROOT)
                            + (hint.isEmpty() ? "" : ", " + hint) + (c.options() == null ? "" : ", one of " + modsettings.model.Values.optionList(c))
                            + (tag == null ? "" : ", " + tag.toLowerCase(Locale.ROOT)) + ")");
                    }
                }
                List<String> pending = controller.visibleKeys(m.get(), actor, controller.restartPendingKeys(m.get().id()));
                if (!pending.isEmpty()) out.add("Restart needed for: " + String.join(", ", pending));
                List<String> rejected = controller.visibleKeys(m.get(), actor, controller.couldNotApplyKeys(m.get().id()));
                if (!rejected.isEmpty()) out.add("Could not apply (saved, but the mod rejected them; see the server log): " + String.join(", ", rejected));
                var reverts = visibleReverts(m.get(), actor);
                if (!reverts.isEmpty()) {
                    out.add("Put back: after the last restart this mod put back " + String.join(", ", reverts.stream().map(r -> r.describe()).toList())
                        + ". It probably saves its config when the server stops: change these while the server is stopped.");
                }
                return done(out);
            }
            case "set" -> {
                if (args.size() < 4) return done(List.of("Usage: /modsettings set <mod> <key> <value>"));
                Optional<ModEntry> m = controller.mod(args.get(1), actor);
                if (m.isEmpty()) return done(List.of(notFound(args.get(1))));
                String value = String.join(" ", args.subList(3, args.size()));
                return controller.set(actor, m.get(), args.get(2), value).thenApply(r -> {
                    List<String> out = new ArrayList<>();
                    out.add(r.message());
                    if (r.errors().size() > 1) for (String e : r.errors()) out.add("  " + e);
                    if (!r.restartKeys().isEmpty()) out.add("Restart needed for: " + String.join(", ", r.restartKeys()));
                    if (!r.failedKeys().isEmpty()) out.add("Could not apply: " + String.join(", ", r.failedKeys()));
                    return out;
                });
            }
            case "add", "remove" -> {
                if (args.size() < 4) return done(List.of("Usage: /modsettings " + sub + " <mod> <key> <item>"));
                Optional<ModEntry> m = controller.mod(args.get(1), actor);
                if (m.isEmpty()) return done(List.of(notFound(args.get(1))));
                // The item is the rest of the line, as the game's own argument handling left it.
                String item = String.join(" ", args.subList(3, args.size()));
                return controller.changeList(actor, m.get(), args.get(2), item, sub.equals("add")).thenApply(r -> {
                    List<String> out = new ArrayList<>();
                    out.add(r.message());
                    if (!r.restartKeys().isEmpty()) out.add("Restart needed for: " + String.join(", ", r.restartKeys()));
                    if (!r.failedKeys().isEmpty()) out.add("Could not apply: " + String.join(", ", r.failedKeys()));
                    return out;
                });
            }
            case "reload" -> {
                if (!controller.isOperator(actor)) return done(List.of("Only operators, or players with the " + SettingsController.PERMISSION + " permission, can reload."));
                rediscover.run();
                return done(List.of("Found " + controller.mods().size() + " mods with settings."));
            }
            case "access" -> {
                return done(access(actor, args));
            }
            default -> {
                return null; // not a subcommand: the caller treats it as a mod name for the window
            }
        }
    }

    /** {@code access}, {@code access <entry> moderator|operator|clear} (OP-ONLY.md, section 3). Operators only. */
    private List<String> access(Actor actor, List<String> args) {
        if (!controller.isOperator(actor)) {
            return List.of("Only operators, or players with the " + SettingsController.PERMISSION + " permission, can change who sees settings.");
        }
        if (own == null) return List.of("Change Access in Mod Settings Manager's own settings on this game.");
        if (args.size() == 1) {
            List<String> lines = controller.accessRules().describe();
            List<String> out = new ArrayList<>();
            out.add(lines.isEmpty() ? "No Access entries: each mod's own access and edit apply." : "Access (each entry raises who sees and changes it):");
            out.addAll(lines);
            out.add("WindowFor: " + controller.accessRules().windowFor().id);
            return out;
        }
        if (args.size() != 3) return List.of("Usage: /modsettings access [<mod id> | <mod id>/<key>] [moderator | operator | clear]");
        String entry = args.get(1);
        String what = args.get(2).toLowerCase(Locale.ROOT);
        Tier tier = what.equals("clear") ? null : Tier.of(what);
        if (tier == Tier.EVERYONE || tier == null && !what.equals("clear")) {
            return List.of("Use moderator, operator or clear. Access only raises: everyone is the default.");
        }
        AccessRules.Entry parsed = AccessRules.Entry.parse(entry);
        if (parsed.modId().isBlank() || parsed.key() != null && parsed.key().isBlank()) return List.of("An entry is a mod id, or <mod id>/<key>.");
        Tier before = controller.accessRules().entries().get(entry);
        if (tier == null && before == null) return List.of("No Access entry " + entry + ".");
        String problem = own.setAccess(entry, tier);
        if (problem != null) return List.of("Could not change Access: " + problem);
        controller.setAccessRules(own.rules());
        controller.logOwnChange(actor, OwnConfig.ACCESS + " " + entry, before == null ? null : before.id, tier == null ? null : tier.id, own.file().toString());
        boolean known = controller.mods().stream().anyMatch(m -> m.id().equals(parsed.modId()));
        String note = known ? "" : " No mod with settings has the id " + parsed.modId() + " right now (ids are compared exactly).";
        return List.of((tier == null ? "Cleared Access for " + entry + "." : "Access for " + entry + ": " + tier.id + ".") + note);
    }

    /** {@code show <mod> <key>}: a list's items, one per line; any other key as {@code key = value}. */
    private static List<String> showKey(ModEntry mod, ModView v, String key) {
        if (v.error() != null) return List.of(v.error());
        Control c = v.control(key);
        if (c == null) return List.of(SettingsController.noSetting(mod, key));
        if (c.kind() != Control.Kind.LIST) {
            String shown = c.kind() == Control.Kind.ENUM && c.value() instanceof String sv ? Json.write(sv) + optionLabelSuffix(c, sv) : Json.write(c.value());
            return List.of(c.key() + " = " + shown);
        }
        List<String> out = new ArrayList<>();
        List<?> items = c.value() instanceof List<?> l ? l : List.of();
        out.add(c.key() + (items.isEmpty() ? ": empty" : ": " + items.size() + (items.size() == 1 ? " item" : " items")));
        for (Object o : items) out.add("  " + o);
        return out;
    }

    private static String optionLabelSuffix(Control c, String value) {
        String l = c.optionLabel(value);
        return l.equals(value) ? "" : " (" + l + ")";
    }

    private List<WriteLedger.Revert> visibleReverts(ModEntry m, Actor actor) {
        Tier t = controller.tierOf(actor);
        return controller.reverts(m.id()).stream().filter(r -> controller.tiersOf(m, r.key()).visibleTo(t)).toList();
    }

    /**
     * The row's tag (OP-ONLY.md, section 4): "Operators only" or "Moderators only" by access, or "Moderators change
     * this" by edit when it differs from access. Null for the default.
     */
    public static String tag(Sidecar.Tiers t) {
        if (t.access() == Tier.OPERATOR) return "Operators only";
        if (t.access() == Tier.MODERATOR) return "Moderators only";
        if (t.edit() == Tier.MODERATOR) return "Moderators change this";
        return null;
    }

    private String notFound(String q) {
        return "No mod with settings matches \"" + q + "\". Try /modsettings list.";
    }

    private static CompletableFuture<List<String>> done(List<String> lines) {
        return CompletableFuture.completedFuture(lines);
    }
}
