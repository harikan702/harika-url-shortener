package com.harika.shortener;

import java.net.URI;
import java.util.Locale;

final class DestinationPolicy {
    private DestinationPolicy() { }

    static URI validate(String value) {
        if (value == null || value.length() > 2048 || value.chars().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("Destination must be a URL of at most 2048 characters.");
        }
        URI uri;
        try { uri = URI.create(value); }
        catch (IllegalArgumentException e) { throw new IllegalArgumentException("Invalid destination URL."); }
        String host = uri.getHost();
        if (!("https".equalsIgnoreCase(uri.getScheme()) || "http".equalsIgnoreCase(uri.getScheme()))
                || host == null || uri.getUserInfo() != null) {
            throw new IllegalArgumentException("Use an absolute HTTP(S) URL without embedded credentials.");
        }
        host = host.toLowerCase(Locale.ROOT);
        // Domain names only: avoids alternate encodings of loopback and private IP literals.
        if (!host.matches("(?=.{1,253}$)[a-z0-9](?:[a-z0-9.-]*[a-z0-9])?\\.[a-z]{2,63}")
                || host.endsWith(".localhost") || host.endsWith(".local") || host.endsWith(".internal")) {
            throw new IllegalArgumentException("Destination must use a public domain name; IP literals and local names are not supported.");
        }
        return uri;
    }
}
