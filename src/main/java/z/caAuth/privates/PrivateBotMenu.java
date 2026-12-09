package z.caAuth.privates;

import org.bukkit.Bukkit;
import org.bukkit.permissions.Permission;
import org.bukkit.plugin.java.JavaPlugin;
import z.caAuth.account.BindingType;
import z.caAuth.binding.BindingService;
import z.caAuth.config.DiscordBotMessages.EmbedType;
import z.caAuth.config.MainConfig;
import z.caAuth.config.PrivateBotMessages;
import z.caAuth.integration.luckperms.OfflinePermissions;
import z.caPrivateChunk.api.PrivateChunkApi;
import z.caPrivateChunk.api.PrivateChunkApi.Action;
import z.caPrivateChunk.api.PrivateChunkApi.Details;
import z.caPrivateChunk.api.PrivateChunkApi.Result;
import z.caPrivateChunk.api.PrivateChunkApi.Summary;
import z.caPrivateChunk.api.PrivateChunkApi.Target;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

import static java.util.concurrent.CompletableFuture.completedFuture;

public final class PrivateBotMenu {

    public static final String OPEN = "cp:l:0";
    public static final String HOME = "cp:h";
    public static final String MENU_KEY = "privates";
    private static final int PRIVATES_PER_PAGE = 4;
    private static final int DETAILS_PER_PAGE = 8;
    private static final long CONFIRM_TIMEOUT = Duration.ofMinutes(3).toMillis();
    private static final DateTimeFormatter RENT_END = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm 'UTC'")
            .withZone(ZoneOffset.UTC);

    public record Button(String text, String id, String discordStyle) {}
    public record Screen(EmbedType type, String title, String text, List<List<Button>> rows) {
        public Screen {
            title = shorten(title, 250);
            text = shorten(text, 3800);
        }
    }

    private record User(BindingType platform, String bindingId) {}
    private record Confirmation(UUID token, UUID owner, Details details, Action action, String input,
                                Target target, Details destination, long until) {}
    private record Request(String section, UUID id, Action action, int page) {}

    private final JavaPlugin plugin;
    private final BindingService binding;
    private final MainConfig mainConfig;
    private final PrivateBotMessages messages;
    private final Map<User, Confirmation> confirmations = new HashMap<>();

    private PrivateBotMenu(JavaPlugin plugin, BindingService binding, MainConfig mainConfig, PrivateBotMessages messages) {
        this.plugin = plugin;
        this.binding = binding;
        this.mainConfig = mainConfig;
        this.messages = messages;
    }

    public static PrivateBotMenu connect(JavaPlugin plugin, BindingService binding, MainConfig mainConfig,
                                         PrivateBotMessages messages) {
        if (!plugin.getServer().getPluginManager().isPluginEnabled("CaPrivateChunk")) {
            return null;
        }
        try {
            PrivateChunkApi.Result.class.getMethod("code");
            PrivateChunkApi.class.getMethod("execute", UUID.class, UUID.class, Action.class, String.class, boolean.class);
            PrivateBotMenu menu = new PrivateBotMenu(plugin, binding, mainConfig, messages);
            return menu.api() == null ? null : menu;
        } catch (LinkageError | NoSuchMethodException incompatibleVersion) {
            plugin.getLogger().warning("Update CaPrivateChunk to enable the private menu in bots.");
            return null;
        }
    }

    public static boolean handles(String id) {
        return id != null && id.startsWith("cp:");
    }

    public boolean isEnabled() {
        return mainConfig.module.privates.enabled;
    }

    public Button mainButton() {
        return button("menu", OPEN);
    }

    public String title() {
        return text("menu-title");
    }

    public String modalTitle() {
        return shorten(text("modal-title"), 45);
    }

    public String replyHint() {
        return text("reply-hint");
    }

    public String inputExpired() {
        return text("input-expired");
    }

    public String embedColor(EmbedType type) {
        return messages.text("discord-embed-colors." + type.name().toLowerCase(Locale.ROOT));
    }

    public String prompt(String id) {
        Request request = parse(id);
        if (!isEnabled() || request == null || request.action() == null || request.action() == Action.DELETE) {
            return null;
        }
        return shorten(messages.text("prompts." + actionKey(request.action())), 45);
    }

