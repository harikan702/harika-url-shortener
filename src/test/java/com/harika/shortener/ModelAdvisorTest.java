package com.harika.shortener;

import static org.assertj.core.api.Assertions.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class ModelAdvisorTest {
    @Test void offlineModeNeedsNoCredentials() {
        var advisor = new ModelAdvisor("", "", "", new ObjectMapper());
        assertThat(advisor.review("Build a shortener").mode()).isEqualTo("OFFLINE");
    }

    @Test void validModelResponseRemainsAdvisory() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/chat", exchange -> {
            byte[] body = "{\"choices\":[{\"message\":{\"content\":\"Clarify the expiry boundary before implementation.\"}}]}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        try {
            var advisor = new ModelAdvisor("http://127.0.0.1:" + server.getAddress().getPort() + "/chat", "test", "", new ObjectMapper());
            var advice = advisor.review("Add expiry");
            assertThat(advice.mode()).isEqualTo("MODEL_ADVISORY");
            assertThat(advice.text()).contains("Clarify");
        } finally { server.stop(0); }
    }

    @Test void providerFailureFallsBackWithoutExposingProviderBodyOrKey() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/chat", exchange -> { exchange.sendResponseHeaders(503, -1); exchange.close(); });
        server.start();
        try {
            var advisor = new ModelAdvisor("http://127.0.0.1:" + server.getAddress().getPort() + "/chat", "test", "sensitive-key", new ObjectMapper());
            var advice = advisor.review("Build a shortener");
            assertThat(advice.mode()).isEqualTo("FALLBACK");
            assertThat(advice.text()).doesNotContain("sensitive-key");
        } finally { server.stop(0); }
    }
}
