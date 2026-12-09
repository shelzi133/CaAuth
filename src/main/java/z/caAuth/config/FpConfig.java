package z.caAuth.config;

import eu.okaeri.configs.OkaeriConfig;
import eu.okaeri.configs.annotation.Comment;
import eu.okaeri.configs.annotation.NameModifier;
import eu.okaeri.configs.annotation.NameStrategy;
import eu.okaeri.configs.annotation.Names;

@Names(strategy = NameStrategy.HYPHEN_CASE, modifier = NameModifier.TO_LOWER_CASE)
public class FpConfig extends OkaeriConfig {
    public String banChannelId = "";
    public String streamChannelId = "";
    public boolean syncMutes = true;

    @Comment("Сообщать о бане в личные сообщения привязанного бота")
    public boolean notifyOnBan = true;
    @Comment("Отвечать сообщением о бане на команды и кнопки бота до снятия наказания")
    public boolean blockBotDuringBan = true;
    @Comment("Распространять новый бан на основной аккаунт и привязанных твинков")
    public boolean banLinkedAccounts = true;
    @Comment("Ссылка на апелляцию в Discord. Пустое значение скрывает строку")
    public String discordAppealUrl = "";
    @Comment("Ссылка на апелляцию в Telegram. Пустое значение скрывает строку")
    public String telegramAppealUrl = "";
    @Comment("Общая ссылка на правила для обоих ботов")
    public String rulesUrl = "";
}
