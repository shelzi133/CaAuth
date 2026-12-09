package z.caAuth.bots;

import z.caAuth.account.BindingType;
import z.caAuth.titul.TitulRequest;

public interface ChatBot {

    BindingType type();

    void start();

    void stop();

    boolean isRunning();

    boolean sendLoginConfirmation(String bindingId, String playerName, String token, int timeoutSeconds);

    String resolveDisplay(String bindingId);

    void sendNotice(String bindingId, String text);

    void sendBanNotice(String bindingId, String text);

    void sendTitulRequest(String bindingId, TitulRequest request);
}
