package modsettings.store;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import modsettings.json.Json;
import modsettings.model.Changes;
import modsettings.model.ConfigFile;
import modsettings.model.KeyPath;

/**
 * A mod's settings in a JSON file (CORE.md, 2.4). Applying reads the file again, writes only the changed keys
 * (keeping key order and unknown keys), backs it up as {@code .msm-bak} and writes through a temp file.
 * Every key it writes is APPLIED; a mod may still put a value back later, so the put-back check applies.
 */
public final class JsonFileStore implements SettingsStore {
    private final Path file;
    private final String missingHint;

    /** {@code missingHint}: what to tell people when the file doesn't exist yet ("Start the server once so the mod writes it."). */
    public JsonFileStore(Path file, String missingHint) {
        this.file = file;
        this.missingHint = missingHint;
    }

    public Path file() {
        return file;
    }

    @Override
    public StoreRead read() {
        if (!Files.isRegularFile(file)) {
            return StoreRead.failed("No config file yet at " + file + "." + (missingHint == null ? "" : " " + missingHint));
        }
        try {
            ConfigFile.Read r = ConfigFile.read(file);
            return new StoreRead(r.config(), r.indent(), Map.of(), null);
        } catch (IOException e) {
            return StoreRead.failed("Cannot read " + file + ": " + e.getMessage());
        } catch (Json.ParseException e) {
            return StoreRead.failed(file.getFileName() + " is not valid JSON: " + e.getMessage());
        }
    }

    @Override
    public StoreResult apply(List<Changes.Change> changes) {
        ConfigFile.Read now;
        try {
            now = Files.isRegularFile(file) ? ConfigFile.read(file) : new ConfigFile.Read(new LinkedHashMap<>(), "  ");
        } catch (IOException | RuntimeException e) {
            return StoreResult.failed("Cannot read " + file + " now: " + e.getMessage());
        }
        Map<String, Object> before = new LinkedHashMap<>();
        for (Changes.Change ch : changes) {
            KeyPath.get(now.config(), ch.key()).ifPresent(v -> before.put(ch.key(), v));
        }
        try {
            Changes.applyTo(now.config(), changes);
            ConfigFile.write(file, now.config(), now.indent());
        } catch (IOException | RuntimeException e) {
            return StoreResult.failed("Could not write " + file.getFileName() + ": " + e.getMessage());
        }
        Map<String, KeyOutcome> out = new LinkedHashMap<>();
        for (Changes.Change ch : changes) out.put(ch.key(), KeyOutcome.applied(ch.newValue()));
        return new StoreResult(out, before, null);
    }

    @Override
    public String location() {
        return file.toString();
    }

    @Override
    public boolean needsPutBackCheck() {
        return true;
    }

    @Override
    public boolean present() {
        return Files.isRegularFile(file);
    }
}
