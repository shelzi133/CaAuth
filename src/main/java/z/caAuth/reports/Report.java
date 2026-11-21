package z.caAuth.reports;

import z.caAuth.account.BindingType;
import java.util.UUID;

public record Report(long id, BindingType platform, String reporterId, UUID account, String reporter,
                     String offender, String description, String status, String decision, long duration,
                     String reason, String moderator, String ticket, String chatAdmin, long created, String incidentTime, long closedAt) {
    public boolean open() { return status.equals("OPEN"); }
    public boolean closed() { return status.equals("ACCEPTED") || status.equals("REJECTED"); }
}
