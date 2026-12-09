package z.caAuth.integration.plan;

import com.djrapitops.plan.capability.CapabilityService;
import com.djrapitops.plan.query.QueryService;
import z.caAuth.config.RolesConfig;

import java.util.Optional;
import java.util.function.Consumer;

public class PlanHook {

    private final RolesConfig rolesConfig;

    public PlanHook(RolesConfig rolesConfig) {
        this.rolesConfig = rolesConfig;
    }

    public Optional<PlaytimeProvider> hookIntoPlan() {
        try {
            CapabilityService capabilities = CapabilityService.getInstance();
            if (!capabilities.hasCapability("QUERY_API")) return Optional.empty();
            return Optional.of(new PlaytimeProvider(QueryService.getInstance(), rolesConfig));
        } catch (IllegalStateException | NoClassDefFoundError planNotEnabled) {
            return Optional.empty();
        }
    }

    public void registerEnableListener(Consumer<PlaytimeProvider> onReady) {
        try {
            CapabilityService.getInstance().registerEnableListener(isPlanEnabled -> {
                if (isPlanEnabled) {
                    hookIntoPlan().ifPresent(onReady);
                }
            });
        } catch (IllegalStateException | NoClassDefFoundError ignored) {
        }
    }
}
