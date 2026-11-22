package z.caAuth.reports;

import org.bukkit.plugin.java.JavaPlugin;
import z.caAuth.bots.discord.DiscordModeration;
import java.util.*;


public final class FlectoneReportsHook {
    public enum Result {
        APPLIED, PLUGIN_UNAVAILABLE, API_NOT_READY, UNKNOWN_PLAYER, MODULE_DISABLED, GROUP_WEIGHT, DUPLICATE, TIME_LIMIT, SAVE_REJECTED
    }

    private final JavaPlugin plugin;
    private final DiscordModeration discordModeration;

    public FlectoneReportsHook(JavaPlugin plugin, DiscordModeration discordModeration) {
        this.plugin = plugin;
        this.discordModeration = discordModeration;
    }

    public Result punish(Report report, String reason, String moderatorName) throws Exception {
        var dependency = plugin.getServer().getPluginManager().getPlugin("FlectonePulse");
        if (dependency == null || !dependency.isEnabled()) {
            return Result.PLUGIN_UNAVAILABLE;
        }
        ClassLoader loader = dependency.getClass().getClassLoader();
        Object api = Class.forName("net.flectone.pulse.FlectonePulseAPI", true, loader)
                .getMethod("getInstance").invoke(null);
        if (api == null || !(boolean) call(api, "isReady")) {
            return Result.API_NOT_READY;
        }
        Object players = get(api, loader, "service.FPlayerService");
        Object target = call(players, "getFPlayer", report.offender());
        if ((boolean) call(target, "isUnknown")) {
            return Result.UNKNOWN_PLAYER;
        }
        Object console = call(players, "getConsole");
        String action = report.decision().toLowerCase(Locale.ROOT);
        String title = action.substring(0, 1).toUpperCase(Locale.ROOT) + action.substring(1);
        Object module = get(api, loader, "module.command." + action + "." + title + "Module");
        Object controller = get(api, loader, "platform.controller.ModuleController");
        if ((boolean) call(controller, "isDisabledFor", module, console)) {
            return Result.MODULE_DISABLED;
        }
        Object config = call(module, "config");
        Object moderation = get(api, loader, "service.ModerationService");
        Class<?> typeClass = Class.forName("net.flectone.pulse.model.value.Moderation$Type", true, loader);
        Object type = Arrays.stream(typeClass.getEnumConstants())
                .filter(v -> v.toString().equals(report.decision())).findFirst().orElseThrow();
        if ((boolean) call(config, "checkGroupWeight")
                && !(boolean) call(moderation, "hasHigherGroupThan", console, target)) {
            return Result.GROUP_WEIGHT;
        }
        if (!action.equals("warn") && Boolean.TRUE.equals(call(config,"checkDuplicate")) && (boolean) call(moderation, "hasValid", target, type)) {
            return Result.DUPLICATE;
        }
        long millis = Math.multiplyExact(report.duration(), 1000L);
        if (!(boolean) call(moderation, "isAllowedTime", console, millis, call(config, "timeLimits"))) {
            return Result.TIME_LIMIT;
        }

        List<?> before = (List<?>) call(moderation, "getAll", target, type, null, 100, 0);
        Set<Integer> ids = new HashSet<>();
        for (Object row : before) {
            ids.add((int) call(row, "id"));
        }
        long expiry = Math.addExact(System.currentTimeMillis(), millis);
        Object saved = call(moderation, action, target, expiry, reason, call(console, "id"));
        if (saved == null) {
            return Result.SAVE_REJECTED;
        }
        int id = (int) call(saved, "id");
        List<?> after = (List<?>) call(moderation, "getAll", target, type, null, 100, 0);
        boolean verified = false;
        for (Object row : after) {
            if ((int) call(row, "id") == id && !ids.contains(id)
                    && reason.equals(call(row, "reason")) && (long) call(row, "time") == expiry
                    && (boolean) call(row, "valid")) {
                verified = true;
            }
        }
        if (!verified) {
            throw new IllegalStateException("Moderation write could not be verified");
        }
        
        switch (action) {
            case "ban" -> {
                discordModeration.ban((String) call(target, "name"), report.reason(), expiry, moderatorName);
                call(module, "kick", saved);
            }
            case "mute" -> {
                discordModeration.mute((UUID) call(target, "uuid"), (String) call(target, "name"), report.reason(), expiry);
                call(module, "sendForTarget", console, target, saved);
            }
            case "warn" -> call(module, "sendForTarget", saved);
            default -> throw new IllegalArgumentException("Unknown punishment");
        }
        return Result.APPLIED;
    }

    private Object get(Object api, ClassLoader loader, String name) throws Exception {
        return call(api, "get", Class.forName("net.flectone.pulse." + name, true, loader));
    }

    private Object call(Object object,String name,Object... arguments) throws Exception {
        return FlectoneApiCalls.invoke(object,name,arguments);
    }
}
