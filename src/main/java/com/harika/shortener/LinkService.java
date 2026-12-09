package com.harika.shortener;

import java.net.URI;
import java.security.SecureRandom;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
class LinkService {
    record Link(String code, String destination, String shortUrl, Instant createdAt,
                Instant expiresAt, long clicks, Instant lastAccessedAt, boolean disabled) { }

    private static final char[] ALPHABET = "0123456789abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ".toCharArray();
    private final SecureRandom random = new SecureRandom();
    private final JdbcTemplate jdbc;
    private final String baseUrl;

    LinkService(JdbcTemplate jdbc, @Value("${app.base-url}") String baseUrl) {
        this.jdbc = jdbc;
        this.baseUrl = baseUrl.replaceAll("/+$", "");
    }

    Link create(String destination, String alias, Instant expiresAt) {
        URI uri = DestinationPolicy.validate(destination);
        if (uri.getHost().equalsIgnoreCase(URI.create(baseUrl).getHost())) {
            throw new IllegalArgumentException("Links back to this service are not allowed.");
        }
        if (alias != null && !alias.matches("[A-Za-z0-9_-]{4,32}")) {
            throw new IllegalArgumentException("Alias must contain 4-32 letters, digits, underscores or hyphens.");
        }
        if (expiresAt != null && !expiresAt.isAfter(Instant.now())) {
            throw new IllegalArgumentException("Expiry must be in the future.");
        }
        for (int attempt = 0; attempt < 5; attempt++) {
            String code = alias == null ? randomCode() : alias;
            try {
                jdbc.update("INSERT INTO short_link(code,destination,created_at,expires_at) VALUES (?,?,?,?)",
                        code, uri.toASCIIString(), OffsetDateTime.now(ZoneOffset.UTC),
                        expiresAt == null ? null : expiresAt.atOffset(ZoneOffset.UTC));
                return get(code);
            } catch (DuplicateKeyException collision) {
                if (alias != null) throw new ResponseStatusException(HttpStatus.CONFLICT, "Alias is already in use.");
            }
        }
        throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Could not allocate a code; retry later.");
    }

    Link get(String code) {
        return jdbc.query("SELECT * FROM short_link WHERE code=?", this::map, code).stream().findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Link not found."));
    }

    @Transactional
    URI resolve(String code, boolean countClick) {
        // A single conditional update serializes increments and prevents lost clicks.
        if (countClick) {
            var now = OffsetDateTime.now(ZoneOffset.UTC);
            jdbc.update("UPDATE short_link SET clicks=clicks+1,last_accessed_at=? WHERE code=? AND disabled=FALSE AND (expires_at IS NULL OR expires_at>?)",
                    now, code, now);
        }
        Link link = get(code);
        if (link.disabled() || (link.expiresAt() != null && !link.expiresAt().isAfter(Instant.now()))) {
            throw new ResponseStatusException(HttpStatus.GONE, "Link has expired or was disabled.");
        }
        return URI.create(link.destination());
    }

    void disable(String code) {
        if (jdbc.update("UPDATE short_link SET disabled=TRUE WHERE code=?", code) == 0) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Link not found.");
        }
    }

    private String randomCode() {
        var code = new StringBuilder(8);
        for (int i = 0; i < 8; i++) code.append(ALPHABET[random.nextInt(ALPHABET.length)]);
        return code.toString();
    }

    private Link map(ResultSet row, int ignored) throws SQLException {
        var expiry = row.getObject("expires_at", OffsetDateTime.class);
        var last = row.getObject("last_accessed_at", OffsetDateTime.class);
        return new Link(row.getString("code"), row.getString("destination"), baseUrl + "/s/" + row.getString("code"),
                row.getObject("created_at", OffsetDateTime.class).toInstant(), expiry == null ? null : expiry.toInstant(),
                row.getLong("clicks"), last == null ? null : last.toInstant(), row.getBoolean("disabled"));
    }
}
