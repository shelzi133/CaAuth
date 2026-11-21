package z.caAuth.reports;

import java.util.List;

public interface ReportTransport {
    record Choice(String label, String action) {}
    record View(String text, List<Choice> choices, List<ReportStore.Evidence> evidence, boolean evidencePrompt, String stage) {
        public View(String text,List<Choice> choices,List<ReportStore.Evidence> evidence,boolean evidencePrompt) {
            this(text,choices,evidence,evidencePrompt,"default");
        }
        public View at(String stage) { return new View(text,choices,evidence,evidencePrompt,stage); }
        public View(String text, List<Choice> choices, List<ReportStore.Evidence> evidence) {
            this(text, choices, evidence, false);
        }
        public View(String text, List<Choice> choices) {
            this(text, choices, List.of());
        }
    }
    void send(String user, View view) throws Exception;
    String createTicket(Report report, View summary, java.util.Set<String> admins) throws Exception;
    void deleteTicket(String channel) throws Exception;
}
