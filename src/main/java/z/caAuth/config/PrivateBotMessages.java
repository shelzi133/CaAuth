package z.caAuth.config;

import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.logging.Level;

public final class PrivateBotMessages {

    public static final String PATH = "module/privates/privates-messages.yml";
    private static final String RESOURCE = "defaults/messages/" + PATH;
    private static final List<String> EDITABLE_SETTINGS = List.of("world-aliases", "layout.detail-rows");

    private final JavaPlugin plugin;
    private final YamlConfiguration defaults;
    private volatile YamlConfiguration config;

    public PrivateBotMessages(JavaPlugin plugin) {
        this.plugin = plugin;
        try (InputStream input = plugin.getResource(RESOURCE)) {
            if (input == null) {
                throw new IllegalStateException("Missing resource " + RESOURCE);
            }
            defaults = new YamlConfiguration();
            defaults.load(new InputStreamReader(input, StandardCharsets.UTF_8));
        } catch (IOException | InvalidConfigurationException e) {
            throw new IllegalStateException("Could not load " + RESOURCE, e);
        }
        config = defaults;
        reload();
    }

    public boolean reload() {
        Path file = plugin.getDataFolder().toPath().resolve(PATH);
        try {
            if (Files.notExists(file)) {
                Files.createDirectories(file.getParent());
                try (InputStream input = plugin.getResource(RESOURCE)) {
                    Files.copy(input, file);
                }
            }
            YamlConfiguration next = new YamlConfiguration();
            next.load(file.toFile());
            boolean updated = addMissingSettings(next);
            next.setDefaults(defaults);
            config = next;
            if (updated) {
                ModuleConfigurer.saveMigrationFile(file, next.saveToString());
            }
            return true;
        } catch (IOException | InvalidConfigurationException e) {
            plugin.getLogger().log(Level.WARNING, "Could not reload " + PATH, e);
            return false;
        }
    }

    private boolean addMissingSettings(YamlConfiguration next) {
        boolean updated = false;
        for (String path : EDITABLE_SETTINGS) {
            if (!next.contains(path)) {
                next.set(path, defaults.getList(path));
                next.setComments(path, defaults.getComments(path));
                updated = true;
            }
        }
        return addMissingWorldNames(next) || updated;
    }

    private boolean addMissingWorldNames(YamlConfiguration next) {
        List<?> entries = next.getList("world-aliases");
        if (entries == null) {
            return false;
        }
        List<Object> updated = new ArrayList<>(entries.size());
        boolean changed = false;
        for (Object entry : entries) {
            if (entry instanceof Map<?, ?> world && world.get("world") instanceof String name
                    && !world.containsKey("display-name")) {
                String display = defaultWorldName(name, world);
                if (!display.equals(name)) {
                    Map<Object, Object> values = new LinkedHashMap<>(world);
                    values.put("display-name", display);
                    updated.add(values);
                    changed = true;
                    continue;
                }
            }
            updated.add(entry);
        }
        if (changed) {
            next.set("world-aliases", updated);
        }
        return changed;
    }

    public String text(String key, String... placeholders) {
        String template = config.getString(key);
        if (template == null || template.isBlank()) {
            template = defaults.getString(key, "");
        }
        for (int i = 0; i < placeholders.length; i += 2) {
            template = template.replace("{" + placeholders[i] + "}", placeholders[i + 1]);
        }
        return template;
    }

    public String result(String code, String fallback) {
        if (code.isEmpty()) {
            return fallback;
        }
        String message = config.getString("results." + code);
        return message == null || message.isBlank() ? fallback : message;
    }

    public List<List<String>> detailRows() {
        List<List<String>> rows = parseRows(config.getList("layout.detail-rows"));
        return rows != null ? rows : parseRows(defaults.getList("layout.detail-rows"));
    }

    /** Returns null when a nickname points at more than one world. */
    public String resolveWorld(String name) {
        Set<String> worlds = new HashSet<>();
        Set<String> aliases = new HashSet<>();
        for (var entry : config.getMapList("world-aliases")) {
            if (!(entry.get("world") instanceof String world) || world.isBlank()) {
                continue;
            }
            if (world.equals(name)) {
                return world;
            }
            if (world.equalsIgnoreCase(name)) {
                worlds.add(world);
            }
            if (name.equalsIgnoreCase(displayName(entry))
                    || entry.get("aliases") instanceof List<?> names
                    && names.stream().anyMatch(alias -> alias instanceof String text && text.strip().equalsIgnoreCase(name))) {
                aliases.add(world);
            }
        }
        Set<String> matches = worlds.isEmpty() ? aliases : worlds;
        if (matches.isEmpty()) {
            return name;
        }
        return matches.size() == 1 ? matches.iterator().next() : null;
    }

    public String worldDisplayName(String world) {
        for (var entry : config.getMapList("world-aliases")) {
            if (world.equals(entry.get("world"))) {
                String display = displayName(entry);
                return display != null ? display : defaultWorldName(world, entry);
            }
        }
        return defaultWorldName(world, Map.of());
    }

    private String defaultWorldName(String world, Map<?, ?> entry) {
        for (var standard : defaults.getMapList("world-aliases")) {
            if (world.equals(standard.get("world"))) {
                String display = displayName(standard);
                if (display != null) {
                    return display;
                }
            }
        }
        if (entry.get("aliases") instanceof List<?> aliases) {
            for (Object alias : aliases) {
                if (alias instanceof String name && !name.isBlank()) {
                    return name.strip();
                }
            }
        }
        return world;
    }

    private static String displayName(Map<?, ?> entry) {
        return entry.get("display-name") instanceof String name && !name.isBlank() ? name.strip() : null;
    }

    private static List<List<String>> parseRows(List<?> configured) {
        if (configured == null || configured.size() > 4) {
            return null;
        }
        List<List<String>> rows = new ArrayList<>();
        for (Object entry : configured) {
            if (!(entry instanceof List<?> row) || row.size() > 5) {
                return null;
            }
            List<String> keys = new ArrayList<>();
            for (Object value : row) {
                if (!(value instanceof String key)) {
                    return null;
                }
                keys.add(key);
            }
            rows.add(keys);
        }
        return rows;
    }
}
