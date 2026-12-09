package z.caAuth.config;

import eu.okaeri.configs.OkaeriConfig;
import eu.okaeri.configs.annotation.NameModifier;
import eu.okaeri.configs.annotation.NameStrategy;
import eu.okaeri.configs.annotation.Names;
import java.util.LinkedHashMap;
import java.util.Map;

@Names(strategy = NameStrategy.HYPHEN_CASE, modifier = NameModifier.TO_LOWER_CASE)
public class ReportsConfig extends OkaeriConfig {
    public Map<String,String> buttonStyles = new LinkedHashMap<>(Map.of("accept","SUCCESS","reject","DANGER","reject-final","DANGER","confirm","SUCCESS","menu","SECONDARY","view","SECONDARY","list","SECONDARY"));
    public Map<String,String> durationLabels = new LinkedHashMap<>();
    public java.util.List<String> punishmentDurations = java.util.List.of("10s", "10m", "10h", "10d");
    @eu.okaeri.configs.annotation.Comment("Сохранять файлы из канала также для админ-меню ботов. Требует включённого Message Content Intent в Discord Developer Portal; после изменения нужен перезапуск Discord-бота. В самом канале файлы видны независимо от этой настройки.")
    public boolean captureDiscordEvidence = false;
    public int maxReasonLength = 300;
    @eu.okaeri.configs.annotation.Comment("Кнопок в ряду на этапе publication. 0 — использовать общее значение, допустимо 1–5")
    public int discordPublicationPerRow = 0;
    @eu.okaeri.configs.annotation.Comment("Кнопок в ряду на этапе submitted. 0 — использовать общее значение, допустимо 1–5")
    public int discordSubmittedPerRow = 0;
    @eu.okaeri.configs.annotation.Comment("Кнопок в ряду на этапе list. 0 — использовать общее значение, допустимо 1–5")
    public int discordListPerRow = 0;
    @eu.okaeri.configs.annotation.Comment("Кнопок в ряду на этапе details. 0 — использовать общее значение, допустимо 1–5")
    public int discordDetailsPerRow = 0;
    @eu.okaeri.configs.annotation.Comment("Кнопок в ряду на этапе punishment. 0 — использовать общее значение, допустимо 1–5")
    public int discordPunishmentPerRow = 0;
    @eu.okaeri.configs.annotation.Comment("Кнопок в ряду на этапе duration. 0 — использовать общее значение, допустимо 1–5")
    public int discordDurationPerRow = 0;
    @eu.okaeri.configs.annotation.Comment("Кнопок в ряду на этапе reason. 0 — использовать общее значение, допустимо 1–5")
    public int discordReasonPerRow = 0;
    @eu.okaeri.configs.annotation.Comment("Кнопок в ряду на этапе confirmation. 0 — использовать общее значение, допустимо 1–5")
    public int discordConfirmationPerRow = 0;
    @eu.okaeri.configs.annotation.Comment("Кнопок в ряду на этапе rejection. 0 — использовать общее значение, допустимо 1–5")
    public int discordRejectionPerRow = 0;
    @eu.okaeri.configs.annotation.Comment("Кнопок в ряду на этапе result. 0 — использовать общее значение, допустимо 1–5")
    public int discordResultPerRow = 0;
    @eu.okaeri.configs.annotation.Comment("Кнопок в ряду на этапе notification. 0 — использовать общее значение, допустимо 1–5")
    public int discordNotificationPerRow = 0;
    @eu.okaeri.configs.annotation.Comment("Кнопок в ряду на этапе error. 0 — использовать общее значение, допустимо 1–5")
    public int discordErrorPerRow = 0;
    public int discordButtonsPerRow = 2;
    public String discordActionStyle = "SUCCESS";
    public String discordBackStyle = "SECONDARY";
    public String discordRejectStyle = "DANGER";
    public String discordInfoColor = "#FFC0E4";
    public String discordSuccessColor = "#98fb98";
    public String discordErrorColor = "#FF7171";
    public boolean enabled = false;
    public String discordChannelId = "";
    public String discordCategoryId = "";
    public int maxAttachments = 5;
    public int maxAttachmentBytes = 8 * 1024 * 1024;
    public int maxDescriptionLength = 1500;
    public int maxOpenPerReporter = 3;
    public long maxStorageBytes = 1024L * 1024 * 1024;
    public long maxDurationSeconds = 365L * 24 * 3600;
    public Map<String, String> messages = defaults();

