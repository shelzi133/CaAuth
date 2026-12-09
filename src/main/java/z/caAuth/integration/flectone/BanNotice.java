package z.caAuth.integration.flectone;

import net.dv8tion.jda.api.utils.MarkdownSanitizer;
import z.caAuth.account.BindingType;
import z.caAuth.config.FpConfig;
import z.caAuth.config.FpMessages;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

record BanNotice(String player, String reason, long date, long expires, String moderator) {
    private static final Pattern TOKENS = Pattern.compile("\\{(player|reason|duration|expires|moderator|appeal|rules)\\}");
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm:ss XXX")
            .withZone(ZoneId.systemDefault());

    String render(BindingType type, FpConfig config, FpMessages.PersonalBan messages) {
        String end = messages.permanent;
        String length = messages.permanent;
        if (expires != -1) {
            end = type == BindingType.DISCORD ? "<t:" + expires / 1000 + ":F>" : DATE.format(Instant.ofEpochMilli(expires));
            Duration duration = Duration.ofSeconds(Math.max(1, Math.round((expires - date) / 1000.0)));
            StringBuilder description = new StringBuilder();
            append(description, duration.toDays(), "д.");
            append(description, duration.toHoursPart(), "ч.");
            append(description, duration.toMinutesPart(), "мин.");
            append(description, duration.toSecondsPart(), "сек.");
            length = description.toString().strip();
        }
        String safeReason = reason == null || reason.isBlank() ? messages.emptyReason : reason;
        String safeModerator = moderator == null || moderator.isBlank() ? messages.unknownModerator : moderator;
        String appeal = switch (type) {
            case DISCORD -> config.discordAppealUrl;
            case TELEGRAM -> config.telegramAppealUrl;
        };
        var values = Map.of("player", literal(type, player), "reason", literal(type, safeReason),
                "moderator", literal(type, safeModerator), "duration", length, "expires", end,
                "appeal", Objects.toString(appeal, "").strip(), "rules", Objects.toString(config.rulesUrl, "").strip());
        String template = messages.text.isBlank() ? new FpMessages.PersonalBan().text : messages.text;
        String result = template.lines()
                .filter(line -> !(values.get("appeal").isEmpty() && line.contains("{appeal}")))
                .filter(line -> !(values.get("rules").isEmpty() && line.contains("{rules}")))
                .map(line -> TOKENS.matcher(line).replaceAll(match -> Matcher.quoteReplacement(values.get(match.group(1)))))
                .collect(Collectors.joining("\n")).strip();
        if (result.isEmpty()) result = player + " — " + end;
        return limit(result, type == BindingType.DISCORD ? 2000 : 4096);
    }

    private static void append(StringBuilder text, long value, String unit) {
        if (value > 0) text.append(value).append(' ').append(unit).append(' ');
    }

    private static String literal(BindingType type, String value) {
        String text = limit(value.strip().replaceAll("\\R", " "), 500);
        return type == BindingType.DISCORD ? MarkdownSanitizer.escape(text) : text;
    }

    private static String limit(String text, int limit) {
        if (text.length() <= limit) return text;
        int end = Character.isHighSurrogate(text.charAt(limit - 2)) ? limit - 2 : limit - 1;
        return text.substring(0, end) + "…";
    }
}
