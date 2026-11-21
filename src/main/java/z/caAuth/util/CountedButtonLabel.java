package z.caAuth.util;

public final class CountedButtonLabel {
    private CountedButtonLabel() {}

    public static String format(String template,long count) {
        if(count>0) return template.contains("{count}")?template.replace("{count}",String.valueOf(count)):template+" ("+count+")";
        return template.replaceAll("\\s*[\\(\\[]\\s*\\{count}\\s*[\\)\\]]", "")
                .replace("{count}","").replaceAll("[\\s:·|–—-]+$","").strip();
    }
}