    public void open(BindingType platform, String sender, String id, Consumer<Screen> reply) {
        Request request = parse(id);
        User user = new User(platform, sender);
        withOwner(user, reply, owner -> {
            if (request == null) {
                return completedFuture(status("stale"));
            }
            PrivateChunkApi api = api();
            return switch (request.section()) {
                case "l" -> completedFuture(list(api.list(owner), request.page()));
                case "d" -> completedFuture(detailsOrStatus(api, owner, request.id(), request.page()));
                case "a" -> request.action() == Action.DELETE
                        ? mutate(api, user, owner, request, "") : completedFuture(status("form-required"));
                case "y" -> confirm(api, user, owner, request.id());
                case "n" -> completedFuture(cancel(api, user, owner, request.id()));
                default -> completedFuture(status("stale"));
            };
        });
    }

    public void submit(BindingType platform, String sender, String id, String text, Consumer<Screen> reply) {
        Request request = parse(id);
        User user = new User(platform, sender);
        withOwner(user, reply, owner -> {
            if (request == null || prompt(id) == null || text.isBlank() || text.length() > 100) {
                return completedFuture(status("invalid-input"));
            }
            PrivateChunkApi api = api();
            String input = text.strip();
            String worldName = api.actionWorld(request.action(), input);
            if (worldName != null) {
                var loadedWorld = Bukkit.getWorld(worldName);
                String canonicalName = loadedWorld != null ? loadedWorld.getName() : messages.resolveWorld(worldName);
                if (canonicalName == null) {
                    return completedFuture(status("ambiguous-world", "world", worldName));
                }
                input = canonicalName + input.substring(worldName.length());
            }
            return mutate(api, user, owner, request, input);
        });
    }

    private void withOwner(User user, Consumer<Screen> reply, Function<UUID, CompletableFuture<Screen>> request) {
        plugin.getServer().getScheduler().runTaskAsynchronously(plugin, () -> {
            UUID owner;
            try {
                owner = isEnabled() ? binding.getPlayerByBinding(user.platform(), user.bindingId()) : null;
            } catch (RuntimeException e) {
                plugin.getLogger().log(java.util.logging.Level.WARNING, "Private menu binding lookup failed", e);
                reply.accept(status("error"));
                return;
            }
            plugin.getServer().getScheduler().runTask(plugin, () -> {
                CompletableFuture<Screen> screen;
                try {
                    if (!isEnabled()) {
                        screen = completedFuture(status("unavailable"));
                    } else if (owner == null) {
                        screen = completedFuture(status("not-bound"));
                    } else if (api() == null) {
                        screen = completedFuture(status("unavailable"));
                    } else {
                        screen = request.apply(owner);
                    }
                } catch (RuntimeException e) {
                    screen = CompletableFuture.failedFuture(e);
                }
                screen.exceptionally(error -> {
                    plugin.getLogger().log(java.util.logging.Level.WARNING, "Private menu failed", error);
                    return status("error");
                }).thenAccept(reply);
            });
        });
    }

    private PrivateChunkApi api() {
        return plugin.getServer().getServicesManager().load(PrivateChunkApi.class);
    }

    private CompletableFuture<Screen> mutate(PrivateChunkApi api, User user, UUID owner, Request request, String input) {
        Details details = api.details(owner, request.id());
        if (details == null) {
            return completedFuture(status("no-access"));
        }
        Target target = null;
        Details destination = null;
        if (request.action() == Action.TRANSFER || request.action() == Action.MERGE) {
            target = api.confirmationTarget(owner, request.action(), input);
            String unboundRecipient = unboundRecipient(request.action(), input, target);
            if (unboundRecipient != null) {
                return completedFuture(result(api, owner, request.id(),
                        text("recipient-not-bound", "player", unboundRecipient)));
            }
            if (target == null) {
                String message = request.action() == Action.TRANSFER
                        ? "transfer-not-found" : "merge-not-found";
                return completedFuture(result(api, owner, request.id(), text(message)));
            }
            if (request.action() == Action.MERGE) {
                destination = api.details(owner, target.id());
                if (destination == null || target.id().equals(request.id()) || destination.community() != details.community()) {
                    return completedFuture(result(api, owner, request.id(), text("merge-type")));
                }
            }
        }
        String warning = switch (request.action()) {
            case DELETE -> messages.text("confirmations.delete");
            case SELL_CHUNK -> messages.text("confirmations.sell-chunk", "chunk", input);
            case TRANSFER -> messages.text("confirmations.transfer", "player", target.label());
            case SPLIT -> messages.text("confirmations.split", "chunk", input);
            case MERGE -> messages.text("confirmations.merge", "name", privateLabel(destination.summary()));
            default -> null;
        };
        if (warning == null) {
            return execute(api, user, owner, details, request.action(), input, null);
        }
        long now = System.currentTimeMillis();
        confirmations.values().removeIf(pending -> pending.until() <= now);
        UUID token = UUID.randomUUID();
        confirmations.put(user, new Confirmation(token, owner, details, request.action(), input, target, destination,
                now + CONFIRM_TIMEOUT));
        return completedFuture(new Screen(EmbedType.WARNING, shorten(privateLabel(details.summary()), 80), warning, List.of(List.of(
                button("confirm", "cp:y:" + token), button("cancel", "cp:n:" + token)))));
    }

