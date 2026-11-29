package z.caAuth.bots.discord;

import net.dv8tion.jda.api.EmbedBuilder;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.Message;
import net.dv8tion.jda.api.entities.MessageEmbed;
import net.dv8tion.jda.api.exceptions.ErrorResponseException;
import net.dv8tion.jda.api.requests.ErrorResponse;
import net.dv8tion.jda.api.utils.MarkdownSanitizer;
import org.bukkit.plugin.IllegalPluginAccessException;
import org.bukkit.plugin.java.JavaPlugin;
import z.caAuth.account.AccountManager;
import z.caAuth.account.BindingType;
import z.caAuth.config.FpConfig;
import z.caAuth.config.FpMessages;
import z.caAuth.util.Colors;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class DiscordModeration {
    private static final Duration MAX_DISCORD_TIMEOUT = Duration.ofDays(28);
    private static final long PERMANENT = -1L;
    private static final Pattern BAN_PLACEHOLDERS = Pattern.compile("\\{(player|reason|expires|moderator)\\}");

    private final JavaPlugin plugin;
    private final BooleanSupplier enabled;
    private final Supplier<FpConfig> config;
    private final Supplier<FpMessages> messages;
    private final AccountManager accounts;
    private final Supplier<DiscordBot> bots;
    private final Map<TimeoutTarget, CompletableFuture<Void>> timeouts = new ConcurrentHashMap<>();

    public DiscordModeration(JavaPlugin plugin, BooleanSupplier enabled, Supplier<FpConfig> config, Supplier<FpMessages> messages, AccountManager accounts,
                             Supplier<DiscordBot> bots) {
        this.plugin = plugin;
        this.enabled = enabled;
        this.config = config;
        this.messages = messages;
        this.accounts = accounts;
        this.bots = bots;
    }

    public void ban(String player, String reason, long expiresAt, String moderator) {
        runOnServer(settings -> {
            String channelId = settings.banChannelId.trim();
            if (channelId.isEmpty()) return;

            Guild guild = getGuild();
            if (guild == null) return;

            var channel = guild.getTextChannelById(channelId);
            if (channel == null) {
                plugin.getLogger().warning("Канал для уведомлений о банах не найден на Discord-сервере CaAuth: " + channelId);
                return;
            }

            var template = messages.get().banMessage;
            String end = expiresAt == PERMANENT ? template.permanentText : "<t:" + expiresAt / 1000 + ":F>";
            String reasonValue = reason == null || reason.isBlank()
                    ? template.emptyReasonText : MarkdownSanitizer.escape(reasonText(reason));
            String moderatorValue = moderator == null || moderator.isBlank()
                    ? "неизвестен" : MarkdownSanitizer.escape(moderator);
            var values = Map.of("player", MarkdownSanitizer.escape(player), "reason", reasonValue,
                    "expires", end, "moderator", moderatorValue);
            String title = renderTemplate(BAN_PLACEHOLDERS, template.title, values);
            String description = renderTemplate(BAN_PLACEHOLDERS, template.description, values);
            if (title.isEmpty() && description.isEmpty()) title = FpMessages.BanMessage.DEFAULT_TITLE;

            var message = template.embed
                    ? channel.sendMessageEmbeds(buildEmbed(title, description, template.color))
                    : channel.sendMessage(limitText((title + "\n" + description).strip(), Message.MAX_CONTENT_LENGTH));
            message.setAllowedMentions(List.of()).queue(null,
                    error -> logFailure("отправить уведомление о бане", player, error));
        });
    }

    private static final Pattern STREAM_PLACEHOLDERS = Pattern.compile("\\{(player|urls)\\}");

    public void stream(String player, boolean started, String urls) {
        runOnServer(settings -> {
            String channelId = settings.streamChannelId.strip();
            if (channelId.isEmpty()) return;
            var templates = messages.get();
            FpMessages.StreamMessage template = started ? templates.streamStart : templates.streamEnd;
            var values = Map.of("player", MarkdownSanitizer.escape(player), "urls", urls == null ? "" : urls);
            String title = renderTemplate(STREAM_PLACEHOLDERS, template.title, values);
            String description = renderTemplate(STREAM_PLACEHOLDERS, template.description, values);
            if (title.isEmpty() && description.isEmpty()) return;
            Guild guild = getGuild();
            if (guild == null) return;
            var channel = guild.getTextChannelById(channelId);
            if (channel == null) {
                plugin.getLogger().warning("Канал для уведомлений о стримах не найден: " + channelId);
                return;
            }
            var message = template.embed
                    ? channel.sendMessageEmbeds(buildEmbed(title, description, template.color))
                    : channel.sendMessage(limitText((title + "\n" + description).strip(), Message.MAX_CONTENT_LENGTH));
            message.setAllowedMentions(List.of())
                    .queue(null, error -> logFailure("отправить уведомление о стриме", player, error));
        });
    }

    private static String renderTemplate(Pattern placeholders, String template, Map<String, String> values) {
        return placeholders.matcher(template)
                .replaceAll(match -> Matcher.quoteReplacement(values.get(match.group(1)))).strip();
    }

    private static MessageEmbed buildEmbed(String title, String description, String color) {
        int rgb = Colors.hexToInt(color.strip());
        if (rgb < 0 || rgb > 0xFFFFFF) rgb = Colors.hexToInt(FpMessages.BanMessage.DEFAULT_COLOR);

        return new EmbedBuilder()
                .setTitle(title.isEmpty() ? null : limitText(title, MessageEmbed.TITLE_MAX_LENGTH))
                .setDescription(description.isEmpty() ? null : limitText(description, MessageEmbed.DESCRIPTION_MAX_LENGTH))
                .setColor(rgb)
                .build();
    }

    private static String limitText(String text, int maxLength) {
        if (text.length() <= maxLength) return text;
        int end = maxLength - 1;
        if (Character.isHighSurrogate(text.charAt(end - 1))) end--;
        return text.substring(0, end) + "…";
    }

    public void mute(UUID uuid, String player, String reason, long expiresAt) {
        runOnServer(settings -> {
            if (!settings.syncMutes || expiresAt != PERMANENT && expiresAt <= System.currentTimeMillis()) return;

            String discordId = accounts.getBindingId(uuid, BindingType.DISCORD);
            if (discordId == null || discordId.isBlank()) return;

            Guild guild = getGuild();
            if (guild == null) return;

            var target = new TimeoutTarget(guild.getId(), discordId);
            var pending = timeouts.compute(target, (key, previous) -> {
                var ready = previous == null ? CompletableFuture.<Void>completedFuture(null) : previous;
                return ready.handle((unused, error) -> (Void) null)
                        .thenCompose(unused -> applyTimeout(guild, discordId, player, reason, expiresAt));
            });
            pending.whenComplete((unused, error) -> {
                timeouts.remove(target, pending);
                if (error != null) logFailure("выдать мут", player, error.getCause() == null ? error : error.getCause());
            });
        });
    }

    private CompletableFuture<Void> applyTimeout(Guild guild, String discordId, String player,
                                                 String reason, long expiresAt) {
        return guild.retrieveMemberById(discordId).useCache(false).submit().thenCompose(member -> {
            Instant now = Instant.now();
            Instant limit = now.plus(MAX_DISCORD_TIMEOUT);
            Instant end = expiresAt == PERMANENT ? limit : Instant.ofEpochMilli(expiresAt);
            Instant timeoutEnd = end.isAfter(limit) ? limit : end;
            var currentEnd = member.getTimeOutEnd();
            if (!timeoutEnd.isAfter(now)
                    || currentEnd != null && !currentEnd.toInstant().isBefore(timeoutEnd)) {
                return CompletableFuture.completedFuture(null);
            }

            String auditReason = "Мут в Minecraft (" + player + "): " + reasonText(reason);
            return member.timeoutUntil(timeoutEnd).reason(auditReason).submit();
        });
    }

    private Guild getGuild() {
        DiscordBot bot = bots.get();
        if (bot == null || !bot.isRunning()) {
            plugin.getLogger().warning("Бот Discord недоступен для синхронизации наказания FlectonePulse");
            return null;
        }
        String guildId = bot.getGuildId();
        Guild guild = guildId == null || guildId.isBlank() ? null : bot.getJda().getGuildById(guildId);
        if (guild == null) {
            plugin.getLogger().warning("Для интеграции FlectonePulse укажите доступный сервер в bots.discord.guild-id");
        }
        return guild;
    }

    private void runOnServer(Consumer<FpConfig> action) {
        if (!plugin.isEnabled()) return;

        try {
            plugin.getServer().getScheduler().runTask(plugin, () -> {
                var settings = config.get();
                if (!enabled.getAsBoolean()) return;
                try {
                    action.accept(settings);
                } catch (RuntimeException error) {
                    plugin.getLogger().log(Level.WARNING, "Ошибка интеграции FlectonePulse с Discord", error);
                }
            });
        } catch (IllegalPluginAccessException error) {
            if (plugin.isEnabled()) {
                plugin.getLogger().log(Level.WARNING, "Не удалось запланировать синхронизацию наказания", error);
            }
        }
    }

    private void logFailure(String action, String player, Throwable error) {
        if (error instanceof ErrorResponseException response && response.getErrorResponse() == ErrorResponse.UNKNOWN_MEMBER) {
            plugin.getLogger().info("CaAuth не выдал мут: привязанный аккаунт " + player + " отсутствует на Discord-сервере");
            return;
        }
        plugin.getLogger().log(Level.WARNING, "CaAuth не смог " + action + " для " + player, error);
    }

    private static String reasonText(String reason) {
        if (reason == null || reason.isBlank()) return "не указана";
        String text = reason.strip().replaceAll("\\R", " ");
        int length = text.codePointCount(0, text.length());
        return length <= 220 ? text : text.substring(0, text.offsetByCodePoints(0, 219)) + "…";
    }

    private record TimeoutTarget(String guildId, String memberId) {}
}
