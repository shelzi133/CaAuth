package z.caAuth.config;

import eu.okaeri.configs.yaml.bukkit.YamlBukkitConfigurer;
import eu.okaeri.configs.schema.ConfigDeclaration;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

public final class ModuleConfigurer extends YamlBukkitConfigurer {
    private final Path folder;
    private final String source;
    private static final List<String> SOURCES = List.of("config.yml", "auth/auth-config.yml", "auth/auth-messages.yml", "bots/messages.yml", "skins/skins-config.yml", "reports/reports.yml");
    private static final List<String> TARGETS = List.of("config.yml", "messages.yml", "auth/auth-config.yml", "auth/auth-messages.yml", "skins/skins-config.yml", "skins/skins-messages.yml", "reports/report-config.yml", "reports/report-messages.yml", "bank/bank-messages.yml", "titul/titul-messages.yml", "bot-messages.yml");

    public ModuleConfigurer(Path folder, String source) {
        this.folder = folder;
        this.source = source;
    }

    public static boolean supports(String source) { return SOURCES.contains(source); }
    public static String primary(String source) {
        return physical(switch(source) { case "auth/auth-messages.yml" -> "messages.yml"; case "bots/messages.yml" -> "auth/auth-messages.yml"; case "reports/reports.yml" -> "reports/report-config.yml"; default -> source; });
    }
    public static String physical(String path) {
        if(path.startsWith("auth/") || path.startsWith("bank/") || path.startsWith("reports/") || path.startsWith("skins/") || path.startsWith("titul/")) return "module/"+path;
        if(path.equals("bots/roles.yml")) return "module/auth/roles.yml";
        return path;
    }

    private static String physicalKey(String source,String key) {
        if(source.equals("reports/reports.yml") && reportUi(key)) return "reports."+key;
        return source.equals("reports/reports.yml") && key.equals("enabled")?"module.reports.enabled":key;
    }

    private static boolean botUi(String key) {
        String lower=key.toLowerCase(java.util.Locale.ROOT);
        return lower.contains("button") || lower.contains(".colors") || lower.contains(".layout") || lower.contains("style") || lower.startsWith("controls.") || lower.contains("per-row") || lower.contains("perrow") || lower.endsWith("pagesize") || lower.endsWith("page-size") || lower.equals("menu.text");
    }

    private static boolean reportUi(String key) {
        return key.startsWith("discord-") && (key.endsWith("style") || key.endsWith("color") || key.endsWith("per-row")) || key.startsWith("telegram-") && key.endsWith("per-row") || key.equals("button-styles") || key.startsWith("button-styles.") || key.equals("duration-labels") || key.startsWith("duration-labels.");
    }

    private static boolean reportButton(String key) {
        return java.util.Set.of("create","list","previous","next","accept","reject","chat","ban","mute","warn","skip","custom","submit","cancel","reply","notifyOn","notifyOff","confirm","writeReason","back","listItem","refreshEvidence").contains(key);
    }

    private static String target(String source, String key) {
        if(source.equals("bots/messages.yml") && botUi(key)) return "bot-messages.yml";
        if(source.equals("reports/reports.yml") && reportUi(key)) return "bot-messages.yml";
        if (source.equals("auth/auth-messages.yml")) return "messages.yml";
        if (source.equals("reports/reports.yml") && key.equals("enabled")) return "config.yml";
        if (source.equals("reports/reports.yml")) return (key.equals("messages") || key.startsWith("messages.")) ? "reports/report-messages.yml" : "reports/report-config.yml";
        if (source.equals("auth/auth-config.yml") && key.matches("bots\\.(discord|telegram)\\.(token|enabled|guild-id|guildId|fake-online|fakeOnline)")) return "config.yml";
        if (source.equals("bots/messages.yml")) {
            if ((key.equals("skins.layout") || key.startsWith("skins.layout."))) return "skins/skins-config.yml";
            if (key.startsWith("skins.")) return "skins/skins-messages.yml";
            if (key.startsWith("bank.")) return "bank/bank-messages.yml";
            if (key.startsWith("titul.")) return "titul/titul-messages.yml";
            return "auth/auth-messages.yml";
        }
        if (source.equals("skins/skins-config.yml")) {
            if (key.equals("messages") || key.startsWith("messages.") || key.startsWith("labels.") || key.equals("cancel-word")) return "skins/skins-messages.yml";
            if (key.startsWith("gui.") && (key.endsWith("title") || key.endsWith("Title") || key.endsWith("Name") || key.endsWith("Lore") || key.endsWith("-name") || key.endsWith("-lore"))) return "skins/skins-messages.yml";
        }
        return source;
    }