    private static Map<String, String> defaults() {
        Map<String, String> m = new LinkedHashMap<>();

        m.put("offenderNotBound", "❌ Нельзя подать жалобу на **{offender}**: у игрока нет привязанного аккаунта.");
        m.put("discordChannelOnly", "Создать жалобу можно только кнопкой в Discord-канале подачи жалоб.");
        m.put("ticketCreationFailed", "Не удалось создать канал жалобы. Сообщите администрации: проверьте права бота, категорию и доступ к базе данных.");
        m.put("ticketCreated", "✅ Жалоба **#{id}** создана: <#{channel}>.\nПрикрепите доказательства и общайтесь с администрацией прямо в этом канале.");
        m.put("ticketInitial", "**📝 Жалоба #{id}**\n\n1. Ник игрока: **{reporter}**\n2. Ник нарушителя: **{offender}**\n3. Когда произошло: **{time}**\n4. Что произошло: {description}\n5. Доказательства: прикрепите файлы в этот канал.\n\nАдминистрация рассмотрит жалобу здесь.");
        m.put("status.CREATING", "Создание канала");
        m.put("modalIncidentTime", "Когда произошло нарушение?");
        m.put("modalIncidentTimePlaceholder", "Дата и время или примерно: 20 минут назад");
        m.put("incidentTimeRequired", "Укажите точное или примерное время нарушения (до 100 символов).");
        m.put("incidentTimeUnknown", "Не указано");
        m.put("incidentTimeLine", "Время нарушения: **{time}**");
        m.put("modalTitle", "Создать жалобу");
        m.put("modalOffender", "Ник нарушителя");
        m.put("modalDescription", "Что произошло");
        
        m.put("durationLabel", "Срок, например 10m");
        m.put("durationModal", "Длительность наказания");
        m.put("confirm", "✅ Выдать наказание");
        m.put("confirmPunishment", "**⚠️ Подтверждение наказания**\n\nТип: **{decision}**\nСрок: **{duration}**\nПричина: **{reason}**");

        m.put("listItem", "#{id} · {offender} · {status}");
        m.put("back", "⬅️ Назад");
        m.put("rejectConfirm", "⚠️ Отклонить жалобу **#{id}**?");
        m.put("reasonPrompt", "**📝 Причина наказания**\n\nНапишите причину следующим сообщением в личке бота или нажмите «Указать причину».");
        m.put("writeReason", "✏️ Указать причину");
        m.put("reasonModal", "Причина наказания");
        m.put("reasonLabel", "Причина");
        m.put("notifyOn", "🔔 Уведомления: вкл");
        m.put("notifyOff", "🔕 Уведомления: выкл");
        m.put("create", "Создать жалобу"); m.put("list", "Жалобы");

        m.put("publish", "Сообщите о нарушении правил сервера.");
        m.put("published", "Кнопка жалобы опубликована.");
        
        m.put("unavailable", "Система жалоб или бот недоступны. Проверьте настройки.");
        m.put("denied", "Нет доступа либо аккаунт Minecraft больше не привязан.");
        m.put("error", "Операция не выполнена. Повторите позже; при неопределённом результате обратитесь к администратору.");
        m.put("stale", "Жалоба уже обработана, действие устарело или запись не найдена.");

        m.put("invalid", "Некорректный ввод или превышен лимит. Проверьте ник, длину текста и размер файлов.");
        m.put("limit", "Достигнут лимит открытых жалоб или хранилища.");
        
        m.put("cancelled", "Черновик отменён.");
        
        m.put("new", "Новая жалоба #{id}: {reporter} → {offender}");
        m.put("archivePage", "**📝 Закрытые жалобы — страница {page}**");
        m.put("archiveEmpty", "Закрытых жалоб пока нет.");
        m.put("archiveDetails", "Заявитель: **{reporter}**\nНарушитель: **{offender}**\nОписание: {description}\n\nРешение: **{archiveDecision}**\nСрок: **{duration}**\nПричина: {archiveReason}\n\n{closedAt}");
        m.put("archiveRejected", "Отклонена");
        m.put("archiveAccepted", "Принята");
        m.put("archiveNoReason", "—");
        m.put("archiveUnknownDate", "—");
        m.put("details", "**📝 Жалоба #{id}**\nЗаявитель: {reporter}\nНарушитель: {offender}\nВремя нарушения: {time}\nОписание: {description}\nСтатус: {status}\nРешение: {decision}\nДлительность: {duration}\nДоказательств: {count}");
        
        m.put("next", "Далее"); m.put("previous", "Назад");
        m.put("accept", "Принять"); m.put("reject", "Отклонить"); 
        m.put("choose", "**⚖️ Жалоба #{id}**\n\nВыберите наказание:");
        m.put("ban", "Бан"); m.put("mute", "Мут"); m.put("warn", "Предупреждение"); m.put("skip", "Без наказания");
        m.put("duration", "Жалоба #{id}: выберите срок или отправьте свой (например 10m, 10s, 10h, 10d).");
        m.put("custom", "Свой срок");
        m.put("accepted", "Жалоба #{id} принята. Решение: {decision}, срок: {duration}. Причина: {reason}. Чат закрыт.");
        m.put("rejected", "Жалоба #{id} отклонена. Чат закрыт.");
        m.put("punishmentFailureDetails", "❌ Наказание не выдано: {failure}\nЖалоба #{id} остаётся открытой.");
        m.put("punishmentFailure.PLUGIN_UNAVAILABLE", "FlectonePulse не установлен или выключен");
        m.put("punishmentFailure.API_NOT_READY", "API FlectonePulse ещё не готово");
        m.put("punishmentFailure.UNKNOWN_PLAYER", "ник нарушителя не найден в базе FlectonePulse");
        m.put("punishmentFailure.MODULE_DISABLED", "модуль наказания выключен или недоступен консоли в FlectonePulse");
        m.put("punishmentFailure.GROUP_WEIGHT", "выдача запрещена проверкой веса групп FlectonePulse");
        m.put("punishmentFailure.DUPLICATE", "у игрока уже есть такое наказание, а check_duplicate включён в FlectonePulse");
        m.put("punishmentFailure.TIME_LIMIT", "этот срок запрещён настройками time_limits в FlectonePulse");
        m.put("punishmentFailure.SAVE_REJECTED", "FlectonePulse не сохранил наказание: проверьте его журнал и базу данных");
        
        m.put("uncertain", "Результат наказания требует проверки администратором. Повторная выдача заблокирована. Жалоба #{id}.");

        m.put("notifyOn", "🔔 Уведомления о заявках: вкл"); m.put("notifyOff", "🔕 Уведомления о заявках: выкл");
        m.put("ticketName", "report-{id}"); m.put("status.DRAFT", "Черновик"); m.put("status.OPEN", "Открыта");
        m.put("status.DECIDING", "Проверка результата"); m.put("status.ACCEPTED", "Принята");
        m.put("status.REJECTED", "Отклонена"); m.put("status.CANCELLED", "Отменена");
        return m;
    }
    public String text(String key) { return messages.getOrDefault(key, defaults().getOrDefault(key, key)); }
    public int buttonsPerRow(String stage,z.caAuth.account.BindingType platform) {
        int custom=switch(stage) {
            case "publication" -> discordPublicationPerRow;
            case "submitted" -> discordSubmittedPerRow;
            case "list" -> discordListPerRow;
            case "details" -> discordDetailsPerRow;
            case "punishment" -> discordPunishmentPerRow;
            case "duration" -> discordDurationPerRow;
            case "reason" -> discordReasonPerRow;
            case "confirmation" -> discordConfirmationPerRow;
            case "rejection" -> discordRejectionPerRow;
            case "result" -> discordResultPerRow;
            case "notification" -> discordNotificationPerRow;
            case "error" -> discordErrorPerRow;
            default -> 0;
        };
        return custom==0?discordButtonsPerRow:custom;
    }

