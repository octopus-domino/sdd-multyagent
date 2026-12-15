package org.sdd.common;

import jakarta.servlet.http.HttpServletRequest;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.http.HttpStatus;

/** Статические идентичности из доверенной конфигурации для изолированного пилота.
 * Промышленная интеграция с IAM, отзыв токенов без рестарта и mTLS остаются отдельным этапом. */
public final class Access {
    /** Запись учётной записи; токен поставляется из переменной окружения. */
    public record Client(String id, String token, String scope, Set<String> permissions) {
        /** Не включать токен в диагностическое представление. */
        @Override public String toString() { return "Client[id=" + id + "]"; }
    }

    /** Набор учётных записей, контролируемый оператором, а не запросом агента. */
    @ConfigurationProperties("pilot.access")
    public record Settings(List<Client> clients) {}

    /** Проверенная идентичность без секретного значения токена. */
    public record Identity(String id, String scope, Set<String> permissions) {
        /** Проверяет полномочие на конкретную операцию. */
        public void require(String permission) {
            if (!permissions.contains(permission)) throw new ApiError(HttpStatus.FORBIDDEN, "forbidden");
        }
    }

    /** Неизменяемые учётные записи на время работы процесса. */
    private final List<Client> clients;
    private final java.util.function.Function<String, Identity> external;

    /** Проверяет конфигурацию при старте и запрещает совпадающие токены. */
    public Access(Settings settings) { this(settings, null); }

    /** A configured external authority exclusively owns bearer authentication. */
    public Access(Settings settings, java.util.function.Function<String, Identity> external) {
        this.external = external;
        clients = settings.clients() == null ? List.of() : List.copyOf(settings.clients());
        Set<String> tokens = new HashSet<>();
        Set<String> identities = new HashSet<>();
        for (Client client : clients) {
            Input.identifier(client.id());
            Input.identifier(client.scope());
            if (client.token() == null || client.token().length() < 32 || client.token().length() > 1024
                    || !tokens.add(client.token()) || !identities.add(client.id()) || client.permissions() == null) {
                throw new IllegalArgumentException("Invalid pilot access configuration");
            }
        }
        if (clients.isEmpty()) throw new IllegalArgumentException("No pilot identities configured");
    }

    /** Определяет полномочия только по доверенной конфигурации и предъявленному токену. */
    public Identity authenticate(HttpServletRequest request) {
        String auth = request.getHeader("Authorization");
        if (auth == null || !auth.startsWith("Bearer ") || auth.length() > (external == null ? 1031 : 16384)) {
            throw new ApiError(HttpStatus.UNAUTHORIZED, "unauthorized");
        }
        if (external != null) {
            Identity identity = external.apply(auth.substring(7));
            if (identity == null) throw new ApiError(HttpStatus.UNAUTHORIZED, "unauthorized");
            request.setAttribute("sdd.identity", identity);
            return identity;
        }
        byte[] presented = auth.substring(7).getBytes(StandardCharsets.UTF_8);
        for (Client client : clients) {
            if (MessageDigest.isEqual(presented, client.token().getBytes(StandardCharsets.UTF_8))) {
                Identity identity = new Identity(client.id(), client.scope(), Set.copyOf(client.permissions()));
                request.setAttribute("sdd.identity", identity);
                return identity;
            }
        }
        throw new ApiError(HttpStatus.UNAUTHORIZED, "unauthorized");
    }
}