    private static Map<String, Object> flatten(Map<String, Object> map) {
        Map<String, Object> out = new LinkedHashMap<>();
        flatten("", map, out);
        return out;
    }

    private static void flatten(String prefix, Map<?, ?> map, Map<String, Object> out) {
        map.forEach((key, value) -> {
            String path = prefix + key;
            if (value instanceof Map<?, ?> nested && !nested.isEmpty() && !path.equals("messages")) flatten(path + ".", nested, out);
            else out.put(path, path.equals("messages") && value instanceof Map<?, ?> nested ? flatten((Map<String, Object>) nested) : value);
        });
    }

    private static Map<String, Object> plain(ConfigurationSection section) {
        Map<String, Object> out = new LinkedHashMap<>();
        section.getValues(false).forEach((key, value) -> out.put(key, value instanceof ConfigurationSection nested ? plain(nested) : value));
        return out;
    }

    private static YamlConfiguration read(Path path) throws Exception {
        YamlConfiguration yaml = new YamlConfiguration();
        if (Files.exists(path)) yaml.load(path.toFile());
        return yaml;
    }

    public static synchronized void migrate(Path folder) throws Exception {
        Path marker = folder.resolve(".migration-version");
        int version = completedMigration(folder, marker);
        if (version < 2) {
            migrateConfigFiles(folder);
            saveMigrationFile(marker, "2");
        }
        if (version < 3) {
            migrateModules(folder);
            saveMigrationFile(marker, "3");
        }
        if (version < 4) {
            migrateBotUi(folder);
        }
        if (version < 4 || Files.notExists(marker)) {
            saveMigrationFile(marker, "4");
        }
        if (version < 5) {
            migrateBanMessageTemplate(folder);
            saveMigrationFile(marker, "5");
        }
        if (version < 6) {
            migrateFlectone(folder);
            saveMigrationFile(marker, "6");
        }
        if (version < 7) {
            migrateStreamSettings(folder);
            saveMigrationFile(marker, "7");
        }
        if (version < 8) {
            migrateAppealUrls(folder);
            saveMigrationFile(marker, "8");
        }
    }

    private static void migrateAppealUrls(Path folder) throws Exception {
        Path file = folder.resolve("module/flectonepulse/fp-config.yml");
        YamlConfiguration config = read(file);
        String oldUrl = config.getString("appeal-url");
        if (oldUrl == null) return;
        for (String key : List.of("discord-appeal-url", "telegram-appeal-url")) {
            if (!config.contains(key)) config.set(key, oldUrl);
        }
        config.set("appeal-url", null);
        saveMigrationFile(file, config.saveToString());
    }

