package z.caAuth.bots.telegram;

import z.caAuth.CaAuth;
import org.telegram.telegrambots.bots.DefaultBotOptions;
import org.telegram.telegrambots.bots.TelegramLongPollingBot;
import org.telegram.telegrambots.meta.api.methods.AnswerCallbackQuery;
import org.telegram.telegrambots.meta.api.methods.GetFile;
import org.telegram.telegrambots.meta.api.methods.commands.SetMyCommands;
import org.telegram.telegrambots.meta.api.methods.groupadministration.GetChat;
import org.telegram.telegrambots.meta.api.methods.send.SendMessage;
import org.telegram.telegrambots.meta.api.methods.send.SendPhoto;
import org.telegram.telegrambots.meta.api.methods.updatingmessages.EditMessageReplyMarkup;
import org.telegram.telegrambots.meta.api.methods.updatingmessages.EditMessageText;
import org.telegram.telegrambots.meta.api.objects.CallbackQuery;
import org.telegram.telegrambots.meta.api.objects.Chat;
import org.telegram.telegrambots.meta.api.objects.Message;
import org.telegram.telegrambots.meta.api.objects.Update;
import org.telegram.telegrambots.meta.api.objects.commands.BotCommand;
import org.telegram.telegrambots.meta.api.objects.commands.scope.BotCommandScopeDefault;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.InlineKeyboardMarkup;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.ForceReplyKeyboard;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.buttons.InlineKeyboardButton;
import org.telegram.telegrambots.meta.api.objects.InputFile;
import org.telegram.telegrambots.meta.exceptions.TelegramApiException;
import z.caAuth.account.BindingType;
import z.caAuth.banking.BankService;
import z.caAuth.privates.PrivateBotMenu;
import z.caAuth.binding.BindingService;
import z.caAuth.binding.PasswordService;
import z.caAuth.binding.TwinkService;
import z.caAuth.bots.ChatBot;
import z.caAuth.config.SkinsBotMessages;
import z.caAuth.config.SkinsConfig;
import z.caAuth.config.TelegramBotMessages;
import z.caAuth.login.LoginConfirmationManager;
import z.caAuth.skins.SkinService;
import z.caAuth.titul.TitulRequest;
import z.caAuth.titul.TitulService;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

public class TelegramBot extends TelegramLongPollingBot implements TelegramSender, ChatBot {

    private static final String LOGIN_CONFIRM_PREFIX = "login_confirm_";
    private static final String LOGIN_DENY_PREFIX = "login_deny_";

    private final CaAuth plugin;
    private final LoginConfirmationManager confirmationManager;
    private final TelegramMessageHandler messageHandler;
    private final TelegramMenu menu;
    private final TelegramSkinsMenu skins;
    private final TelegramTitulMenu titulMenu;
    private final TitulService titulService;
    private final PrivateBotMenu privateMenu;
    private final ConcurrentHashMap<String, PrivateInput> privateInputs = new ConcurrentHashMap<>();
    private final TelegramBotMessages messages;
    private final String token;
    private final z.caAuth.config.AuthConfig.Proxy activeProxy;

    private volatile boolean isRunning = false;

    public TelegramBot(CaAuth plugin, BindingService bindingService, PasswordService passwordService,
                       TwinkService twinkService, TelegramBotMessages messagesConfig, LoginConfirmationManager confirmationManager,
                       String token, DefaultBotOptions options, SkinService skinService, SkinsConfig skinsConfig,
                       SkinsBotMessages skinsBot, BankService bankService, TitulService titulService,
                       PrivateBotMenu privateMenu) {
        this(plugin, bindingService, passwordService, twinkService, messagesConfig, confirmationManager,
                token, options, null, skinService, skinsConfig, skinsBot, bankService, titulService, privateMenu);
    }

