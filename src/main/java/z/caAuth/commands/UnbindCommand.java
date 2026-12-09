package z.caAuth.commands;

import org.bukkit.OfflinePlayer;
import org.bukkit.command.CommandSender;
import org.bukkit.plugin.java.JavaPlugin;
import revxrsal.commands.annotation.Command;
import revxrsal.commands.annotation.Optional;
import revxrsal.commands.bukkit.actor.BukkitCommandActor;
import revxrsal.commands.bukkit.annotation.CommandPermission;
import z.caAuth.account.AccountManager;
import z.caAuth.account.BindingType;
import z.caAuth.binding.BindingService;
import z.caAuth.config.AuthMessagesConfig;

import java.util.UUID;

public class UnbindCommand {
    private final JavaPlugin plugin;
    private final AccountManager accountManager;
    private final BindingService bindingService;
    private final AuthMessagesConfig authMessagesConfig;

    public UnbindCommand(JavaPlugin plugin, AccountManager accountManager, BindingService bindingService,
                         AuthMessagesConfig authMessagesConfig) {
        this.plugin = plugin;
        this.accountManager = accountManager;
        this.bindingService = bindingService;
        this.authMessagesConfig = authMessagesConfig;
    }

    @Command("unbind")
    @CommandPermission("caauth.unbind")
    public void unbind(BukkitCommandActor actor, @Optional OfflinePlayer target) {
        CommandSender sender = actor.sender();
        if (target == null) {
            sender.sendMessage(authMessagesConfig.getCaauthUnbindingUsage());
            return;
        }

        UUID fallbackUUID = target.getUniqueId();
        String playerName = target.getName() != null ? target.getName() : fallbackUUID.toString();
        plugin.getServer().getScheduler().runTaskAsynchronously(plugin, () -> {
            UUID resolved = target.getName() != null ? accountManager.getBoundPlayerByName(target.getName()) : null;
            UUID playerUUID = resolved != null ? resolved : fallbackUUID;
            unbind(sender, playerUUID, playerName);
        });
    }

    private void unbind(CommandSender sender, UUID playerUUID, String playerName) {
        if (!accountManager.isAccountBound(playerUUID)) {
            sender.sendMessage(authMessagesConfig.getCaauthUnbindingNoBound(playerName));
            return;
        }

        BindingType bindingType = accountManager.getBindingType(playerUUID);
        String bindingId = accountManager.getBindingId(playerUUID);
        bindingService.unbindAccount(playerUUID);
        sender.sendMessage(authMessagesConfig.getCaauthUnbindingSuccess(playerName));
        sender.sendMessage(authMessagesConfig.getCaauthUnbindingType() + (bindingType != null ? bindingType.getDisplayName() : "?") + " §7(ID: §f" + bindingId + "§7)");
    }
}