    private static void migrateStreamSettings(Path folder) throws Exception {
        Path directory = folder.resolve("module/flectonepulse");
        Path configFile = directory.resolve("fp-config.yml");
        YamlConfiguration config = read(configFile);
        if (config.contains("enabled")) {
            Path mainFile = folder.resolve("config.yml");
            YamlConfiguration main = read(mainFile);
            String key = "module.flectonepulse.enabled";
            if (!main.contains(key)) {
                main.set(key, config.get("enabled"));
                saveMigrationFile(mainFile, main.saveToString());
            }
            config.set("enabled", null);
            saveMigrationFile(configFile, config.saveToString());
        }
        Path file = directory.resolve("fp-messages.yml");
        YamlConfiguration messages = read(file);
        boolean changed = false;
        for (String key : List.of("stream-start", "stream-end")) {
            if (!(messages.get(key) instanceof String text)) continue;
            messages.set(key, null);
            messages.set(key + ".description", text);
            FpMessages defaults = new FpMessages();
            var template = key.equals("stream-start") ? defaults.streamStart : defaults.streamEnd;
            messages.set(key + ".title", text.isBlank() ? "" : template.title);
            messages.set(key + ".color", template.color);
            messages.set(key + ".embed", true);
            changed = true;
        }
        if (changed) saveMigrationFile(file, messages.saveToString());
    }

    private static void migrateFlectone(Path folder) throws Exception {
        Path mainFile = folder.resolve("config.yml");
        YamlConfiguration main = read(mainFile);
        String oldKey = "module.flectone-moderation";
        ConfigurationSection legacy = main.getConfigurationSection(oldKey);
        if (legacy == null) return;

        Path directory = Files.createDirectories(folder.resolve("module/flectonepulse"));
        Path configFile = directory.resolve("fp-config.yml");
        Path messagesFile = directory.resolve("fp-messages.yml");
        YamlConfiguration config = read(configFile);
        YamlConfiguration messages = read(messagesFile);
        for (var entry : flatten(plain(legacy)).entrySet()) {
            String key = entry.getKey();
            YamlConfiguration target = key.startsWith("ban-message.") ? messages : config;
            if (!target.contains(key)) target.set(key, entry.getValue());
        }
        saveMigrationFile(configFile, config.saveToString());
        saveMigrationFile(messagesFile, messages.saveToString());
        main.set(oldKey, null);
        saveMigrationFile(mainFile, main.saveToString());
    }

    private static void migrateBanMessageTemplate(Path folder) throws Exception {
        Path file = folder.resolve("config.yml");
        YamlConfiguration yaml = read(file);
        String key = "module.flectone-moderation.ban-message.description";
        if (FpMessages.BanMessage.PREVIOUS_DESCRIPTION.equals(yaml.getString(key))) {
            yaml.set(key, FpMessages.BanMessage.DEFAULT_DESCRIPTION);
            saveMigrationFile(file, yaml.saveToString());
        }
    }

    private static int completedMigration(Path folder, Path marker) throws IOException {
        if (Files.exists(marker)) {
            return Integer.parseInt(Files.readString(marker).strip());
        }
        Path legacy = folder.resolve("migration-backup");
        if (Files.exists(legacy.resolve("bot-ui-v4.done"))) return 4;
        if (Files.exists(legacy.resolve("modules-v3.done"))) return 3;
        if (Files.exists(legacy.resolve("modules-v2.done"))) return 2;
        return 0;
    }

    private static void migrateConfigFiles(Path folder) throws Exception {
        Map<String, YamlConfiguration> old = new LinkedHashMap<>();
        for (String source : SOURCES) {
            Path path = folder.resolve(source);
            if (Files.exists(path)) {
                old.put(source, read(path));
            }
        }
        Map<String, YamlConfiguration> output = new LinkedHashMap<>();
        for (String file : TARGETS) output.put(file, read(folder.resolve(physical(file))));
        for (var entry : old.entrySet()) {
            for (var leaf : flatten(plain(entry.getValue())).entrySet()) {
                String dest = target(entry.getKey(), leaf.getKey());
                output.computeIfAbsent(dest, ignored -> new YamlConfiguration());
                if (!output.get(dest).contains(physicalKey(entry.getKey(),leaf.getKey()))) output.get(dest).set(physicalKey(entry.getKey(),leaf.getKey()), leaf.getValue());
            }
        }
        for (var entry : output.entrySet()) {
            Path path = folder.resolve(physical(entry.getKey()));
            Files.createDirectories(path.getParent());
            document(entry.getValue(),physical(entry.getKey()));
            saveMigrationFile(path, entry.getValue().saveToString());
        }
        Files.deleteIfExists(folder.resolve("bots/messages.yml"));
        Files.deleteIfExists(folder.resolve("reports/reports.yml"));
    }

