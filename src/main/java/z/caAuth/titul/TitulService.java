package z.caAuth.titul;

import org.bukkit.plugin.java.JavaPlugin;
import z.caAuth.account.AccountManager;
import z.caAuth.account.BindingType;
import z.caAuth.admin.AdminAccounts;
import z.caAuth.bots.ChatBot;
import z.caAuth.config.MainConfig;
import z.caAuth.config.SkinsBotMessages;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;

public class TitulService {

    public enum Status { DONE, NOT_FOUND, LIMIT, FAILED, UNAVAILABLE }

    public record Decision(Status status, TitulRequest request, boolean online) {
    }

    private final JavaPlugin plugin;
    private final MainConfig mainConfig;
    private final SkinsBotMessages botMessages;
    private final AccountManager accountManager;
    private final AdminAccounts admins;
    private final Function<BindingType, ChatBot> bots;

    public TitulService(JavaPlugin plugin, MainConfig mainConfig, SkinsBotMessages botMessages,
                        AccountManager accountManager, AdminAccounts admins, Function<BindingType, ChatBot> bots) {
        this.plugin = plugin;
        this.mainConfig = mainConfig;
        this.botMessages = botMessages;
        this.accountManager = accountManager;
        this.admins = admins;
        this.bots = bots;
    }

    public void start() {
        if (!plugin.getServer().getPluginManager().isPluginEnabled("CaTitul")) {
            return;
        }
        try {
            TitulHook.listen(plugin, this::notifyAdmins, this::notifyPlayer);
        } catch (Throwable error) {
            plugin.getLogger().warning("Не удалось подключиться к CaTitul: " + error.getMessage());
        }
    }

    public AdminAccounts admins() {
        return admins;
    }

    public boolean isAvailable() {
        if (!mainConfig.module.titul.enabled || !plugin.getServer().getPluginManager().isPluginEnabled("CaTitul")) {
            return false;
        }
        try {
            return TitulHook.present(plugin);
        } catch (Throwable error) {
            return false;
        }
    }

    public boolean isAdminView(BindingType type, String id) {
        return isAvailable() && admins.isAdmin(type, id);
    }

    public List<TitulRequest> pending() {
        return isAvailable() ? TitulHook.pending(plugin) : List.of();
    }

    public TitulRequest find(int id) {
        return isAvailable() ? TitulHook.find(plugin, id) : null;
    }

    public byte[] preview(int id) {
        return isAvailable() ? TitulHook.preview(plugin, id) : null;
    }

    public CompletableFuture<Decision> accept(int id) {
        if (!isAvailable()) {
            return CompletableFuture.completedFuture(new Decision(Status.UNAVAILABLE, null, false));
        }
        return TitulHook.accept(plugin, id)
                .exceptionally(error -> new Decision(Status.FAILED, null, false));
    }

    public Decision reject(int id) {
        if (!isAvailable()) {
            return new Decision(Status.UNAVAILABLE, null, false);
        }
        return TitulHook.reject(plugin, id);
    }

    public String menuLabel(String template) {
        return z.caAuth.util.CountedButtonLabel.format(template,pending().size());
    }

    private static final java.util.regex.Pattern PLACEHOLDER =
            java.util.regex.Pattern.compile("\\{(count|id|player|title|date)}");

    public String format(String template, TitulRequest request) {
        if (template == null) {
            return "";
        }
        String countValue = template.contains("{count}") ? String.valueOf(pending().size()) : null;
        String dateValue = (request != null && template.contains("{date}")) ? date(request.createdAt()) : null;
        java.util.regex.Matcher matcher = PLACEHOLDER.matcher(template);
        StringBuilder sb = new StringBuilder();
        while (matcher.find()) {
            String key = matcher.group(1);
            String replacement = switch (key) {
                case "count" -> countValue;
                case "id" -> request != null ? String.valueOf(request.id()) : matcher.group(0);
                case "player" -> request != null ? String.valueOf(request.playerName()) : matcher.group(0);
                case "title" -> request != null ? String.valueOf(request.plainTitle()) : matcher.group(0);
                case "date" -> dateValue != null ? dateValue : matcher.group(0);
                default -> matcher.group(0);
            };
            matcher.appendReplacement(sb, java.util.regex.Matcher.quoteReplacement(replacement == null ? "" : replacement));
        }
        matcher.appendTail(sb);
        return sb.toString();
    }

    private String date(long millis) {
        try {
            return new SimpleDateFormat(botMessages.titul.dateFormat).format(new Date(millis));
        } catch (IllegalArgumentException error) {
            return new SimpleDateFormat("dd.MM.yyyy HH:mm").format(new Date(millis));
        }
    }

    private void notifyAdmins(TitulRequest request) {
        if (!isAvailable()) {
            return;
        }
        for (BindingType type : BindingType.values()) {
            ChatBot bot = bots.apply(type);
            if (bot == null || !bot.isRunning()) {
                continue;
            }
            for (String adminId : admins.ids(type)) {
                if (!admins.isNotifying(type, adminId)) {
                    continue;
                }
                plugin.getServer().getScheduler().runTaskAsynchronously(plugin,
                        () -> bot.sendTitulRequest(adminId, request));
            }
        }
    }

    private void notifyPlayer(TitulRequest request, boolean accepted) {
        if (!mainConfig.module.titul.enabled) {
            return;
        }
        UUID player = request.player();
        String template = accepted ? botMessages.titul.playerAccepted : botMessages.titul.playerRejected;
        plugin.getServer().getScheduler().runTaskAsynchronously(plugin, () -> {
            BindingType type = accountManager.getBindingType(player);
            String bindingId = accountManager.getBindingId(player);
            if (type == null || bindingId == null) {
                return;
            }
            ChatBot bot = bots.apply(type);
            if (bot == null || !bot.isRunning()) {
                return;
            }
            TitulRequest formatted = type == BindingType.TELEGRAM
                    ? new TitulRequest(request.id(), request.player(),
                            z.caAuth.bots.telegram.TelegramTextFormatter.escapeHtml(request.playerName()),
                            z.caAuth.bots.telegram.TelegramTextFormatter.escapeHtml(request.plainTitle()),
                            request.createdAt())
                    : request;
            bot.sendNotice(bindingId, format(template, formatted));
        });
    }
}