    public void validateLimits() {
        if(discordErrorPerRow<0 || discordErrorPerRow>5) throw new IllegalArgumentException("Invalid discordErrorPerRow");
        if(discordNotificationPerRow<0 || discordNotificationPerRow>5) throw new IllegalArgumentException("Invalid discordNotificationPerRow");
        if(discordResultPerRow<0 || discordResultPerRow>5) throw new IllegalArgumentException("Invalid discordResultPerRow");
        if(discordRejectionPerRow<0 || discordRejectionPerRow>5) throw new IllegalArgumentException("Invalid discordRejectionPerRow");
        if(discordConfirmationPerRow<0 || discordConfirmationPerRow>5) throw new IllegalArgumentException("Invalid discordConfirmationPerRow");
        if(discordReasonPerRow<0 || discordReasonPerRow>5) throw new IllegalArgumentException("Invalid discordReasonPerRow");
        if(discordDurationPerRow<0 || discordDurationPerRow>5) throw new IllegalArgumentException("Invalid discordDurationPerRow");
        if(discordPunishmentPerRow<0 || discordPunishmentPerRow>5) throw new IllegalArgumentException("Invalid discordPunishmentPerRow");
        if(discordDetailsPerRow<0 || discordDetailsPerRow>5) throw new IllegalArgumentException("Invalid discordDetailsPerRow");
        if(discordListPerRow<0 || discordListPerRow>5) throw new IllegalArgumentException("Invalid discordListPerRow");
        if(discordSubmittedPerRow<0 || discordSubmittedPerRow>5) throw new IllegalArgumentException("Invalid discordSubmittedPerRow");
        if(discordPublicationPerRow<0 || discordPublicationPerRow>5) throw new IllegalArgumentException("Invalid discordPublicationPerRow");

        if(punishmentDurations==null || punishmentDurations.size()>100 || maxReasonLength<1 || maxReasonLength>1000 || discordButtonsPerRow<1 || discordButtonsPerRow>5) throw new IllegalArgumentException("Invalid report presentation");
        var validStyles = java.util.Set.of("PRIMARY","SECONDARY","SUCCESS","DANGER");
        for(String style:buttonStyles.values()) if(style==null || !validStyles.contains(style.toUpperCase(java.util.Locale.ROOT))) throw new IllegalArgumentException("Invalid button style");
        for(String style:java.util.List.of(
                discordActionStyle == null ? "" : discordActionStyle,
                discordBackStyle == null ? "" : discordBackStyle,
                discordRejectStyle == null ? "" : discordRejectStyle)) {
            if(!validStyles.contains(style.toUpperCase(java.util.Locale.ROOT))) throw new IllegalArgumentException("Invalid report button style: " + style);
        }
        java.awt.Color.decode(discordInfoColor); java.awt.Color.decode(discordSuccessColor); java.awt.Color.decode(discordErrorColor);
        for(String duration:punishmentDurations) z.caAuth.reports.ReportService.parseDuration(duration,maxDurationSeconds);
        if (maxAttachments < 1 || maxAttachments > 10 || maxAttachmentBytes < 1 || maxAttachmentBytes > 8 * 1024 * 1024
                || maxDescriptionLength < 1 || maxDescriptionLength > 1500 || maxOpenPerReporter < 1
                || maxOpenPerReporter > 20 || maxStorageBytes < maxAttachmentBytes
                || maxDurationSeconds < 10 || maxDurationSeconds > 3650L * 86400) throw new IllegalArgumentException("Invalid reports limits");
    }
}
