package z.caAuth.bots.discord;

import net.dv8tion.jda.api.EmbedBuilder;
import net.dv8tion.jda.api.entities.MessageEmbed;
import net.dv8tion.jda.api.interactions.components.buttons.Button;
import net.dv8tion.jda.api.interactions.components.buttons.ButtonStyle;
import z.caAuth.config.DiscordBotMessages;
import z.caAuth.config.DiscordBotMessages.ButtonKey;
import z.caAuth.config.DiscordBotMessages.EmbedType;
import z.caAuth.util.Colors;

import java.awt.Color;
import java.util.Locale;

public class DiscordEmbeds {

    private final DiscordBotMessages messages;

    public DiscordEmbeds(DiscordBotMessages messages) {
        this.messages = messages;
    }

    public MessageEmbed embed(EmbedType type, String text) {
        return embed(type, null, text);
    }

    public MessageEmbed embed(EmbedType type, String title, String text) {
        return embed(type, title, text, null);
    }

    public MessageEmbed embed(EmbedType type, String title, String text, String color) {
        int override = Colors.containsHexColors(text) ? Colors.hexToInt(Colors.extractHexColor(text)) : -1;
        if (override == -1) {
            override = Colors.hexToInt(color);
        }
        String description = truncate(Colors.processDiscordColors(text), MessageEmbed.DESCRIPTION_MAX_LENGTH);
        EmbedBuilder builder = new EmbedBuilder()
                .setDescription(description)
                .setColor(new Color(override >= 0 && override <= 0xFFFFFF ? override : configuredColor(type)));
        if (title != null && !title.isBlank()) {
            builder.setTitle(truncate(title, MessageEmbed.TITLE_MAX_LENGTH));
        }
        return builder.build();
    }

    public Button button(ButtonKey key, String componentId, String label) {
        return Button.of(configuredStyle(key), componentId, truncateLabel(label));
    }

    public Button button(String styleName, String componentId, String label) {
        return Button.of(parseStyle(styleName), componentId, truncateLabel(label));
    }

    private static String truncateLabel(String label) {
        if (label == null || label.isEmpty()) return "?";
        return truncate(label, Button.LABEL_MAX_LENGTH);
    }

    private static String truncate(String text, int max) {
        if (text == null || text.length() <= max) return text;
        return text.substring(0, Math.max(0, max - 1)) + "…";
    }

    private int configuredColor(EmbedType type) {
        int color = Colors.hexToInt(messages.getEmbedColor(type));
        return color != -1 ? color : defaultColor(type);
    }

    private int defaultColor(EmbedType type) {
        return switch (type) {
            case INFO -> 0xFFC0E4;
            case SUCCESS -> 0x98FB98;
            case ERROR -> 0xFF7171;
            case WARNING -> 0xFFCF4E;
        };
    }

    private ButtonStyle configuredStyle(ButtonKey key) {
        return parseStyle(messages.getButtonStyle(key));
    }

    private ButtonStyle parseStyle(String name) {
        if (name != null) {
            try {
                ButtonStyle style = ButtonStyle.valueOf(name.trim().toUpperCase(Locale.ROOT));
                if (style != ButtonStyle.LINK && style != ButtonStyle.UNKNOWN) {
                    return style;
                }
            } catch (IllegalArgumentException ignored) {
            }
        }
        return ButtonStyle.SECONDARY;
    }
}
