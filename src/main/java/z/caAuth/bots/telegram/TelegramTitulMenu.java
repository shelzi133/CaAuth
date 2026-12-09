package z.caAuth.bots.telegram;

import org.telegram.telegrambots.meta.api.objects.replykeyboard.InlineKeyboardMarkup;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.buttons.InlineKeyboardButton;
import z.caAuth.account.BindingType;
import z.caAuth.config.SkinsBotMessages;
import z.caAuth.config.TelegramBotMessages;
import z.caAuth.titul.TitulRequest;
import z.caAuth.titul.TitulService;

import java.util.ArrayList;
import java.util.List;

public class TelegramTitulMenu {

    private static final String PREFIX = "titul_";
    private static final String ACTION_LIST = "list";
    private static final String ACTION_LIST_PAGE = "list_p_";
    private static final String ACTION_LIST_NEW = "listnew";
    private static final String ACTION_VIEW = "view_";
    private static final String ACTION_ACCEPT = "acc_";
    private static final String ACTION_REJECT = "rej_";
    private static final String ACTION_NOTIFY = "notify";
    private static final String PREVIEW_FILE = "titul.png";
    private static final int MAX_REQUESTS = 30;

    private final TitulService titulService;
    private final SkinsBotMessages botMessages;
    private final TelegramBotMessages messages;
    private final TelegramSender sender;

    public TelegramTitulMenu(TitulService titulService, SkinsBotMessages botMessages, TelegramBotMessages messages,
                             TelegramSender sender) {
        this.titulService = titulService;
        this.botMessages = botMessages;
        this.messages = messages;
        this.sender = sender;
    }

    public boolean isTitulCallback(String data) {
        return data != null && data.startsWith(PREFIX);
    }

    public InlineKeyboardButton menuButton(String telegramId) {
        if (!titulService.isAdminView(BindingType.TELEGRAM, telegramId)) {
            return null;
        }
        return button(titulService.menuLabel(botMessages.titul.menuButton), ACTION_LIST);
    }

    public void handleCallback(String data, String telegramId, String chatId, Integer messageId) {
        if (!titulService.isAvailable()) {
            send(chatId, botMessages.titul.unavailable, null);
            return;
        }
        if (!titulService.admins().isAdmin(BindingType.TELEGRAM, telegramId)) {
            send(chatId, botMessages.titul.noAccess, null);
            return;
        }
        String action = data.substring(PREFIX.length());
        if (action.equals(ACTION_LIST)) {
            sender.editMessage(chatId, messageId, html(listText()), true, listKeyboard(telegramId, 0));
        } else if (action.startsWith(ACTION_LIST_PAGE)) {
            int page = Math.max(0, parseId(action.substring(ACTION_LIST_PAGE.length())));
            sender.editMessage(chatId, messageId, html(listText()), true, listKeyboard(telegramId, page));
        } else if (action.equals(ACTION_LIST_NEW)) {
            send(chatId, listText(), listKeyboard(telegramId, 0));
        } else if (action.equals(ACTION_NOTIFY)) {
            titulService.admins().toggleNotifying(BindingType.TELEGRAM, telegramId);
            sender.editMessage(chatId, messageId, html(listText()), true, listKeyboard(telegramId, 0));
        } else if (action.startsWith(ACTION_VIEW)) {
            int id = parseId(action.substring(ACTION_VIEW.length()));
            if (!sendDetails(chatId, id, botMessages.titul.details)) {
                send(chatId, botMessages.titul.notFound, resultKeyboard());
            }
        } else if (action.startsWith(ACTION_ACCEPT)) {
            sender.clearKeyboard(chatId, messageId);
            int id = parseId(action.substring(ACTION_ACCEPT.length()));
            titulService.accept(id).thenAccept(decision -> sendDecision(chatId, decision, botMessages.titul.accepted));
        } else if (action.startsWith(ACTION_REJECT)) {
            sender.clearKeyboard(chatId, messageId);
            int id = parseId(action.substring(ACTION_REJECT.length()));
            sendDecision(chatId, titulService.reject(id), botMessages.titul.rejected);
        }
    }

    public void sendRequest(String chatId, TitulRequest request) {
        sendDetails(chatId, request.id(), botMessages.titul.newRequest);
    }

    private boolean sendDetails(String chatId, int id, String template) {
        TitulRequest request = titulService.find(id);
        if (request == null) {
            return false;
        }
        String text = format(template, request);
        InlineKeyboardMarkup keyboard = keyboard(List.of(
                row(button(botMessages.titul.acceptButton, ACTION_ACCEPT + id),
                        button(botMessages.titul.rejectButton, ACTION_REJECT + id)),
                row(button(botMessages.titul.listBackButton, ACTION_LIST_NEW))));
        byte[] preview = titulService.preview(id);
        if (preview != null) {
            sender.sendPhoto(chatId, preview, PREVIEW_FILE, html(text), keyboard);
        } else {
            send(chatId, text + "\n\n" + botMessages.titul.previewMissing, keyboard);
        }
        return true;
    }

