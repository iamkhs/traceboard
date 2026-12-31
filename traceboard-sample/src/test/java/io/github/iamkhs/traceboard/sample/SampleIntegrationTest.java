package io.github.iamkhs.traceboard.sample;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.GZIPOutputStream;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(properties = {
        "traceboard.log-dir=${java.io.tmpdir}/traceboard-sample-test-logs",
        "traceboard.auth.username=traceboard",
        "traceboard.auth.password=demo-pass"
})
class SampleIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Value("${traceboard.log-dir}")
    private String logDir;

    @Test
    void fullPlugAndPlayLifecycleWorksEndToEnd() throws Exception {
        // 1. UI served publicly, branded as Traceboard, security headers set, offline-safe, 100% pure 7-bit ASCII
        String html = mockMvc.perform(get("/traceboard"))
                .andExpect(status().isOk())
                .andExpect(header().string("X-Frame-Options", "DENY"))
                .andExpect(header().string("X-Content-Type-Options", "nosniff"))
                .andExpect(header().string("Referrer-Policy", "no-referrer"))
                .andExpect(header().string("Content-Security-Policy", containsString("script-src 'self'")))
                .andExpect(content().string(containsString("Traceboard")))
                .andExpect(content().string(containsString("id=\"aroundTimeBtn\"")))
                .andExpect(content().string(containsString("/traceboard/assets/css/traceboard.css")))
                .andExpect(content().string(containsString("/traceboard/assets/js/theme-init.js")))
                .andExpect(content().string(containsString("/traceboard/assets/js/app.js")))
                .andExpect(content().string(not(containsString("fonts.googleapis.com"))))
                .andReturn()
                .getResponse()
                .getContentAsString(StandardCharsets.UTF_8);
        assertFalse(html.chars().anyMatch(ch -> ch > 0x7F), "UI HTML must be pure 7-bit ASCII");

        // Modular static assets are served publicly and pure 7-bit ASCII; unknown assets 404
        for (String assetPath : new String[]{
                "/traceboard/assets/css/traceboard.css",
                "/traceboard/assets/js/theme-init.js",
                "/traceboard/assets/js/app.js",
                "/traceboard/assets/js/api.js",
                "/traceboard/assets/js/format.js",
                "/traceboard/assets/js/summary.js",
                "/traceboard/assets/js/logs.js",
                "/traceboard/assets/js/archives.js"
        }) {
            String asset = mockMvc.perform(get(assetPath))
                    .andExpect(status().isOk())
                    .andReturn()
                    .getResponse()
                    .getContentAsString(StandardCharsets.UTF_8);
            assertFalse(asset.chars().anyMatch(ch -> ch > 0x7F), "Asset must be pure 7-bit ASCII: " + assetPath);
        }
        for (String fontPath : new String[]{
                "/traceboard/assets/fonts/inter-latin.woff2",
                "/traceboard/assets/fonts/jetbrains-mono-latin.woff2"
        }) {
            mockMvc.perform(get(fontPath))
                    .andExpect(status().isOk())
                    .andExpect(header().string("Content-Type", containsString("font/woff2")));
        }
        mockMvc.perform(get("/traceboard/assets/js/nonexistent.js"))
                .andExpect(status().isNotFound());

        // 2. API requires token
        mockMvc.perform(get("/traceboard/api/summary"))
                .andExpect(status().isUnauthorized());

        // 3. Login issues valid token
        String loginBody = mockMvc.perform(post("/traceboard/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"traceboard\",\"password\":\"demo-pass\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.username").value("traceboard"))
                .andReturn()
                .getResponse()
                .getContentAsString(StandardCharsets.UTF_8);
        String token = new ObjectMapper().readTree(loginBody).path("data").path("token").asText();

        // 4. Summary reports host app name, built-in health, and in-memory P50/P95/P99 metrics
        mockMvc.perform(get("/traceboard/api/summary")
                        .header("X-Traceboard-Token", token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("UP"))
                .andExpect(jsonPath("$.data.healthSource").value("builtin"))
                .andExpect(jsonPath("$.data.healthChecks.db").value("UP"))
                .andExpect(jsonPath("$.data.httpStats.sampled").value(false))
                .andExpect(jsonPath("$.data.httpStats.p50Ms").isNumber())
                .andExpect(jsonPath("$.data.httpStats.p95Ms").isNumber())
                .andExpect(jsonPath("$.data.httpStats.p99Ms").isNumber())
                .andExpect(jsonPath("$.data.appName").value("traceboard-sample"));

        // Backwards-compatible Authorization: Bearer fallback still works
        mockMvc.perform(get("/traceboard/api/summary")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("UP"));

        // 5. Recent + historical .gz range search + invalid range rejection
        Path dir = Path.of(logDir);
        Path archiveDir = dir.resolve("archive");
        Files.createDirectories(archiveDir);
        Files.writeString(dir.resolve("app-json.log"),
                "{\"timestamp\":\"2026-12-27T11:00:00Z\",\"level\":\"INFO\",\"requestId\":\"req-live\",\"clientIp\":\"127.0.0.1\",\"tenant\":\"default\",\"user\":\"anonymous\",\"logger\":\"Demo\",\"thread\":\"http-1\",\"message\":\"HTTP GET /demo/fast -> 200 (3 ms)\"}\n",
                StandardCharsets.UTF_8);
        try (GZIPOutputStream gzos = new GZIPOutputStream(Files.newOutputStream(archiveDir.resolve("app-json-2026-12-20.0.log.gz")))) {
            gzos.write(("{\"timestamp\":\"2026-12-20T11:00:00Z\",\"level\":\"ERROR\",\"requestId\":\"req-old\",\"clientIp\":\"127.0.0.1\",\"tenant\":\"default\",\"user\":\"anonymous\",\"logger\":\"Demo\",\"thread\":\"http-1\",\"message\":\"Boom\"}\n")
                    .getBytes(StandardCharsets.UTF_8));
        }

        mockMvc.perform(get("/traceboard/api/entries")
                        .header("X-Traceboard-Token", token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.mode").value("recent"));

        mockMvc.perform(get("/traceboard/api/entries")
                        .param("from", "2026-12-20T10:55:00Z")
                        .param("to", "2026-12-20T11:05:00Z")
                        .header("X-Traceboard-Token", token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.mode").value("range"))
                .andExpect(jsonPath("$.data.totalMatched").value(1))
                .andExpect(jsonPath("$.data.entries[0].requestId").value("req-old"))
                .andExpect(jsonPath("$.data.sourcesSearched", hasItem("app-json-2026-12-20.0.log.gz")));

        mockMvc.perform(get("/traceboard/api/entries")
                        .param("from", "2026-12-20T12:00:00Z")
                        .param("to", "2026-12-20T10:00:00Z")
                        .header("X-Traceboard-Token", token))
                .andExpect(status().isBadRequest());

        // 6. Logout revokes token immediately (via X-Traceboard-Token)
        mockMvc.perform(post("/traceboard/api/auth/logout")
                        .header("X-Traceboard-Token", token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.loggedOut").value(true));

        mockMvc.perform(get("/traceboard/api/summary")
                        .header("X-Traceboard-Token", token))
                .andExpect(status().isUnauthorized());
    }
}