    public TelegramBot(CaAuth plugin, BindingService bindingService, PasswordService passwordService,
                       TwinkService twinkService, TelegramBotMessages messagesConfig, LoginConfirmationManager confirmationManager,
                       String token, DefaultBotOptions options, z.caAuth.config.AuthConfig.Proxy activeProxy,
                       SkinService skinService, SkinsConfig skinsConfig,
                       SkinsBotMessages skinsBot, BankService bankService, TitulService titulService,
                       PrivateBotMenu privateMenu) {
        super(options);
        this.titulService = titulService;
        this.privateMenu = privateMenu;
        this.plugin = plugin;
        this.confirmationManager = confirmationManager;
        this.token = token;
        this.activeProxy = activeProxy;
        this.messages = messagesConfig;
        this.skins = new TelegramSkinsMenu(bindingService, skinService, skinsConfig, skinsBot, this);
        this.titulMenu = new TelegramTitulMenu(titulService, skinsBot, messagesConfig, this);
        this.menu = new TelegramMenu(bindingService, passwordService, twinkService, messagesConfig, this, skins, skinsBot, bankService, titulMenu, privateMenu);
        this.messageHandler = new TelegramMessageHandler(bindingService, messagesConfig, this, menu, passwordService::isAvailable);
    }

    @Override
    public String getBotUsername() {
        return "CaAuthBot";
    }

    @Override
    public String getBotToken() {
        return token;
    }

    @Override
    public void onUpdateReceived(Update update) {
        if (!isRunning) {
            return;
        }
        if (update.hasCallbackQuery()) {
            handleCallbackQuery(update.getCallbackQuery());
            return;
        }
        if (update.hasMessage() && (update.getMessage().hasText() || update.getMessage().hasDocument() || update.getMessage().hasPhoto())) {
            Message message = update.getMessage();
            if (message.getChat().isGroupChat() || message.getChat().isSuperGroupChat()) {
                return;
            }
            String text = message.hasText() ? message.getText().trim() : message.getCaption() == null ? "" : message.getCaption().trim();
            String telegramId = String.valueOf(message.getFrom().getId());
            String ban = plugin.botBan(type(), telegramId);
            if (ban != null) {
                sendBanNotice(telegramId, ban);
                return;
            }
            titulService.admins().learn(BindingType.TELEGRAM, telegramId, message.getFrom().getUserName());
            String chatId = String.valueOf(message.getChatId());

            if (message.hasText() && handlePrivateInput(message, telegramId, chatId, text)) {
                return;
            }

            if (!message.hasText() && message.hasDocument() && skins.isAwaitingInput(telegramId)) {
                skins.handleDocument(telegramId, chatId, message.getDocument());
                return;
            }

            if (text.startsWith("/")) {
                menu.cancelNickInput(telegramId);
                skins.cancelInput(telegramId);
            } else if (menu.isAwaitingNick(telegramId)) {
                menu.handleNickInput(telegramId, chatId, text);
                return;
            } else if (menu.isAwaitingTransfer(telegramId)) {
                menu.handleTransferInput(telegramId, chatId, text);
                return;
            } else if (skins.isAwaitingInput(telegramId)) {
                skins.handleText(telegramId, chatId, text);
                return;
            }

            if (menu.isMenuCommand(text)) {
                menu.sendMenu(chatId);
                return;
            }

            messageHandler.handleMessage(text, telegramId, chatId);
            return;
        }
    }

