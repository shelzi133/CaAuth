package z.caAuth.integration.luckperms;

import net.luckperms.api.LuckPerms;
import net.luckperms.api.LuckPermsProvider;
import net.luckperms.api.context.DefaultContextKeys;
import net.luckperms.api.context.ImmutableContextSet;
import net.luckperms.api.model.user.User;
import net.luckperms.api.query.QueryOptions;
import net.luckperms.api.util.Tristate;

import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

public final class OfflinePermissions {

    private OfflinePermissions() {}

    public static CompletableFuture<Boolean> check(UUID account, String permission, Set<String> worlds, boolean fallback) {
        LuckPerms api = LuckPermsProvider.get();
        QueryOptions defaults = api.getContextManager().getStaticQueryOptions();
        return api.getUserManager().loadUser(account).thenApply(user -> {
            if (worlds.isEmpty()) {
                return allows(user, permission, defaults, fallback);
            }
            for (String world : worlds) {
                var context = ImmutableContextSet.builder();
                defaults.context().forEach(entry -> {
                    if (!entry.getKey().equals(DefaultContextKeys.WORLD_KEY)) {
                        context.add(entry);
                    }
                });
                context.add(DefaultContextKeys.WORLD_KEY, world.toLowerCase(Locale.ROOT));
                if (!allows(user, permission, defaults.toBuilder().context(context.build()).build(), fallback)) {
                    return false;
                }
            }
            return true;
        }).orTimeout(5, TimeUnit.SECONDS);
    }

    private static boolean allows(User user, String permission, QueryOptions options, boolean fallback) {
        Tristate result = user.getCachedData().getPermissionData(options).checkPermission(permission);
        return result == Tristate.UNDEFINED ? fallback : result.asBoolean();
    }
}
