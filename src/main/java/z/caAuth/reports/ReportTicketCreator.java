package z.caAuth.reports;

import java.util.Set;

public final class ReportTicketCreator {
    private ReportTicketCreator() {}

    @FunctionalInterface
    public interface Notifications { void queue() throws Exception; }

    public static Report create(ReportStore store,ReportTransport transport,Report creating,ReportTransport.View summary,Set<String> admins,Notifications notifications) throws Exception {
        String ticket="";
        try {
            ticket=transport.createTicket(creating,summary,admins);
            if(ticket==null || !ticket.matches("[1-9][0-9]*")) throw new IllegalStateException("Invalid ticket channel ID");
            String channel=ticket;
            store.transaction(()-> {
                if(store.update("UPDATE reports SET status='OPEN',ticket=? WHERE id=? AND status='CREATING'",channel,creating.id())!=1) throw new IllegalStateException("Report creation state changed");
                notifications.queue();
            });
            return store.find(creating.id());
        } catch(Exception error) {
            if(ticket!=null && !ticket.isEmpty()) {
                try { transport.deleteTicket(ticket); }
                catch(Exception cleanup) {
                    error.addSuppressed(cleanup);
                    try {
                        store.queue(z.caAuth.account.BindingType.DISCORD, ticket, creating.id(), "delete");
                    } catch (Exception ignored) {
                    }
                }
            }
            store.update("UPDATE reports SET status='DRAFT', ticket='' WHERE id=? AND status='CREATING'",creating.id());
            throw error;
        }
    }
}