    private void handleCallbackQuery(CallbackQuery callbackQuery) {
        if (!isRunning) {
            return;
        }
        String data = callbackQuery.getData();
        if (data == null || callbackQuery.getMessage() == null) {
            return;
        }
        Integer messageId = callbackQuery.getMessage().getMessageId();
        String chatId = String.valueOf(callbackQuery.getMessage().getChatId());
        String fromId = String.valueOf(callbackQuery.getFrom().getId());
        String ban = plugin.botBan(type(), fromId);
        if (ban != null) {
            answerCallbackQuery(callbackQuery.getId(), null);
            sendBanNotice(fromId, ban);
            return;
        }
        titulService.admins().learn(BindingType.TELEGRAM, fromId, callbackQuery.getFrom().getUserName());

        if (privateMenu != null && PrivateBotMenu.handles(data)) {
            answerCallbackQuery(callbackQuery.getId(), null);
            if (!fromId.equals(chatId)) {
                return;
            }
            privateInputs.remove(fromId);
            if (data.equals(PrivateBotMenu.HOME)) {
                menu.sendMenu(chatId);
            } else {
                String prompt = privateMenu.prompt(data);
                if (prompt != null) {
                    requestPrivateInput(chatId, data, prompt);
                } else {
                    privateMenu.open(BindingType.TELEGRAM, fromId, data,
                            screen -> renderPrivates(chatId, messageId, screen));
                }
            }
            return;
        }

        if (data.startsWith(LOGIN_CONFIRM_PREFIX)) {
            String loginToken = data.substring(LOGIN_CONFIRM_PREFIX.length());
            confirmationManager.confirm(loginToken);
            answerCallbackQuery(callbackQuery.getId(), messages.getLoginConfirmedAlert());
            editToStatusText(chatId, messageId, messages.getLoginConfirmed());
            return;
        }
        if(data.equals("rp:menu")) { answerCallbackQuery(callbackQuery.getId(),null); menu.sendMenu(chatId); return; }
        if (data.startsWith(LOGIN_DENY_PREFIX)) {
            String loginToken = data.substring(LOGIN_DENY_PREFIX.length());
            confirmationManager.deny(loginToken);
            answerCallbackQuery(callbackQuery.getId(), messages.getLoginDeniedAlert());
            editToStatusText(chatId, messageId, messages.getLoginDenied());
            return;
        }
        if (titulMenu.isTitulCallback(data)) {
            answerCallbackQuery(callbackQuery.getId(), null);
            titulMenu.handleCallback(data, fromId, chatId, messageId);
            return;
        }
        if (skins.isSkinsCallback(data)) {
            answerCallbackQuery(callbackQuery.getId(), null);
            menu.cancelNickInput(fromId);
            skins.handleCallback(data, fromId, chatId, messageId);
            return;
        }
        if (menu.isMenuCallback(data)) {
            answerCallbackQuery(callbackQuery.getId(), null);
            skins.cancelInput(fromId);
            menu.handleCallback(data, fromId, chatId, messageId);
            return;
        }
        answerCallbackQuery(callbackQuery.getId(), messages.getUnknownAction());
    }

    private record PrivateInput(String action, int messageId, long expiresAt) {}

    private void requestPrivateInput(String chatId, String action, String prompt) {
        SendMessage message = new SendMessage();
        message.setChatId(chatId);
        message.setParseMode("HTML");
        message.setText(formatPrivateMessage(prompt, privateMenu.replyHint()));
        message.setReplyMarkup(new ForceReplyKeyboard(true));
        try {
            long now = System.currentTimeMillis();
            privateInputs.values().removeIf(input -> input.expiresAt() <= now);
            Message sent = execute(message);
            privateInputs.put(chatId, new PrivateInput(action, sent.getMessageId(), now + 180_000));
        } catch (TelegramApiException e) {
            plugin.getLogger().warning("Could not open Telegram private input: " + e.getMessage());
        }
    }

    private boolean handlePrivateInput(Message message, String sender, String chatId, String text) {
        if (privateMenu == null || !sender.equals(chatId) || message.getReplyToMessage() == null) {
            return false;
        }
        PrivateInput input = privateInputs.get(sender);
        if (input == null || input.messageId() != message.getReplyToMessage().getMessageId()
                || !privateInputs.remove(sender, input)) {
            return false;
        }
        if (input.expiresAt() <= System.currentTimeMillis()) {
            sendMessage(chatId, formatPrivateMessage(privateMenu.title(), privateMenu.inputExpired()), true);
            return true;
        }
        privateMenu.submit(BindingType.TELEGRAM, sender, input.action(), text,
                screen -> renderPrivates(chatId, null, screen));
        return true;
    }