    private CompletableFuture<Screen> confirm(PrivateChunkApi api, User user, UUID owner, UUID token) {
        Confirmation pending = takeConfirmation(user, owner, token);
        if (pending == null) {
            return completedFuture(status("confirm-expired"));
        }
        return execute(api, user, owner, pending.details(), pending.action(), pending.input(), pending);
    }

    private CompletableFuture<Screen> execute(PrivateChunkApi api, User user, UUID owner, Details source,
                                              Action action, String input, Confirmation pending) {
        Set<String> worlds = affectedWorlds(api, source, action, input, pending);
        CompletableFuture<UUID> ownerCheck = CompletableFuture.supplyAsync(
                () -> binding.getPlayerByBinding(user.platform(), user.bindingId()));
        CompletableFuture<String> recipientCheck = CompletableFuture.supplyAsync(
                () -> unboundRecipient(action, input, pending == null ? null : pending.target()));
        return offlinePermission(owner, action.permission(), worlds)
                .thenCombine(ownerCheck, (allowed, currentOwner) -> new Object[]{allowed, currentOwner})
                .thenCombine(recipientCheck, (pair, unbound) -> new Object[]{pair[0], pair[1], unbound})
                .thenCompose(data -> onServerThread(() -> {
                    boolean allowed = (boolean) data[0];
                    UUID currentOwner = (UUID) data[1];
                    String unboundRecipient = (String) data[2];
                    if (!isEnabled() || api() != api) {
                        return status("unavailable");
                    }
                    if (!owner.equals(currentOwner)) {
                        return status("not-bound");
                    }
                    UUID id = source.summary().id();
                    if (!source.equals(api.details(owner, id))) {
                        return status("private-changed");
                    }
                    if (pending != null && targetChanged(api, owner, pending)) {
                        return status("target-changed");
                    }
                    if (unboundRecipient != null) {
                        return result(api, owner, id, text("recipient-not-bound", "player", unboundRecipient));
                    }
                    return result(api, owner, id, api.execute(owner, id, action, input, allowed));
                }));
    }

    private String unboundRecipient(Action action, String input, Target target) {
        if (action != Action.ADD && action != Action.TRANSFER) {
            return null;
        }
        String playerName = input.split("\\s+", 2)[0];
        UUID boundAccount = binding.getBoundPlayerByName(playerName);
        if (boundAccount == null) {
            return playerName;
        }
        if (target != null) {
            return boundAccount.equals(target.id()) ? null : playerName;
        }
        org.bukkit.OfflinePlayer cached = Bukkit.getOfflinePlayerIfCached(playerName);
        UUID targetAccount = cached != null ? cached.getUniqueId() : boundAccount;
        return boundAccount.equals(targetAccount) ? null : playerName;
    }

    private Set<String> affectedWorlds(PrivateChunkApi api, Details source, Action action, String input, Confirmation pending) {
        String world = action == Action.MERGE ? null : api.actionWorld(action, input);
        if (world != null) {
            return Set.of(world);
        }
        Set<String> worlds = new HashSet<>();
        source.chunks().forEach(chunk -> worlds.add(chunk.world()));
        if (pending != null && pending.destination() != null) {
            pending.destination().chunks().forEach(chunk -> worlds.add(chunk.world()));
        }
        return worlds;
    }

    private boolean targetChanged(PrivateChunkApi api, UUID owner, Confirmation pending) {
        return (pending.target() != null
                && !pending.target().equals(api.confirmationTarget(owner, pending.action(), pending.input())))
                || (pending.destination() != null
                && !pending.destination().equals(api.details(owner, pending.destination().summary().id())));
    }

