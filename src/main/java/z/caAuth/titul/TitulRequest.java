package z.caAuth.titul;

import java.util.UUID;

public record TitulRequest(int id, UUID player, String playerName, String plainTitle, long createdAt) {
}
