package com.harika.shortener;

import java.io.ByteArrayOutputStream;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.Map;
import javax.tools.ToolProvider;
import org.springframework.stereotype.Component;

/** Generates a bounded domain component from reviewed feature flags, not free-form model code. */
@Component
class ArtifactBuilder {
    String source(WorkflowRun run) {
        String base = run.baselineSource == null ? template() : run.baselineSource;
        return base.replaceAll("static final boolean EXPIRY = (true|false);", "static final boolean EXPIRY = " + run.expiry + ";")
                .replaceAll("static final String BLOCKED = \"[^\"]*\";", "static final String BLOCKED = \"" + String.join(",", run.blockedHosts) + "\";");
    }

    Map<String, String> validate(String source, boolean expiry, java.util.List<String> blockedHosts) throws Exception {
        var compiler = ToolProvider.getSystemJavaCompiler();
        if (compiler == null) throw new IllegalStateException("A JDK is required for artifact validation.");
        Path directory = Files.createTempDirectory("harika-validation-");
        try {
            Path file = directory.resolve("GeneratedShortener.java");
            Files.writeString(file, source);
            String tests = testSource(expiry, blockedHosts);
            Path testFile = directory.resolve("GeneratedShortenerTest.java");
            Files.writeString(testFile, tests);
            var errors = new ByteArrayOutputStream();
            int code = compiler.run(null, errors, errors, "--release", "17", "-Xlint:all", "-Werror", "-d", directory.toString(), file.toString(), testFile.toString());
            if (code != 0) throw new IllegalStateException("Compilation failed: " + errors.toString(StandardCharsets.UTF_8));
            try (var loader = new URLClassLoader(new java.net.URL[]{directory.toUri().toURL()}, ClassLoader.getPlatformClassLoader())) {
                loader.loadClass("GeneratedShortenerTest").getMethod("main", String[].class).invoke(null, (Object) new String[0]);
                Class<?> type = loader.loadClass("GeneratedShortener");
                Object service = type.getConstructor().newInstance();
                var create = type.getMethod("create", String.class, long.class);
                var resolve = type.getMethod("resolve", String.class, long.class);
                var clicks = type.getMethod("clicks", String.class);
                // Select a public test domain outside the configured denylist.
                String host = "example.com";
                int suffix = 0;
                while (blockedHosts.contains(host)) host = "example" + (++suffix) + ".com";
                String target = "https://" + host + "/guide";
                String id = (String) create.invoke(service, target, 100L);
                if (!target.equals(resolve.invoke(service, id, 50L))) throw new IllegalStateException("Redirect mismatch.");
                if (!Long.valueOf(1).equals(clicks.invoke(service, id))) throw new IllegalStateException("Click count mismatch.");
                expectFailure(() -> create.invoke(service, "javascript:alert(1)", 0L));
                expectFailure(() -> resolve.invoke(service, "missing", 50L));
                if (expiry) expectFailure(() -> resolve.invoke(service, id, 100L));
                else if (!target.equals(resolve.invoke(service, id, 100L))) throw new IllegalStateException("Unexpected expiry.");
                for (String blocked : blockedHosts) {
                    expectFailure(() -> create.invoke(service, "https://" + blocked + "/", 0L));
                    expectFailure(() -> create.invoke(service, "https://sub." + blocked + "/", 0L));
                }
            }
            return Map.of("GeneratedShortenerTest.java", tests, "test-report.txt", "PASS: Java 17 compilation with warnings as errors\nPASS: exported regression harness\nPASS: create and redirect\nPASS: exact click count\nPASS: invalid scheme\nPASS: missing code\nPASS: expiry=" + expiry + "\nPASS: domain denylist (" + blockedHosts.size() + " entries, including subdomains)\nSource SHA-256: " + WorkflowStore.digest(source));
        } finally {
            try (var files = Files.walk(directory)) {
                for (Path path : files.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
            }
        }
    }

    @FunctionalInterface private interface Invocation { void run() throws Exception; }

    private String testSource(boolean expiry, java.util.List<String> hosts) {
        String host = "example.com";
        int suffix = 0;
        while (hosts.contains(host)) host = "example" + (++suffix) + ".com";
        return """
                public final class GeneratedShortenerTest {
                    public static void main(String[] args) {
                        var service = new GeneratedShortener();
                        String target = "https://%s/guide";
                        String code = service.create(target, 100);
                        check(target.equals(service.resolve(code, 50)), "redirect");
                        check(service.clicks(code) == 1, "click count");
                        reject(() -> service.create("javascript:alert(1)", 0));
                        reject(() -> service.resolve("missing", 0));
                        if (%s) {
                            reject(() -> service.resolve(code, 100));
                            check(service.clicks(code) == 1, "expired requests do not count");
                        } else {
                            check(target.equals(service.resolve(code, 100)), "expiry disabled");
                        }
                        for (String host : "%s".split(",")) {
                            if (!host.isEmpty()) {
                                reject(() -> service.create("https://" + host, 0));
                                reject(() -> service.create("https://sub." + host, 0));
                            }
                        }
                    }

                    private static void check(boolean valid, String name) {
                        if (!valid) throw new AssertionError(name);
                    }

                    private static void reject(Runnable action) {
                        try { action.run(); }
                        catch (IllegalArgumentException | IllegalStateException expected) { return; }
                        throw new AssertionError("Expected rejection");
                    }
                }
                """.formatted(host, expiry, String.join(",", hosts));
    }

    private static void expectFailure(Invocation call) throws Exception {
        try { call.run(); }
        catch (java.lang.reflect.InvocationTargetException e) {
            if (e.getCause() instanceof IllegalArgumentException || e.getCause() instanceof IllegalStateException) return;
            throw e;
        }
        throw new IllegalStateException("Expected policy rejection was not observed.");
    }

    private String template() {
        return """
                import java.net.URI;
                import java.util.Locale;
                import java.util.Map;
                import java.util.concurrent.ConcurrentHashMap;
                import java.util.concurrent.atomic.AtomicLong;

                public final class GeneratedShortener {
                    static final boolean EXPIRY = false;
                    static final String BLOCKED = "";
                    private record Link(String destination, long expiresAt, AtomicLong clicks) { }
                    private final Map<String, Link> links = new ConcurrentHashMap<>();
                    private final AtomicLong sequence = new AtomicLong();

                    public String create(String destination, long expiresAt) {
                        URI uri = URI.create(destination);
                        if (!("https".equalsIgnoreCase(uri.getScheme()) || "http".equalsIgnoreCase(uri.getScheme()))
                                || uri.getHost() == null || uri.getUserInfo() != null) {
                            throw new IllegalArgumentException("Invalid destination");
                        }
                        String host = uri.getHost().toLowerCase(Locale.ROOT);
                        for (String denied : BLOCKED.split(",")) {
                            if (!denied.isEmpty() && (host.equals(denied) || host.endsWith("." + denied))) {
                                throw new IllegalArgumentException("Blocked destination");
                            }
                        }
                        String code = Long.toString(sequence.incrementAndGet(), 36);
                        links.put(code, new Link(destination, expiresAt, new AtomicLong()));
                        return code;
                    }

                    public String resolve(String code, long now) {
                        Link link = links.get(code);
                        if (link == null) throw new IllegalArgumentException("Unknown code");
                        if (EXPIRY && link.expiresAt() > 0 && now >= link.expiresAt()) {
                            throw new IllegalStateException("Expired link");
                        }
                        link.clicks().incrementAndGet();
                        return link.destination();
                    }

                    public long clicks(String code) {
                        Link link = links.get(code);
                        if (link == null) throw new IllegalArgumentException("Unknown code");
                        return link.clicks().get();
                    }
                }
                """;
    }
}