    private void renderPrivates(String chatId, Integer messageId, PrivateBotMenu.Screen screen) {
        List<List<InlineKeyboardButton>> rows = screen.rows().stream().map(row -> row.stream().map(button -> {
            InlineKeyboardButton item = new InlineKeyboardButton(button.text());
            item.setCallbackData(button.id());
            return item;
        }).toList()).toList();
        InlineKeyboardMarkup keyboard = new InlineKeyboardMarkup();
        keyboard.setKeyboard(rows);
        String text = formatPrivateMessage(screen.title(), screen.text());
        plugin.getServer().getScheduler().runTaskAsynchronously(plugin, () -> {
            if (messageId == null) {
                sendMessage(chatId, text, true, keyboard);
            } else {
                editMessage(chatId, messageId, text, true, keyboard);
            }
        });
    }

    private static String formatPrivateMessage(String title, String text) {
        return "<b>" + TelegramTextFormatter.escapeHtml(title) + "</b>\n\n" + TelegramTextFormatter.escapeHtml(text);
    }

    private void answerCallbackQuery(String callbackId, String text) {
        try {
            AnswerCallbackQuery answer = new AnswerCallbackQuery();
            answer.setCallbackQueryId(callbackId);
            if (text != null) {
                answer.setText(text);
            }
            answer.setShowAlert(false);
            execute(answer);
        } catch (TelegramApiException e) {
            plugin.getLogger().warning("Ошибка при ответе на CallbackQuery: " + e.getMessage());
        }
    }

    private void editToStatusText(String chatId, Integer messageId, String text) {
        EditMessageText editMessage = new EditMessageText();
        editMessage.setChatId(chatId);
        editMessage.setMessageId(messageId);
        editMessage.setText(TelegramTextFormatter.truncateHtml(TelegramTextFormatter.convertMarkdownToHtml(text), 4096));
        editMessage.setParseMode("HTML");
        try {
            execute(editMessage);
        } catch (TelegramApiException e) {
            plugin.getLogger().warning("Ошибка при редактировании сообщения: " + e.getMessage());
        }
    }

    @Override
    public boolean sendLoginConfirmation(String telegramId, String playerName, String loginToken, int timeoutSeconds) {
        if (!isRunning() || telegramId == null || telegramId.isBlank()) {
            return false;
        }
        try {
            InlineKeyboardMarkup keyboard = new InlineKeyboardMarkup();
            List<List<InlineKeyboardButton>> rows = new ArrayList<>();
            List<InlineKeyboardButton> row = new ArrayList<>();

            InlineKeyboardButton confirmBtn = new InlineKeyboardButton();
            confirmBtn.setText(messages.getLoginConfirmButton());
            confirmBtn.setCallbackData(LOGIN_CONFIRM_PREFIX + loginToken);
            row.add(confirmBtn);

            InlineKeyboardButton denyBtn = new InlineKeyboardButton();
            denyBtn.setText(messages.getLoginDenyButton());
            denyBtn.setCallbackData(LOGIN_DENY_PREFIX + loginToken);
            row.add(denyBtn);

            rows.add(row);
            keyboard.setKeyboard(rows);

            String text = TelegramTextFormatter.convertMarkdownToHtml(messages.getLoginConfirmText(playerName, timeoutSeconds));

            sendMessage(telegramId, text, true, keyboard);
            return true;
        } catch (Exception e) {
            plugin.getLogger().warning("Ошибка при отправке запроса подтверждения входа в Telegram: " + e.getMessage());
            return false;
        }
    }

    @Override
    public BindingType type() {
        return BindingType.TELEGRAM;
    }