    private void sendDecision(String chatId, TitulService.Decision decision, String doneTemplate) {
        String text = switch (decision.status()) {
            case DONE -> format(doneTemplate, decision.request());
            case LIMIT -> format(botMessages.titul.limit, decision.request());
            case FAILED -> decision.request() == null ? botMessages.titul.unavailable
                    : format(botMessages.titul.failed, decision.request());
            case NOT_FOUND -> botMessages.titul.notFound;
            case UNAVAILABLE -> botMessages.titul.unavailable;
        };
        send(chatId, text, resultKeyboard());
    }

    private String listText() {
        String template = titulService.pending().isEmpty() ? botMessages.titul.listEmpty : botMessages.titul.listTitle;
        return titulService.format(template, null);
    }

    private InlineKeyboardMarkup listKeyboard(String telegramId, int requestedPage) {
        List<TitulRequest> all = titulService.pending();
        int perRow = Math.max(1, Math.min(5, botMessages.titul.telegramButtonsPerRow));
        int pageSize = Math.max(1, Math.min(100, botMessages.titul.telegramPageSize));
        int totalPages = Math.max(1, (all.size() + pageSize - 1) / pageSize);
        int page = Math.max(0, Math.min(requestedPage, totalPages - 1));
        int from = page * pageSize;
        int to = Math.min(from + pageSize, all.size());

        List<List<InlineKeyboardButton>> rows = new ArrayList<>();
        List<InlineKeyboardButton> current = new ArrayList<>();
        for (int i = from; i < to; i++) {
            TitulRequest request = all.get(i);
            current.add(button(titulService.format(botMessages.titul.listButton, request), ACTION_VIEW + request.id()));
            if (current.size() == perRow) {
                rows.add(current);
                current = new ArrayList<>();
            }
        }
        if (!current.isEmpty()) rows.add(current);

        if (totalPages > 1) {
            List<InlineKeyboardButton> nav = new ArrayList<>();
            if (page > 0) nav.add(button("◀", ACTION_LIST_PAGE + (page - 1)));
            if (page + 1 < totalPages) nav.add(button("▶", ACTION_LIST_PAGE + (page + 1)));
            if (!nav.isEmpty()) rows.add(nav);
        }

        boolean notifying = titulService.admins().isNotifying(BindingType.TELEGRAM, telegramId);
        rows.add(row(button(notifying ? "🔔 Уведомления: ВКЛ" : "🔕 Уведомления: ВЫКЛ", ACTION_NOTIFY)));

        InlineKeyboardButton back = new InlineKeyboardButton();
        back.setText(messages.getMenuBackButton());
        back.setCallbackData(TelegramMenu.CALLBACK_PREFIX + "back");
        rows.add(row(back));
        return keyboard(rows);
    }

    private InlineKeyboardMarkup resultKeyboard() {
        return keyboard(List.of(row(button(botMessages.titul.listBackButton, ACTION_LIST_NEW))));
    }

    private String format(String template, TitulRequest request) {
        TitulRequest escaped = new TitulRequest(request.id(), request.player(),
                TelegramTextFormatter.escapeHtml(request.playerName()),
                TelegramTextFormatter.escapeHtml(request.plainTitle()), request.createdAt());
        return titulService.format(template, escaped);
    }

    private void send(String chatId, String rawMessage, InlineKeyboardMarkup keyboard) {
        sender.sendMessage(chatId, html(rawMessage), true, keyboard);
    }

    private String html(String rawMessage) {
        return TelegramTextFormatter.convertMarkdownToHtml(rawMessage);
    }

    private InlineKeyboardMarkup keyboard(List<List<InlineKeyboardButton>> rows) {
        InlineKeyboardMarkup keyboard = new InlineKeyboardMarkup();
        keyboard.setKeyboard(new ArrayList<>(rows));
        return keyboard;
    }

    private InlineKeyboardButton button(String text, String action) {
        InlineKeyboardButton button = new InlineKeyboardButton();
        button.setText(text);
        button.setCallbackData(PREFIX + action);
        return button;
    }

    private List<InlineKeyboardButton> row(InlineKeyboardButton... buttons) {
        return new ArrayList<>(List.of(buttons));
    }

    private int parseId(String raw) {
        try {
            return Integer.parseInt(raw);
        } catch (NumberFormatException e) {
            return -1;
        }
    }
}
