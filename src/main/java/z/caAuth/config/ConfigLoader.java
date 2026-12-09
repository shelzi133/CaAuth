package z.caAuth.config;

import eu.okaeri.configs.ConfigManager;
import eu.okaeri.configs.OkaeriConfig;
import eu.okaeri.configs.yaml.bukkit.YamlBukkitConfigurer;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;

public final class ConfigLoader {

    private ConfigLoader() {
    }

    public static <T extends OkaeriConfig> T load(JavaPlugin plugin, Class<T> type, String path) {
        File file = new File(plugin.getDataFolder(), ModuleConfigurer.primary(path));
        File folder = file.getParentFile();
        if (!folder.exists()) {
            folder.mkdirs();
        }
        try {
            ModuleConfigurer.migrate(plugin.getDataFolder().toPath());
            return ConfigManager.create(type, it -> {
                it.withConfigurer(ModuleConfigurer.supports(path) ? new ModuleConfigurer(plugin.getDataFolder().toPath(), path) : new YamlBukkitConfigurer());
                if(ModuleConfigurer.supports(path)) {
                    var defaults=new ModuleConfigurer(plugin.getDataFolder().toPath(),path).loadMessageDefaults(it.getDeclaration());
                    var allowed=new java.util.HashSet<String>();
                    for(var field:type.getFields()) {
                        allowed.add(field.getName());
                        allowed.add(field.getName().replaceAll("([a-z0-9])([A-Z])","$1-$2").toLowerCase(java.util.Locale.ROOT));
                    }
                    defaults.keySet().retainAll(allowed);
                    it.load(defaults);
                }
                it.withBindFile(file);
                it.withRemoveOrphans(false);
                if (!file.exists() && ModuleConfigurer.supports(path)) {
                    java.nio.file.Files.createFile(file.toPath());
                    it.load(true);
                } else {
                    it.saveDefaults();
                    it.load(true);
                }
            });
        } catch (Exception e) {
            throw new IllegalStateException("Не удалось загрузить " + path + ": " + e.getMessage(), e);
        }
    }
}
