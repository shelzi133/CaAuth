package z.caAuth.bots.discord.role;

import z.caAuth.account.AccountManager;
import z.caAuth.bots.discord.DiscordBot;
import z.caAuth.config.RolesConfig;
import z.caAuth.integration.plan.PlaytimeProvider;

import java.util.UUID;
import java.util.function.Supplier;

public class ActiveRoleService {

    public static final int STATE_AUTO = 0;
    public static final int STATE_FORCED_ON = 1;
    public static final int STATE_FORCED_OFF = -1;

    private final AccountManager accountManager;
    private final Supplier<DiscordBot> discordBot;
    private final RolesConfig rolesConfig;
    private volatile PlaytimeProvider playtimeProvider;

    public ActiveRoleService(AccountManager accountManager, Supplier<DiscordBot> discordBot) {
        this(accountManager, discordBot, null);
    }

    public ActiveRoleService(AccountManager accountManager, Supplier<DiscordBot> discordBot, RolesConfig rolesConfig) {
        this.accountManager = accountManager;
        this.discordBot = discordBot;
        this.rolesConfig = rolesConfig;
    }

    public void setPlaytimeProvider(PlaytimeProvider playtimeProvider) {
        this.playtimeProvider = playtimeProvider;
    }

    public boolean isFeatureEnabled() {
        if (rolesConfig == null) {
            return true;
        }
        String roleId = rolesConfig.getActiveRoleId();
        return rolesConfig.getActivePlayerRole() && roleId != null && !roleId.isBlank();
    }

    public boolean isActiveRole(UUID playerUUID) {
        int state = accountManager.getActiveRoleState(playerUUID);
        if (state == STATE_FORCED_ON) {
            return true;
        }
        if (state == STATE_FORCED_OFF) {
            return false;
        }
        PlaytimeProvider provider = this.playtimeProvider;
        if (provider != null && rolesConfig != null && rolesConfig.getActivePlayerRole()) {
            try {
                return provider.getPlaytimeLastTime(playerUUID) >= rolesConfig.getRequiredTime();
            } catch (IllegalStateException ignored) {
            }
        }
        return false;
    }

    public boolean isDiscordAvailable() {
        DiscordBot bot = discordBot.get();
        return bot != null && bot.isRunning() && isFeatureEnabled();
    }

    public boolean grantActiveRole(UUID playerUUID) {
        return setActiveRole(playerUUID, true);
    }

    public boolean removeActiveRole(UUID playerUUID) {
        return setActiveRole(playerUUID, false);
    }

    private boolean setActiveRole(UUID playerUUID, boolean active) {
        if (!isFeatureEnabled()) {
            return false;
        }
        DiscordBot bot = discordBot.get();
        if (bot == null || !bot.isRunning()) {
            return false;
        }
        accountManager.setActiveRoleState(playerUUID, active ? STATE_FORCED_ON : STATE_FORCED_OFF);
        DiscordRoleService roleService = bot.getRoleService();
        roleService.syncActiveRole(playerUUID, active);
        return true;
    }
}