    @Override
    public void start() {
        if (token == null || token.isEmpty()) {
            plugin.getLogger().warning("Telegram токен не настроен!");
            return;
        }
        try {
            isRunning = true;
            plugin.getServer().getScheduler().runTaskAsynchronously(plugin, this::registerCommands);
            plugin.getLogger().info("Telegram бот успешно запущен!");
        } catch (Exception e) {
            plugin.getLogger().severe("Ошибка при запуске Telegram бота: " + e.getMessage());
            e.printStackTrace();
        }
    }

    private void registerCommands() {
        try {
            List<BotCommand> commands = new ArrayList<>();
            commands.add(new BotCommand("menu", messages.getCommandMenuDescription()));
            commands.add(new BotCommand("start", messages.getCommandStartDescription()));
            execute(SetMyCommands.builder()
                    .commands(commands)
                    .scope(new BotCommandScopeDefault())
                    .build());
        } catch (TelegramApiException e) {
            plugin.getLogger().warning("Не удалось зарегистрировать команды Telegram бота: " + e.getMessage());
        }
    }

    @Override
    public void stop() {
        isRunning = false;
    }

    @Override
    public boolean isRunning() {
        return isRunning;
    }

    @Override
    public void sendMessage(String chatId, String text, boolean useHtml) {
        sendMessage(chatId, text, useHtml, null);
    }

    @Override
    public void editMessage(String chatId, Integer messageId, String text, boolean useHtml,
                            InlineKeyboardMarkup keyboard) {
        EditMessageText edit = new EditMessageText();
        edit.setChatId(chatId);
        edit.setMessageId(messageId);
        edit.setText(useHtml ? TelegramTextFormatter.truncateHtml(text, 4096) : truncatePlain(text, 4096));
        if (useHtml) {
            edit.setParseMode("HTML");
        }
        edit.setReplyMarkup(keyboard);
        try {
            execute(edit);
        } catch (TelegramApiException e) {
            plugin.getLogger().warning("Ошибка при редактировании сообщения: " + e.getMessage());
        }
    }

    public boolean requestSkinPng(String telegramId, UUID account, int slot) {
        if (!isRunning() || telegramId == null || telegramId.isBlank()) {
            return false;
        }
        String id = telegramId.trim();
        menu.cancelNickInput(id);
        skins.requestPng(id, account, slot);
        return true;
    }

    @Override
    public void sendPhoto(String chatId, String photoUrl, String caption, InlineKeyboardMarkup keyboard) {
        SendPhoto photo = new SendPhoto();
        photo.setChatId(chatId);
        photo.setPhoto(new InputFile(photoUrl));
        photo.setCaption(TelegramTextFormatter.truncateHtml(caption, 1024));
        photo.setParseMode("HTML");
        photo.setReplyMarkup(keyboard);
        try {
            execute(photo);
        } catch (TelegramApiException e) {
            plugin.getLogger().warning("Ошибка при отправке фото скина в Telegram: " + e.getMessage());
        }
    }

    @Override
    public void sendPhoto(String chatId, byte[] photo, String fileName, String caption, InlineKeyboardMarkup keyboard) {
        SendPhoto message = new SendPhoto();
        message.setChatId(chatId);
        message.setPhoto(new InputFile(new ByteArrayInputStream(photo), fileName));
        message.setCaption(TelegramTextFormatter.truncateHtml(caption, 1024));
        message.setParseMode("HTML");
        message.setReplyMarkup(keyboard);
        try {
            execute(message);
        } catch (TelegramApiException e) {
            plugin.getLogger().warning("Ошибка при отправке изображения в Telegram: " + e.getMessage());
        }
    }

    @Override
    public void sendNotice(String telegramId, String text) {
        if (!isRunning() || telegramId == null || telegramId.isBlank()) {
            return;
        }
        sendMessage(telegramId.trim(), TelegramTextFormatter.convertMarkdownToHtml(text), true);
    }

