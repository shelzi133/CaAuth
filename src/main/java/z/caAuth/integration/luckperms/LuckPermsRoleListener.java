package z.caAuth.integration.luckperms;

import net.luckperms.api.LuckPerms;
import net.luckperms.api.LuckPermsProvider;
import net.luckperms.api.context.ImmutableContextSet;
import net.luckperms.api.event.EventSubscription;
import net.luckperms.api.event.node.NodeAddEvent;
import net.luckperms.api.event.node.NodeClearEvent;
import net.luckperms.api.event.node.NodeRemoveEvent;
import net.luckperms.api.model.PermissionHolder;
import net.luckperms.api.model.group.Group;
import net.luckperms.api.model.user.User;
import net.luckperms.api.node.Node;
import net.luckperms.api.node.NodeType;
import net.luckperms.api.node.types.InheritanceNode;
import org.bukkit.Bukkit;
import org.bukkit.plugin.java.JavaPlugin;
import z.caAuth.bots.discord.DiscordBot;
import z.caAuth.config.RolesConfig;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import java.util.stream.Collectors;

public class LuckPermsRoleListener implements AutoCloseable {

    private final JavaPlugin plugin;
    private final Supplier<DiscordBot> discordBot;
    private final RolesConfig rolesConfig;
    private final List<EventSubscription<?>> subscriptions = new ArrayList<>();
    private final Map<UUID, CompletableFuture<Void>> userQueues = new ConcurrentHashMap<>();
    private volatile LuckPerms api;

    public LuckPermsRoleListener(JavaPlugin plugin, Supplier<DiscordBot> discordBot, RolesConfig rolesConfig) {
        this.plugin = plugin;
        this.discordBot = discordBot;
        this.rolesConfig = rolesConfig;
    }

    public synchronized void register() {
        close();
        if (!Bukkit.getPluginManager().isPluginEnabled("LuckPerms")) {
            plugin.getLogger().warning("LuckPerms не найден или не включён, синхронизация ролей через LP отключена");
            return;
        }
        if (!rolesConfig.isDonateRole() && !rolesConfig.isStaffRole()) {
            return;
        }

        try {
            api = LuckPermsProvider.get();
        } catch (IllegalStateException e) {
            plugin.getLogger().warning("LuckPerms API ещё не готов: " + e.getMessage());
            return;
        }

        subscriptions.add(api.getEventBus().subscribe(plugin, NodeAddEvent.class,
                event -> handle(event.getTarget(), event.getNode())));
        subscriptions.add(api.getEventBus().subscribe(plugin, NodeRemoveEvent.class,
                event -> handle(event.getTarget(), event.getNode())));
        subscriptions.add(api.getEventBus().subscribe(plugin, NodeClearEvent.class,
                event -> handle(event.getTarget(), null)));

        plugin.getLogger().info("LuckPerms интеграция ролей (донат/персонал) включена");
    }

    @Override
    public synchronized void close() {
        for (EventSubscription<?> sub : subscriptions) {
            try {
                sub.close();
            } catch (Exception ignored) {
            }
        }
        subscriptions.clear();
    }

    private void handle(PermissionHolder target, Node node) {
        if (node != null && !(node instanceof InheritanceNode)) return;
        if (!(target instanceof User user)) return;

        UUID uuid = user.getUniqueId();
        userQueues.compute(uuid, (key, prev) -> {
            CompletableFuture<Void> base = prev != null ? prev : CompletableFuture.completedFuture(null);
            return base.thenRunAsync(() -> sync(user, uuid),
                    r -> Bukkit.getScheduler().runTaskAsynchronously(plugin, r))
                    .exceptionally(err -> null);
        });
    }

    private void sync(User user, UUID uuid) {
        DiscordBot bot = discordBot.get();
        if (bot == null || !bot.isRunning()) return;
        LuckPerms lp = api;
        if (lp == null) return;

        ImmutableContextSet staticContexts = lp.getContextManager().getStaticContext();
        Set<String> currentGroups = user.getNodes(NodeType.INHERITANCE).stream()
                .filter(n -> n.getValue() && !n.hasExpired())
                .filter(n -> n.getContexts().isEmpty() || staticContexts.isSatisfiedBy(n.getContexts()))
                .map(n -> n.getGroupName().toLowerCase())
                .collect(Collectors.toSet());

        if (rolesConfig.isDonateRole()) {
            String tier = highestWeightGroup(currentGroups, rolesConfig.getDonateGroups());
            bot.getRoleService().syncDonateRole(uuid, tier);
        }
        if (rolesConfig.isStaffRole()) {
            String staffGroup = highestWeightGroup(currentGroups, rolesConfig.getStaffGroups());
            bot.getRoleService().syncStaffRole(uuid, staffGroup);
        }
    }

    private String highestWeightGroup(Set<String> currentGroups, Set<String> configuredGroups) {
        String best = null;
        int bestWeight = Integer.MIN_VALUE;

        for (String group : currentGroups) {
            if (!configuredGroups.contains(group)) continue;

            int weight = groupWeight(group);
            if (best == null || weight > bestWeight) {
                best = group;
                bestWeight = weight;
            }
        }
        return best;
    }

    private int groupWeight(String groupName) {
        LuckPerms lp = api;
        if (lp == null) return 0;
        Group group = lp.getGroupManager().getGroup(groupName);
        if (group == null) return 0;
        return group.getWeight().orElse(0);
    }
}
