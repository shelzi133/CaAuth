package z.caAuth.config;

import eu.okaeri.configs.OkaeriConfig;
import eu.okaeri.configs.annotation.Comment;
import eu.okaeri.configs.annotation.NameModifier;
import eu.okaeri.configs.annotation.NameStrategy;
import eu.okaeri.configs.annotation.Names;

@Names(strategy = NameStrategy.HYPHEN_CASE, modifier = NameModifier.TO_LOWER_CASE)
public class FpMessages extends OkaeriConfig {
    public BanMessage banMessage = new BanMessage();
    public PersonalBan personalBan = new PersonalBan();

    @Names(strategy = NameStrategy.HYPHEN_CASE, modifier = NameModifier.TO_LOWER_CASE)
    public static class PersonalBan extends OkaeriConfig {
        @Comment("Формат личного сообщения в Discord: true — embed, false — обычный текст")
        public boolean embed = true;

        @Comment("Личное уведомление и ответ бота во время бана. Ссылки можно разместить на отдельных строках")
        public String text = """
                Вы получили бан!
                Игрок: {player}
                Причина: {reason}
                Длительность: {duration}
                Окончание: {expires}
                Модератор: {moderator}

                Апелляция: {appeal}
                Правила: {rules}""";
        public String permanent = "бессрочно";
        public String emptyReason = "не указана";
        public String unknownModerator = "неизвестен";
        public String console = "Консоль";
    }

    public StreamMessage streamStart = new StreamMessage("Начало стрима", "{player} начал стрим! {urls}", "#57F287");
    public StreamMessage streamEnd = new StreamMessage("Конец стрима", "{player} завершил стрим.", "#95A5A6");

    public static class StreamMessage extends OkaeriConfig {
        public boolean embed = true;
        @Comment("В заголовке и описании доступны {player} и {urls}")
        public String title;
        public String description;
        public String color;

        public StreamMessage() {
            this("", "", "#95A5A6");
        }

        public StreamMessage(String title, String description, String color) {
            this.title = title;
            this.description = description;
            this.color = color;
        }
    }

    public static class BanMessage extends OkaeriConfig {
        public static final String DEFAULT_TITLE = "Бан в Minecraft";
        public static final String DEFAULT_COLOR = "#ED4245";
        static final String PREVIOUS_DESCRIPTION = "**Игрок:** {player}\n**Причина:** {reason}\n**Окончание:** {expires}";
        static final String DEFAULT_DESCRIPTION = PREVIOUS_DESCRIPTION + "\n**Модератор:** {moderator}";

        @Comment("Формат уведомления: true — Discord embed, false — обычное сообщение")
        public boolean embed = true;

        @Comment("В заголовке и описании доступны {player}, {reason}, {expires} и {moderator}")
        public String title = DEFAULT_TITLE;
        public String description = DEFAULT_DESCRIPTION;

        @Comment("Цвет embed в формате #RRGGBB")
        public String color = DEFAULT_COLOR;

        @Comment("Значение {expires} для бессрочного бана")
        public String permanentText = "бессрочно";

        @Comment("Значение {reason}, если причина не указана")
        public String emptyReasonText = "не указана";
    }
}