    static void saveMigrationFile(Path path, String contents) throws IOException {
        Path temp = Files.createTempFile(path.getParent(), ".migration-", ".tmp");
        try {
            Files.writeString(temp, contents);
            try {
                Files.move(temp, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temp, path, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    private static String logicalPrimary(String source) {
        return primary(source).replaceFirst("^module/", "");
    }

    private static void order(YamlConfiguration yaml,String path,List<String> preferred) {
        ConfigurationSection section=path.isEmpty()?yaml:yaml.getConfigurationSection(path);
        if(section==null) return;
        Map<String,Object> values=plain(section);
        Map<String,List<String>> comments=new LinkedHashMap<>(),inline=new LinkedHashMap<>();
        for(String key:yaml.getKeys(true)) { comments.put(key,yaml.getComments(key)); inline.put(key,yaml.getInlineComments(key)); }
        List<String> keys=new ArrayList<>();
        for(String key:preferred) if(values.containsKey(key)) keys.add(key);
        for(String key:values.keySet()) if(!keys.contains(key)) keys.add(key);
        String prefix=path.isEmpty()?"":path+".";
        for(String key:values.keySet()) yaml.set(prefix+key,null);
        for(String key:keys) {
            Object value=values.get(key);
            if(value instanceof Map<?,?> map) yaml.createSection(prefix+key,(Map<?,?>)map);
            else yaml.set(prefix+key,value);
        }
        comments.forEach(yaml::setComments);inline.forEach(yaml::setInlineComments);
    }

    private static void document(YamlConfiguration yaml,String path) {
        List<String> legacyHeader = List.of(
                "CaAuth — " + path,
                "Настройки применяются командой /caauth reload. Для подключения ботов перезапустите их.",
                "Значения строк с @ и цветами заключайте в кавычки."
        );
        List<String> header = yaml.options().getHeader();
        if (header.size() >= legacyHeader.size() && header.subList(0, legacyHeader.size()).equals(legacyHeader)) {
            yaml.options().setHeader(header.subList(legacyHeader.size(), header.size()));
        }
        if(path.equals("bot-messages.yml")) {
            yaml.setComments("discord",List.of("Discord: цвета embed в colors, стили кнопок в button-styles."));
            yaml.setComments("skins",List.of("Кнопки скинов и раскладка общих меню в layout."));
            yaml.setComments("reports",List.of("Жалобы: подписи buttons, цвета, стили, количество кнопок в ряду."));
            yaml.setComments("controls",List.of("Дополнительные кнопки главного меню и их стили."));
        }
        if(path.equals("config.yml")) {
            order(yaml,"",List.of("bots","module","admins"));
            order(yaml,"module",List.of("auth","skins","tiauth","banking","titul","privates","reports"));
            yaml.setComments("bots",List.of("Подключение Discord и Telegram. Токены храните в секрете."));
            yaml.setComments("module",List.of());
            yaml.setComments("admins",List.of("Администраторы ботов: ID или ник. Telegram @ник обязательно в кавычках."));
            yaml.setComments("module.auth.velocity.secret",List.of("Должен совпадать с секретом CaAuthVelocity."));
        }
        yaml.setComments("punishment-durations",List.of("Варианты срока наказания: s — секунды, m — минуты, h — часы, d — дни."));
        yaml.setComments("discord-channel-id",List.of("ID Discord-канала для команды публикации жалоб."));
        yaml.setComments("messages",List.of("Тексты бота. Сохраняйте заполнители в фигурных скобках."));
        yaml.setComments("max-attachments",List.of("Максимум файлов доказательств в одной жалобе."));
        yaml.setComments("max-attachment-bytes",List.of("Максимальный размер одного файла доказательств в байтах."));
    }

    private static void migrateModules(Path folder) throws Exception {
        Path db=folder.resolve("db");
        List<String> databaseNames=List.of("accounts.db","reports.db");
        for(String name:databaseNames) {
            if(Files.exists(folder.resolve(name)) && Files.exists(db.resolve(name))) {
                throw new IOException("Both legacy and new database exist: "+name);
            }
        }
        YamlConfiguration main=read(folder.resolve("config.yml"));
        YamlConfiguration auth=read(folder.resolve("auth/auth-config.yml"));
        for(String platform:List.of("discord","telegram")) {
            for(String field:List.of("token","enabled","guild-id","fake-online")) {
                String key="bots."+platform+"."+field;
                if(!main.contains(key) && auth.contains(key)) main.set(key,auth.get(key));
                auth.set(key,null);
            }
        }
        auth.set("bots.discord",null); auth.set("bots.telegram",null);
        YamlConfiguration reports=read(folder.resolve("reports/report-config.yml"));
        if(!main.contains("module.reports.enabled")) main.set("module.reports.enabled",reports.getBoolean("enabled",false));
        reports.set("enabled",null);
        Map<String,Object> mainValues=plain(main);
        main=new YamlConfiguration();
        for(String key:List.of("bots","module","admins")) if(mainValues.containsKey(key)) main.set(key,mainValues.remove(key));
        for(var entry:mainValues.entrySet()) main.set(entry.getKey(),entry.getValue());
        for(String source:TARGETS) {
            Path old=folder.resolve(source);
            YamlConfiguration yaml=source.equals("config.yml")?main:source.equals("auth/auth-config.yml")?auth:source.equals("reports/report-config.yml")?reports:read(old);
            Path target=folder.resolve(physical(source)); Files.createDirectories(target.getParent());
            if(!target.equals(old) && Files.exists(target)) {
                YamlConfiguration existing=read(target);
                for(var entry:flatten(plain(yaml)).entrySet()) if(!existing.contains(entry.getKey())) existing.set(entry.getKey(),entry.getValue());
                yaml=existing;
            }
            if(source.equals("auth/auth-config.yml")) { yaml.set("bots.discord",null); yaml.set("bots.telegram",null); }
            document(yaml,physical(source));
            saveMigrationFile(target,yaml.saveToString());
            if(!target.equals(old)) Files.deleteIfExists(old);
        }
        Path roles=folder.resolve("bots/roles.yml");
        if(Files.exists(roles)) {
            Path target=folder.resolve(physical("bots/roles.yml"));
            if(!Files.exists(target)) Files.move(roles,target);
        }
        Files.createDirectories(db);
        for(String name:databaseNames) {
            Path old=folder.resolve(name);
            if(!Files.exists(old)) continue;
            for(String suffix:List.of("-wal","-shm","-journal","")) {
                Path part=folder.resolve(name+suffix);
                if(Files.exists(part)) Files.move(part,db.resolve(name+suffix));
            }
        }
    }

    private static void migrateBotUi(Path folder) throws Exception {
        YamlConfiguration ui=read(folder.resolve("bot-messages.yml"));
        Map<Path,YamlConfiguration> modules=new LinkedHashMap<>();
        for(String source:List.of("auth/auth-messages.yml","skins/skins-config.yml","skins/skins-messages.yml","bank/bank-messages.yml","titul/titul-messages.yml","reports/report-config.yml","reports/report-messages.yml")) {
            Path path=folder.resolve(physical(source));
            if(!Files.exists(path)) continue;
            YamlConfiguration yaml=read(path);
            for(var entry:flatten(plain(yaml)).entrySet()) {
                String key=entry.getKey();
                if(source.startsWith("reports/")) {
                    if(source.endsWith("report-config.yml") && reportUi(key)) {
                        if(!ui.contains("reports."+key)) ui.set("reports."+key,entry.getValue());
                        yaml.set(key,null);
                    } else if(key.equals("messages") && entry.getValue() instanceof Map<?,?> messages) {
                        Map<String,Object> remaining=new LinkedHashMap<>();
                        for(var message:messages.entrySet()) {
                            String name=message.getKey().toString();
                            if(reportButton(name)) { if(!ui.contains("reports.buttons."+name)) ui.set("reports.buttons."+name,message.getValue()); }
                            else remaining.put(name,message.getValue());
                        }
                        yaml.set("messages",remaining);
                    }
                } else if(botUi(key)) {
                    if(!ui.contains(key)) ui.set(key,entry.getValue());
                    yaml.set(key,null);
                }
            }
            document(yaml,physical(source));
            modules.put(path,yaml);
        }
        document(ui,"bot-messages.yml");
        saveMigrationFile(folder.resolve("bot-messages.yml"),ui.saveToString());
        for(var entry:modules.entrySet()) {
            saveMigrationFile(entry.getKey(),entry.getValue().saveToString());
        }
    }

    public Map<String, Object> loadMessageDefaults(ConfigDeclaration declaration) throws Exception {
        YamlConfiguration merged = new YamlConfiguration();
        Map<String,Object> reportMessages = new LinkedHashMap<>();
        for(String file:TARGETS) {
            try(InputStream input=ModuleConfigurer.class.getClassLoader().getResourceAsStream("defaults/messages/"+physical(file))) {
                if(input==null) continue;
                YamlConfiguration yaml=new YamlConfiguration();
                yaml.load(new InputStreamReader(input,java.nio.charset.StandardCharsets.UTF_8));
                for(var entry:flatten(plain(yaml)).entrySet()) {
                    String key=entry.getKey();
                    if(file.equals("bot-messages.yml")) {
                        if(source.equals("reports/reports.yml")) {
                            if(key.startsWith("reports.buttons.")) {
                                reportMessages.put(key.substring("reports.buttons.".length()),entry.getValue());
                                continue;
                            }
                            if(!key.startsWith("reports.")) continue;
                            key=key.substring("reports.".length());
                        } else if(key.startsWith("reports.")) continue;
                    }
                    if(!target(source,key).equals(file)) continue;
                    if(source.equals("reports/reports.yml") && key.equals("messages") && entry.getValue() instanceof Map<?,?> map)
                        map.forEach((name,value)->reportMessages.put(name.toString(),value));
                    else merged.set(key,entry.getValue());
                }
            }
        }
        if(!reportMessages.isEmpty()) merged.set("messages",reportMessages);
        return super.load(new ByteArrayInputStream(merged.saveToString().getBytes(java.nio.charset.StandardCharsets.UTF_8)),declaration);
    }

    @Override
    public Map<String, Object> load(InputStream ignored, ConfigDeclaration declaration) throws Exception {
        YamlConfiguration merged = new YamlConfiguration();
        for(var entry:flatten(loadMessageDefaults(declaration)).entrySet()) merged.set(entry.getKey(),entry.getValue());
        for (String file : TARGETS) {
            for (var entry : flatten(plain(read(folder.resolve(physical(file))))).entrySet()) {
                String virtualKey=entry.getKey();
                if(file.equals("bot-messages.yml")) {
                    if(source.equals("reports/reports.yml")) {
                        if(!virtualKey.startsWith("reports.") || virtualKey.startsWith("reports.buttons.")) continue;
                        virtualKey=virtualKey.substring("reports.".length());
                    } else if(virtualKey.startsWith("reports.")) continue;
                }
                if(source.equals("auth/auth-config.yml") && (entry.getKey().equals("bots.discord") || entry.getKey().equals("bots.telegram"))) continue;
                if (target(source, virtualKey).equals(file)) {
                    if(virtualKey.equals("messages") && entry.getValue() instanceof Map<?,?> map) {
                        Map<String,Object> combined=new LinkedHashMap<>();
                        Object existing=merged.get("messages");
                        if(existing instanceof ConfigurationSection section) combined.putAll(flatten(plain(section)));
                        else if(existing instanceof Map<?,?> previous) previous.forEach((name,value)->combined.put(name.toString(),value));
                        map.forEach((name,value)->combined.put(name.toString(),value));
                        merged.set("messages",combined);
                    } else merged.set(virtualKey,entry.getValue());
                }
            }
        }
        if(source.equals("reports/reports.yml")) {
            Map<String,Object> messages=new LinkedHashMap<>(new ReportsConfig().messages);
            Object bundled=loadMessageDefaults(declaration).get("messages");
            if(bundled instanceof Map<?,?> map) map.forEach((name,value)->messages.put(name.toString(),value));
            Object current=merged.get("messages");
            if(current instanceof ConfigurationSection section) messages.putAll(flatten(plain(section)));
            else if(current instanceof Map<?,?> map) messages.putAll(flatten((Map<String,Object>)map));
            var buttons=read(folder.resolve("bot-messages.yml")).getConfigurationSection("reports.buttons");
            if(buttons!=null) messages.putAll(plain(buttons));
            merged.set("messages",messages);
        }
        if(source.equals("reports/reports.yml")) merged.set("enabled",read(folder.resolve("config.yml")).getBoolean("module.reports.enabled",false));
        return super.load(new ByteArrayInputStream(merged.saveToString().getBytes(java.nio.charset.StandardCharsets.UTF_8)), declaration);
    }

    @Override
    public void write(OutputStream output, Map<String, Object> map, ConfigDeclaration declaration) throws Exception {
        Map<String, YamlConfiguration> files = new LinkedHashMap<>();
        for (var entry : flatten(map).entrySet()) {
            if(source.equals("reports/reports.yml") && entry.getKey().equals("messages") && entry.getValue() instanceof Map<?,?> messages) {
                Map<String,Object> body=new LinkedHashMap<>(),buttons=new LinkedHashMap<>();
                for(var message:messages.entrySet()) (reportButton(message.getKey().toString())?buttons:body).put(message.getKey().toString(),message.getValue());
                String bodyFile="reports/report-messages.yml";
                if(!files.containsKey(bodyFile)) files.put(bodyFile,read(folder.resolve(physical(bodyFile))));
                files.get(bodyFile).set("messages",body);
                if(!files.containsKey("bot-messages.yml")) files.put("bot-messages.yml",read(folder.resolve("bot-messages.yml")));
                files.get("bot-messages.yml").set("reports.buttons",buttons);
                continue;
            }
            String file = target(source, entry.getKey());
            if (!files.containsKey(file)) files.put(file, read(folder.resolve(physical(file))));
            files.get(file).set(physicalKey(source,entry.getKey()), entry.getValue());
        }
        ByteArrayOutputStream annotated=new ByteArrayOutputStream();
        super.write(annotated,map,declaration);
        YamlConfiguration schema=new YamlConfiguration();
        schema.options().parseComments(true);
        schema.loadFromString(annotated.toString(java.nio.charset.StandardCharsets.UTF_8));
        for(String key:schema.getKeys(true)) {
            String file=target(source,key);
            if(files.containsKey(file) && !schema.getComments(key).isEmpty()) files.get(file).setComments(physicalKey(source,key),schema.getComments(key));
        }
        for (var entry : files.entrySet()) {
            if (physical(entry.getKey()).equals(primary(source))) continue;
            Path path = folder.resolve(physical(entry.getKey()));
            Files.createDirectories(path.getParent());
            document(entry.getValue(),physical(entry.getKey()));
            entry.getValue().save(path.toFile());
        }
        YamlConfiguration primary = files.getOrDefault(logicalPrimary(source), read(folder.resolve(primary(source))));
        document(primary,primary(source));
        output.write(primary.saveToString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }
}
