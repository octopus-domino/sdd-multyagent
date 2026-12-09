package org.sdd.common;

import java.net.URI;

/** Адрес внутреннего исполнителя. Принимает только буквальные частные IPv4, без DNS и перенаправлений. */
public final class LocalEndpoint {
    /** Не создаёт экземпляров. */
    private LocalEndpoint() {}

    /** Проверяет адрес из конфигурации оператора, не из тела запроса. */
    public static URI validate(String raw) {
        URI uri = URI.create(raw);
        String host = uri.getHost();
        if (!("http".equals(uri.getScheme()) || "https".equals(uri.getScheme())) || host == null
                || uri.getPort() < 1 || uri.getPort() > 65535 || uri.getUserInfo() != null
                || uri.getQuery() != null || uri.getFragment() != null
                || !(uri.getPath().isEmpty() || "/".equals(uri.getPath()))) {
            throw new IllegalArgumentException("Invalid internal endpoint");
        }
        String[] parts = host.split("\\.", -1);
        if (parts.length != 4) throw new IllegalArgumentException("IPv4 literal required");
        int[] octets = new int[4];
        for (int i = 0; i < 4; i++) {
            if (!parts[i].matches("0|[1-9][0-9]{0,2}")) throw new IllegalArgumentException("IPv4 literal required");
            octets[i] = Integer.parseInt(parts[i]);
            if (octets[i] > 255) throw new IllegalArgumentException("IPv4 octet out of range");
        }
        boolean local = octets[0] == 127 || octets[0] == 10
                || (octets[0] == 192 && octets[1] == 168)
                || (octets[0] == 172 && octets[1] >= 16 && octets[1] <= 31);
        if (!local) throw new IllegalArgumentException("Public endpoint forbidden");
        return uri;
    }
}
