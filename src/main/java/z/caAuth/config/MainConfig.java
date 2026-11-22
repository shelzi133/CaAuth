package z.caAuth.config;

import eu.okaeri.configs.OkaeriConfig;
import eu.okaeri.configs.annotation.Comment;
import eu.okaeri.configs.annotation.NameModifier;
import eu.okaeri.configs.annotation.NameStrategy;
import eu.okaeri.configs.annotation.Names;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

@Names(strategy = NameStrategy.HYPHEN_CASE, modifier = NameModifier.TO_LOWER_CASE)
public class MainConfig extends OkaeriConfig {

    public BotConnections bots = new BotConnections();

    public static class BotConnections extends OkaeriConfig {
        public AuthConfig.Discord discord = new AuthConfig.Discord();
        public AuthConfig.Telegram telegram = new AuthConfig.Telegram();
    }

    public Module module = new Module();

    @Comment({"Админ-аккаунты в ботах: получают дополнительные кнопки (например «Заявки на титулы»)",
            "Можно указать ID или тег (ник). По тегу уведомления о новых заявках начнут приходить после первого сообщения админа боту"})
    public Admins admins = new Admins();

    public boolean reload() {
        try {
            this.load(true);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    public boolean isVelocityMode() {
        return module.auth.enabled && module.auth.velocity.enabled;
    }

    public static class Module extends OkaeriConfig {
        public MainConfig.Auth auth = new MainConfig.Auth();
        public MainConfig.Skins skins = new MainConfig.Skins();
        public MainConfig.TiAuth tiauth = new MainConfig.TiAuth();
        public MainConfig.Banking banking = new MainConfig.Banking();
        public MainConfig.Titul titul = new MainConfig.Titul();
        public MainConfig.Privates privates = new MainConfig.Privates();
        public MainConfig.Reports reports = new MainConfig.Reports();
        public MainConfig.FlectoneModeration flectoneModeration = new MainConfig.FlectoneModeration();
    }

    public static class FlectoneModeration extends OkaeriConfig {
        @Comment("Пересылать баны и муты FlectonePulse в Discord через бота CaAuth")
        public boolean enabled = false;

        @Comment("ID текстового канала Discord для уведомлений о банах. Пустое значение отключает уведомления")
        public String banChannelId = "";

        public BanMessage banMessage = new BanMessage();

        @Comment("Выдавать Discord timeout привязанным игрокам при получении мута в Minecraft")
        public boolean syncMutes = true;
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

    public static class Privates extends OkaeriConfig {
        @Comment("Кнопка «Мои приваты» в ботах. Нужен CaPrivateChunk. Настройки в module/privates")
        public boolean enabled = true;
    }

    public static class Reports extends OkaeriConfig {
        @Comment("Включить жалобы в Discord; настройки в module/reports")
        public boolean enabled = false;
    }

    public static class Titul extends OkaeriConfig {
        @Comment("Вкл/выкл заявки на кастомные титулы (/custom_titul): кнопка «Заявки на титулы» у админов в ботах. Нужен плагин CaTitul")
        public boolean enabled = false;
    }

    public static class Admins extends OkaeriConfig {
        @Comment("Discord: ID или имя пользователя в кавычках, например [\"123456789012345678\", \"nickname\"]")
        public List<String> discord = new ArrayList<>();
        @Comment("Telegram: ID или @username в кавычках, например [\"123456789\", \"@nickname\"]")
        public List<String> telegram = new ArrayList<>();
    }

    public static class TiAuth extends OkaeriConfig {
        @Comment("Вкл/выкл функции tiAuth: смена пароля и твинки. Если выключено, кнопок в ботах нет. Работает только вместе с module.auth.velocity")
        public boolean enabled = false;
    }

    public static class Banking extends OkaeriConfig {
        @Comment("Вкл/выкл банк: кнопка и переводы в ботах. Нужен плагин CalistoBanking")
        public boolean enabled = false;
    }

    public static class Skins extends OkaeriConfig {
        @Comment("Вкл/выкл скины: команда /caauth skins, кнопки в ботах. Нужен плагин SkinsRestorer, настройка в папке module/skins")
        public boolean enabled = false;
    }

    public static class Auth extends OkaeriConfig {
        @Comment("Вкл/выкл авторизацию через ботов, настройка в папке module/auth")
        public boolean enabled = true;

        @Comment("Работа через Velocity (tiAuth + PicoLimbo). Привязку и подтверждение входа проводит плагин CaAuthVelocity")
        public MainConfig.Velocity velocity = new MainConfig.Velocity();
    }

    public static class Velocity extends OkaeriConfig {
        @Comment("Вкл/выкл API для плагина CaAuthVelocity")
        public boolean enabled = true;
        @Comment("Адрес, на котором API принимает запросы от Velocity")
        public String host = "127.0.0.1";
        public int port = 25599;
        @Comment("Секретный ключ, такой же должен быть в config.yml плагина CaAuthVelocity")
        public String secret = UUID.randomUUID().toString();
        @Comment("Входящий API плагина CaAuthVelocity: кик игрока при отвязке и смена пароля в tiAuth. Должен совпадать с inbound в его config.yml")
        public ProxyApi proxyApi = new ProxyApi();
        @Comment("Дополнительные прокси (если их несколько и они независимы). Формат каждого элемента: host, port, timeout-seconds. Кик и смена пароля отправляются на все прокси")
        public List<ProxyApi> additionalProxyApis = new ArrayList<>();
    }

    public static class ProxyApi extends OkaeriConfig {
        public String host = "127.0.0.1";
        public int port = 25600;
        @Comment("Сколько секунд ждать ответ Velocity")
        public int timeoutSeconds = 10;
    }

}
