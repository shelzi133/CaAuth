package z.caAuth.admin;

import org.bukkit.plugin.java.JavaPlugin;
import z.caAuth.account.BindingType;
import z.caAuth.config.MainConfig;

import java.io.File;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Properties;
import java.util.Set;

public class AdminAccounts {

    private final JavaPlugin plugin;
    private final MainConfig mainConfig;
    private final File file;
    private final Properties learned = new Properties();

    public AdminAccounts(JavaPlugin plugin, MainConfig mainConfig) {
        this.plugin = plugin;
        this.mainConfig = mainConfig;
        this.file = new File(plugin.getDataFolder(), "admin-ids.properties");
        if (file.exists()) {
            try (Reader reader = Files.newBufferedReader(file.toPath(), StandardCharsets.UTF_8)) {
                learned.load(reader);
            } catch (Exception e) {
                plugin.getLogger().warning("Не удалось прочитать " + file.getName() + ": " + e.getMessage());
            }
        }
    }

    public boolean isAdmin(BindingType type, String id) {
        if (id == null || id.isBlank()) {
            return false;
        }
        for (String entry : entries(type)) {
            String tag = normalize(entry);
            if (tag.equals(id) || id.equals(learned.getProperty(key(type, tag)))) {
                return true;
            }
        }
        return false;
    }

    public void learn(BindingType type, String id, String username) {
        if (id == null || username == null || username.isBlank()) {
            return;
        }
        String tag = normalize(username);
        if (!entries(type).stream().map(this::normalize).toList().contains(tag)) {
            return;
        }
        String key = key(type, tag);
        synchronized (learned) {
            String existing = learned.getProperty(key);
            if (existing != null && !existing.isBlank()) {
                if (!existing.equals(id)) {
                    plugin.getLogger().warning("Попытка перезаписи админского ID для тега '" + tag + "' (" + type.getId()
                            + "): текущий ID " + existing + ", отклонено изменение на " + id
                            + ". Рекомендуется указывать числовые ID админов в config.yml.");
                }
                return;
            }
            learned.setProperty(key, id);
            save();
        }
    }

    public boolean isNotifying(BindingType type, String id) {
        return Boolean.parseBoolean(learned.getProperty(notifyKey(type, id), "false"));
    }

    public boolean toggleNotifying(BindingType type, String id) {
        synchronized (learned) {
            boolean enabled = !isNotifying(type, id);
            learned.setProperty(notifyKey(type, id), String.valueOf(enabled));
            save();
            return enabled;
        }
    }

    public Set<String> ids(BindingType type) {
        Set<String> result = new LinkedHashSet<>();
        for (String entry : entries(type)) {
            String tag = normalize(entry);
            if (isNumeric(tag)) {
                result.add(tag);
                continue;
            }
            String id = learned.getProperty(key(type, tag));
            if (id != null) {
                result.add(id);
            }
        }
        return result;
    }

    private List<String> entries(BindingType type) {
        List<String> list = type == BindingType.DISCORD ? mainConfig.admins.discord : mainConfig.admins.telegram;
        return list == null ? List.of() : list;
    }

    private String normalize(String value) {
        String trimmed = value.trim();
        if (trimmed.startsWith("@")) {
            trimmed = trimmed.substring(1);
        }
        return isNumeric(trimmed) ? trimmed : trimmed.toLowerCase(Locale.ROOT);
    }

    private boolean isNumeric(String value) {
        return !value.isEmpty() && value.chars().allMatch(Character::isDigit);
    }

    private String key(BindingType type, String tag) {
        return type.getId() + "." + tag;
    }

    private String notifyKey(BindingType type, String id) {
        return "notify." + type.getId() + "." + id;
    }

    private void save() {
        try (Writer writer = Files.newBufferedWriter(file.toPath(), StandardCharsets.UTF_8)) {
            learned.store(writer, "CaAuth: ID админов, найденные по тегу");
        } catch (Exception e) {
            plugin.getLogger().warning("Не удалось сохранить " + file.getName() + ": " + e.getMessage());
        }
    }
}
