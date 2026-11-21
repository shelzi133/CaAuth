package z.caAuth.titul;

import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.java.JavaPlugin;
import z.caTitul.api.CustomTitleRequests;
import z.caTitul.api.TitleDecision;
import z.caTitul.api.TitleDecisionEvent;
import z.caTitul.api.TitleRequest;
import z.caTitul.api.TitleRequestEvent;
import z.caAuth.titul.TitulService.Decision;
import z.caAuth.titul.TitulService.Status;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

final class TitulHook {

    private TitulHook() {
    }

    private static CustomTitleRequests api(JavaPlugin plugin) {
        RegisteredServiceProvider<CustomTitleRequests> provider =
                plugin.getServer().getServicesManager().getRegistration(CustomTitleRequests.class);
        return provider == null ? null : provider.getProvider();
    }

    static boolean present(JavaPlugin plugin) {
        return api(plugin) != null;
    }

    static void listen(JavaPlugin plugin, Consumer<TitulRequest> requests, BiConsumer<TitulRequest, Boolean> offlineDecisions) {
        plugin.getServer().getPluginManager().registerEvents(new Listener() {
            @EventHandler
            public void onRequest(TitleRequestEvent event) {
                requests.accept(convert(event.request()));
            }

            @EventHandler
            public void onDecision(TitleDecisionEvent event) {
                if (!event.online()) {
                    offlineDecisions.accept(convert(event.request()), event.accepted());
                }
            }
        }, plugin);
    }

    static List<TitulRequest> pending(JavaPlugin plugin) {
        CustomTitleRequests api = api(plugin);
        List<TitulRequest> result = new ArrayList<>();
        if (api != null) {
            for (TitleRequest request : api.pending()) {
                result.add(convert(request));
            }
        }
        return result;
    }

    static TitulRequest find(JavaPlugin plugin, int id) {
        CustomTitleRequests api = api(plugin);
        TitleRequest request = api == null ? null : api.find(id);
        return request == null ? null : convert(request);
    }

    static byte[] preview(JavaPlugin plugin, int id) {
        CustomTitleRequests api = api(plugin);
        return api == null ? null : api.preview(id);
    }

    static CompletableFuture<Decision> accept(JavaPlugin plugin, int id) {
        CustomTitleRequests api = api(plugin);
        if (api == null) {
            return CompletableFuture.completedFuture(new Decision(Status.UNAVAILABLE, null, false));
        }
        return api.accept(id).thenApply(TitulHook::convert);
    }

    static Decision reject(JavaPlugin plugin, int id) {
        CustomTitleRequests api = api(plugin);
        if (api == null) {
            return new Decision(Status.UNAVAILABLE, null, false);
        }
        return convert(api.reject(id));
    }

    private static Decision convert(TitleDecision decision) {
        Status status = switch (decision.status()) {
            case DONE -> Status.DONE;
            case NOT_FOUND -> Status.NOT_FOUND;
            case LIMIT -> Status.LIMIT;
            case FAILED -> Status.FAILED;
        };
        TitulRequest request = decision.request() == null ? null : convert(decision.request());
        return new Decision(status, request, decision.online());
    }

    private static TitulRequest convert(TitleRequest request) {
        return new TitulRequest(request.id(), request.player(), request.playerName(), request.plainTitle(),
                request.createdAt());
    }
}
