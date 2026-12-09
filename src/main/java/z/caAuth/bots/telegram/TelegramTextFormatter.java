package z.caAuth.bots.telegram;

import z.caAuth.util.Colors;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class TelegramTextFormatter {

    private static final Pattern BOLD = Pattern.compile("\\*\\*(.+?)\\*\\*", Pattern.DOTALL);
    private static final Pattern CODE_PY = Pattern.compile("```py\\s*(.+?)\\s*```", Pattern.DOTALL);
    private static final Pattern CODE = Pattern.compile("```(.+?)```", Pattern.DOTALL);
    private static final Pattern HTML_TAG = Pattern.compile("<(/?)([a-zA-Z]+)(?:\\s[^>]*)?>");

    private TelegramTextFormatter() {
    }

    public static String convertMarkdownToHtml(String text) {
        if (text == null) {
            return "";
        }
        text = Colors.processTelegramColors(text);
        text = BOLD.matcher(text).replaceAll("<b>$1</b>");
        text = CODE_PY.matcher(text).replaceAll("<code>$1</code>");
        text = CODE.matcher(text).replaceAll("<code>$1</code>");
        return text;
    }

    public static String escapeHtml(String text) {
        if (text == null) {
            return "";
        }
        return text.replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;")
                .replace("'", "&#39;");
    }

    public static String truncateHtml(String text, int maxLength) {
        if (text == null || text.length() <= maxLength) {
            return text == null ? "" : text;
        }
        int limit = Math.max(1, maxLength - 32);
        String cut = text.substring(0, Math.min(limit, text.length()));
        // Avoid cutting inside an incomplete HTML tag or entity
        int lastLt = cut.lastIndexOf('<');
        int lastGt = cut.lastIndexOf('>');
        if (lastLt > lastGt) {
            cut = cut.substring(0, lastLt);
        }
        int lastAmp = cut.lastIndexOf('&');
        int lastSemi = cut.lastIndexOf(';');
        if (lastAmp > lastSemi && cut.length() - lastAmp <= 10) {
            cut = cut.substring(0, lastAmp);
        }
        // Close any still-open HTML tags
        Deque<String> open = new ArrayDeque<>();
        Matcher matcher = HTML_TAG.matcher(cut);
        while (matcher.find()) {
            boolean closing = "/".equals(matcher.group(1));
            String tag = matcher.group(2).toLowerCase();
            if (!closing) {
                open.push(tag);
            } else if (!open.isEmpty() && open.peek().equals(tag)) {
                open.pop();
            }
        }
        StringBuilder sb = new StringBuilder(cut).append("…");
        while (!open.isEmpty()) {
            sb.append("</").append(open.pop()).append('>');
        }
        if (sb.length() > maxLength) {
            String plain = HTML_TAG.matcher(text).replaceAll("");
            return plain.length() <= maxLength ? plain : plain.substring(0, Math.max(0, maxLength - 1)) + "…";
        }
        return sb.toString();
    }
}
