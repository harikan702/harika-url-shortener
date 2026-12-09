package com.harika.shortener;

import static org.assertj.core.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:links;MODE=PostgreSQL;DB_CLOSE_DELAY=-1")
@AutoConfigureMockMvc
class LinkApiTest {
    @Autowired MockMvc mvc;
    @Autowired LinkService links;
    @Autowired JdbcTemplate jdbc;

    @Test void createRedirectAndAnalytics() throws Exception {
        String alias = "test-" + UUID.randomUUID().toString().substring(0, 8);
        mvc.perform(post("/api/links").with(user("author").roles("AUTHOR"))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"destination\":\"https://example.com/docs\",\"alias\":\"" + alias + "\"}"))
                .andExpect(status().isCreated()).andExpect(header().string("Location", "/api/links/" + alias));
        mvc.perform(get("/s/" + alias)).andExpect(status().isFound())
                .andExpect(header().string("Location", "https://example.com/docs"))
                .andExpect(header().string("Cache-Control", "no-store"));
        mvc.perform(head("/s/" + alias)).andExpect(status().isFound());
        mvc.perform(get("/api/links/" + alias).with(user("reviewer").roles("REVIEWER")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.clicks").value(1));
    }

    @ParameterizedTest
    @ValueSource(strings = {"javascript:alert(1)", "ftp://example.com", "https://user:pass@example.com", "http://127.0.0.1", "http://2130706433", "http://localhost", "http://host.internal", "http://[::1]", "/relative"})
    void rejectsUnsafeDestinations(String destination) {
        assertThatThrownBy(() -> links.create(destination, null, null)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test void duplicateAliasConflicts() throws Exception {
        String alias = "alias-" + UUID.randomUUID().toString().substring(0, 8);
        links.create("https://example.com", alias, null);
        mvc.perform(post("/api/links").with(user("author").roles("AUTHOR"))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"destination\":\"https://example.org\",\"alias\":\"" + alias + "\"}"))
                .andExpect(status().isConflict());
    }

    @Test void expiredAndDisabledLinksDoNotCountClicks() throws Exception {
        var expired = links.create("https://example.com", null, Instant.now().plusSeconds(60));
        jdbc.update("UPDATE short_link SET expires_at=? WHERE code=?", java.time.OffsetDateTime.now().minusMinutes(1), expired.code());
        mvc.perform(get("/s/" + expired.code())).andExpect(status().isGone());
        assertThat(links.get(expired.code()).clicks()).isZero();
        var disabled = links.create("https://example.com", null, null);
        links.disable(disabled.code());
        links.disable(disabled.code());
        mvc.perform(get("/s/" + disabled.code())).andExpect(status().isGone());
        assertThat(links.get(disabled.code()).clicks()).isZero();
    }

    @Test void concurrentRedirectsDoNotLoseClicks() throws Exception {
        var link = links.create("https://example.com", null, null);
        var pool = Executors.newFixedThreadPool(8);
        try {
            var calls = IntStream.range(0, 100).<java.util.concurrent.Callable<Void>>mapToObj(i -> () -> { links.resolve(link.code(), true); return null; }).toList();
            for (var result : pool.invokeAll(calls)) result.get();
        } finally { pool.shutdownNow(); }
        assertThat(links.get(link.code()).clicks()).isEqualTo(100);
    }

    @Test void enforcesAuthenticationAndRoles() throws Exception {
        mvc.perform(post("/api/links").contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isUnauthorized());
        mvc.perform(post("/api/links").with(user("reviewer").roles("REVIEWER"))
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isForbidden());
        mvc.perform(get("/s/not-found")).andExpect(status().isNotFound());
    }

    @Test void exposesSwaggerAndHealth() throws Exception {
        mvc.perform(get("/v3/api-docs")).andExpect(status().isOk()).andExpect(jsonPath("$.info.title").value("Harika URL Shortener"));
        mvc.perform(get("/swagger-ui/index.html")).andExpect(status().isOk());
        mvc.perform(get("/actuator/health")).andExpect(status().isOk());
    }

    @Test void realBasicCredentialsAuthenticateBothRoles() throws Exception {
        mvc.perform(get("/api/runs/graph").with(httpBasic("author", "local-author-change-me")))
                .andExpect(status().isOk());
        mvc.perform(get("/api/runs/graph").with(httpBasic("reviewer", "local-reviewer-change-me")))
                .andExpect(status().isOk());
        mvc.perform(get("/api/runs/graph").with(httpBasic("author", "wrong-password")))
                .andExpect(status().isUnauthorized());
    }
}