    @Override
    public void sendBanNotice(String telegramId, String text) {
        sendMessage(telegramId, text, false);
    }

    @Override
    public void sendTitulRequest(String telegramId, TitulRequest request) {
        if (!isRunning() || telegramId == null || telegramId.isBlank()) {
            return;
        }
        titulMenu.sendRequest(telegramId.trim(), request);
    }

    @Override
    public byte[] fetchFile(String fileId) throws Exception {
        GetFile getFile = new GetFile();
        getFile.setFileId(fileId);
        org.telegram.telegrambots.meta.api.objects.File meta = execute(getFile);
        String filePath = meta != null ? meta.getFilePath() : null;
        if (filePath == null || filePath.isBlank()) {
            throw new java.io.IOException("Telegram returned empty filePath for " + fileId);
        }
        java.net.URL url = java.net.URI.create("https://api.telegram.org/file/bot" + token + "/" + filePath).toURL();
        java.net.HttpURLConnection conn = activeProxy != null
                ? (java.net.HttpURLConnection) url.openConnection(z.caAuth.bots.BotProxy.toJavaProxy(activeProxy))
                : (java.net.HttpURLConnection) url.openConnection();
        conn.setConnectTimeout(15_000);
        conn.setReadTimeout(30_000);
        try {
            int code = conn.getResponseCode();
            if (code != 200) {
                throw new java.io.IOException("HTTP " + code + " downloading Telegram file");
            }
            int maxBytes = 5 * 1024 * 1024;
            try (var in = conn.getInputStream()) {
                byte[] data = in.readNBytes(maxBytes + 1);
                if (data.length > maxBytes) {
                    throw new java.io.IOException("Telegram file exceeds max size: " + maxBytes);
                }
                return data;
            }
        } finally {
            conn.disconnect();
        }
    }

    @Override
    public void clearKeyboard(String chatId, Integer messageId) {
        EditMessageReplyMarkup edit = new EditMessageReplyMarkup();
        edit.setChatId(chatId);
        edit.setMessageId(messageId);
        try {
            execute(edit);
        } catch (TelegramApiException e) {
            plugin.getLogger().warning("Ошибка при удалении кнопок сообщения: " + e.getMessage());
        }
    }

    @Override
    public void sendMessage(String chatId, String text, boolean useHtml, InlineKeyboardMarkup keyboard) {
        SendMessage message = new SendMessage();
        message.setChatId(chatId);
        message.setText(useHtml ? TelegramTextFormatter.truncateHtml(text, 4096) : truncatePlain(text, 4096));

        if (useHtml) {
            message.setParseMode("HTML");
        }
        if (keyboard != null) {
            message.setReplyMarkup(keyboard);
        }

        try {
            execute(message);
        } catch (TelegramApiException e) {
            plugin.getLogger().warning("Ошибка при отправке сообщения в Telegram: " + e.getMessage());
        }
    }

    private static String truncatePlain(String text, int max) {
        if (text == null) return "";
        return text.length() <= max ? text : text.substring(0, max - 1) + "…";
    }

    @Override
    public String resolveDisplay(String telegramUserId) {
        if (!isRunning() || telegramUserId == null || telegramUserId.isBlank()) {
            return null;
        }
        try {
            long chatId = Long.parseLong(telegramUserId.trim());
            GetChat getChat = new GetChat();
            getChat.setChatId(chatId);
            Chat chat = execute(getChat);
            if (chat.getUserName() != null && !chat.getUserName().isBlank()) {
                return "@" + chat.getUserName();
            }
            String fn = chat.getFirstName();
            if (fn != null && !fn.isBlank()) {
                String ln = chat.getLastName();
                if (ln != null && !ln.isBlank()) {
                    return fn + " " + ln;
                }
                return fn;
            }
            return null;
        } catch (Exception e) {
            return null;
        }
    }
}
