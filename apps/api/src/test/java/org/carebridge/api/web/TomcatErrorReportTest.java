package org.carebridge.api.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.ActiveProfiles;

/**
 * Requests Tomcat refuses before Spring sees them, sent over a raw socket so no client tidies the
 * path first. They must get the JSON envelope with the usual headers, not Tomcat's HTML page.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class TomcatErrorReportTest {

    @LocalServerPort
    private int port;

    private String send(String requestLine) throws IOException {
        try (Socket socket = new Socket("localhost", port)) {
            socket.setSoTimeout(5000);
            OutputStream out = socket.getOutputStream();
            out.write((requestLine + "\r\nHost: localhost\r\nConnection: close\r\n\r\n")
                    .getBytes(StandardCharsets.ISO_8859_1));
            out.flush();
            InputStream in = socket.getInputStream();
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    @Test
    void pathsTomcatRefusesGetTheJsonEnvelope() throws IOException {
        for (String path : List.of("/api/v1/cases/a%2Fb", "/api/v1/cases/%00", "/api/v1/cases/a%5Cb%2F..%2F")) {
            String response = send("GET " + path + " HTTP/1.1");
            String head = response.substring(0, response.indexOf("\r\n\r\n")).toLowerCase(Locale.ROOT);
            String body = response.substring(response.indexOf("\r\n\r\n") + 4);
            assertThat(head).as(path).startsWith("http/1.1 400");
            assertThat(head).as(path).contains("content-type: application/json")
                    .contains("x-content-type-options: nosniff").contains("cache-control: no-store");
            assertThat(body).as(path).contains("\"request_rejected\"")
                    .doesNotContain("Tomcat").doesNotContain("<html").doesNotContain("%2F");
        }
    }

    @Test
    void ordinaryAnswersAreUntouched() throws IOException {
        String response = send("GET /api/v1/system/info HTTP/1.1");
        assertThat(response).startsWith("HTTP/1.1 200").contains("application/json");
        String refused = send("GET /api/v1/cases HTTP/1.1");
        assertThat(refused).startsWith("HTTP/1.1 401").contains("\"unauthenticated\"");
    }

    @Test
    void everyStatusMapsToAStableCode() {
        assertThat(JsonErrorReportValve.body(400)).contains("request_rejected");
        assertThat(JsonErrorReportValve.body(404)).contains("not_found");
        assertThat(JsonErrorReportValve.body(413)).contains("payload_too_large");
        assertThat(JsonErrorReportValve.body(503)).contains("internal_error");
        assertThat(JsonErrorReportValve.body(418)).contains("request_failed");
    }
}