    private CompletableFuture<Boolean> offlinePermission(UUID owner, String name, Set<String> worlds) {
        if (Bukkit.getPlayer(owner) != null) {
            return completedFuture(false); // The API checks the live player's permission on this tick.
        }
        Permission permission = Bukkit.getPluginManager().getPermission(name);
        boolean fallback = permission != null && permission.getDefault().getValue(Bukkit.getOfflinePlayer(owner).isOp());
        if (!Bukkit.getPluginManager().isPluginEnabled("LuckPerms")) {
            return completedFuture(fallback);
        }
        return OfflinePermissions.check(owner, name, worlds, fallback);
    }

    private <T> CompletableFuture<T> onServerThread(Supplier<T> operation) {
        if (Bukkit.isPrimaryThread()) {
            return completedFuture(operation.get());
        }
        CompletableFuture<T> result = new CompletableFuture<>();
        plugin.getServer().getScheduler().runTask(plugin, () -> {
            try {
                result.complete(operation.get());
            } catch (RuntimeException error) {
                result.completeExceptionally(error);
            }
        });
        return result;
    }

    private Screen cancel(PrivateChunkApi api, User user, UUID owner, UUID token) {
        Confirmation pending = takeConfirmation(user, owner, token);
        return pending == null ? status("confirm-closed")
                : detailsOrStatus(api, owner, pending.details().summary().id(), 0);
    }

    private Confirmation takeConfirmation(User user, UUID owner, UUID token) {
        Confirmation pending = confirmations.get(user);
        if (pending == null || !pending.token().equals(token) || !pending.owner().equals(owner)) {
            return null;
        }
        confirmations.remove(user);
        return pending.until() > System.currentTimeMillis() ? pending : null;
    }

    private Screen result(PrivateChunkApi api, UUID owner, UUID id, Result result) {
        return resultScreen(api, owner, id, result.success() ? EmbedType.SUCCESS : EmbedType.ERROR,
                messages.result(result.code(), result.message()));
    }

    private Screen result(PrivateChunkApi api, UUID owner, UUID id, String message) {
        return resultScreen(api, owner, id, EmbedType.ERROR, message);
    }

    private Screen resultScreen(PrivateChunkApi api, UUID owner, UUID id, EmbedType type, String message) {
        List<Button> buttons = api.details(owner, id) == null
                ? List.of(mainButton(), button("home", HOME))
                : List.of(button("back", detailsId(id, 0)), mainButton());
        return new Screen(type, title(), message, List.of(buttons));
    }

    private Screen list(List<Summary> areas, int requestedPage) {
        int page = page(requestedPage, areas.size(), PRIVATES_PER_PAGE);
        int start = page * PRIVATES_PER_PAGE;
        List<List<Button>> rows = new ArrayList<>();
        for (Summary summary : areas.subList(start, Math.min(start + PRIVATES_PER_PAGE, areas.size()))) {
            rows.add(List.of(button("private", detailsId(summary.id(), 0), "name", privateLabel(summary))));
        }
        rows.add(navigation(page, areas.size(), PRIVATES_PER_PAGE, next -> "cp:l:" + next, button("home", HOME)));
        String description = areas.isEmpty() ? text("list-empty") : text("list-count", "count", Integer.toString(areas.size()));
        String title = text("list-title", "title", title(), "page", pageLabel(areas.size(), PRIVATES_PER_PAGE, page));
        return new Screen(EmbedType.INFO, title, description, rows);
    }

    private Screen detailsOrStatus(PrivateChunkApi api, UUID owner, UUID id, int requestedPage) {
        Details details = api.details(owner, id);
        if (details == null) {
            return status("no-access");
        }
        List<String> lines = new ArrayList<>();
        lines.add(text("chunks-header", "count", Integer.toString(details.chunks().size())));
        for (var chunk : details.chunks()) {
            String line = text("chunk", "world", shorten(messages.worldDisplayName(chunk.world()), 48),
                    "x", Integer.toString(chunk.x()), "z", Integer.toString(chunk.z()),
                    "block-x", Integer.toString(chunk.blockX()), "block-z", Integer.toString(chunk.blockZ()));
            if (chunk.expiresAt() > 0) {
                line += text("rent-end", "date", RENT_END.format(Instant.ofEpochMilli(chunk.expiresAt())));
            }
            lines.add(line);
        }
        lines.add(text("members-header", "count", Integer.toString(details.members().size())));
        for (var member : details.members()) {
            lines.add(text("member", "name", shorten(member.name(), 48), "role", member.role()));
        }
        if (details.members().isEmpty()) {
            lines.add(text("no-members"));
        }
        int page = page(requestedPage, lines.size(), DETAILS_PER_PAGE);
        int start = page * DETAILS_PER_PAGE;
        String title = text("detail-title", "name", shorten(privateLabel(details.summary()), 80),
                "page", pageLabel(lines.size(), DETAILS_PER_PAGE, page));
        String text = text("detail-header", "type", text(details.community() ? "type-community" : "type-solo"),
                "owner", details.ownerName());
        if (details.center() != null) {
            var center = details.center();
            text += "\n" + text("center", "world", shorten(messages.worldDisplayName(center.world()), 48),
                    "x", Integer.toString(center.blockX()), "z", Integer.toString(center.blockZ()));
        }
        text += "\n\n"
                + String.join("\n", lines.subList(start, Math.min(start + DETAILS_PER_PAGE, lines.size())));

        List<List<Button>> rows = new ArrayList<>();
        Set<Action> shownActions = EnumSet.noneOf(Action.class);
        for (List<String> keys : messages.detailRows()) {
            List<Button> row = new ArrayList<>();
            for (String key : keys) {
                Action action;
                try {
                    action = Action.valueOf(key.toUpperCase(Locale.ROOT).replace('-', '_'));
                } catch (IllegalArgumentException ignored) {
                    continue;
                }
                if ((action != Action.ROLE || details.community()) && shownActions.add(action)) {
                    row.add(action(actionKey(action), id, action));
                }
            }
            if (!row.isEmpty()) {
                rows.add(row);
            }
        }
        rows.add(navigation(page, lines.size(), DETAILS_PER_PAGE, next -> detailsId(id, next), mainButton()));
        return new Screen(EmbedType.INFO, title, text, rows);
    }

    private String privateLabel(Summary summary) {
        if (summary.name() != null) {
            return summary.name();
        }
        String label = summary.firstChunk();
        int coordinates = label.lastIndexOf(" X:");
        return coordinates < 0 ? label
                : messages.worldDisplayName(label.substring(0, coordinates)) + label.substring(coordinates);
    }

    private static int page(int requestedPage, int count, int perPage) {
        return Math.clamp(requestedPage, 0, Math.max(0, (count - 1) / perPage));
    }

    private String pageLabel(int count, int perPage, int page) {
        return count <= perPage ? "" : text("page", "current", Integer.toString(page + 1),
                "total", Integer.toString((count - 1) / perPage + 1));
    }

    private List<Button> navigation(int page, int count, int perPage, Function<Integer, String> url, Button back) {
        List<Button> buttons = new ArrayList<>();
        if (page > 0) {
            buttons.add(button("previous", url.apply(page - 1)));
        }
        buttons.add(back);
        if ((page + 1L) * perPage < count) {
            buttons.add(button("next", url.apply(page + 1)));
        }
        return buttons;
    }

    private Screen status(String key, String... placeholders) {
        return new Screen(EmbedType.ERROR, title(), text(key, placeholders),
                List.of(List.of(mainButton(), button("home", HOME))));
    }

    private String text(String key, String... placeholders) {
        return messages.text("messages." + key, placeholders);
    }

    private Button button(String key, String id, String... placeholders) {
        return new Button(shorten(messages.text("buttons." + key, placeholders), 64), id,
                messages.text("discord-button-styles." + key));
    }

    private Button action(String key, UUID id, Action action) {
        return button(key, actionId(id, action));
    }

    private static String actionKey(Action action) {
        return action.name().toLowerCase(Locale.ROOT).replace('_', '-');
    }

    private static String actionId(UUID id, Action action) {
        return "cp:a:" + id + ":" + action.name();
    }

    private static String detailsId(UUID id, int page) {
        return "cp:d:" + id + ":" + page;
    }

    private static String shorten(String text, int length) {
        if (text.length() <= length) {
            return text;
        }
        int end = length - 1;
        if (Character.isHighSurrogate(text.charAt(end - 1))) {
            end--;
        }
        return text.substring(0, end) + "…";
    }

    private static Request parse(String id) {
        if (!handles(id)) {
            return null;
        }
        String[] parts = id.split(":");
        try {
            return switch (parts[1]) {
                case "l" -> new Request("l", null, null, Integer.parseInt(parts[2]));
                case "d" -> new Request("d", UUID.fromString(parts[2]), null, Integer.parseInt(parts[3]));
                case "a" -> new Request("a", UUID.fromString(parts[2]), Action.valueOf(parts[3]), 0);
                case "y", "n" -> new Request(parts[1], UUID.fromString(parts[2]), null, 0);
                default -> null;
            };
        } catch (IllegalArgumentException | IndexOutOfBoundsException e) {
            return null;
        }
    }
}
