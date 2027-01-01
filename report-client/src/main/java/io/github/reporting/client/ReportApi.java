package io.github.reporting.client;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.UUID;

/** The HTTP requests, without retries. */
final class ReportApi {

    private final HttpClient http = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(3))
            .build();
    private final String runs;
    private final String apiKey;

    ReportApi(ReportSettings settings) {
        this.runs = settings.url + "/api/v1/suites/" + settings.suite + "/runs";
        this.apiKey = settings.apiKey;
    }

    HttpResponse<String> start(String json) throws IOException, InterruptedException {
        return post("", "application/json", utf8(json));
    }

    HttpResponse<String> heartbeat(long run) throws IOException, InterruptedException {
        return post("/" + run + "/heartbeat", "application/json", new byte[0]);
    }

    HttpResponse<String> finish(long run) throws IOException, InterruptedException {
        return post("/" + run + "/finish", "application/json", new byte[0]);
    }

    HttpResponse<String> result(long run, String json, List<Attachment> files)
            throws IOException, InterruptedException {
        if (files.isEmpty()) {
            return post("/" + run + "/results", "application/json", utf8(json));
        }
        String boundary = "test-report-" + UUID.randomUUID();
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        part(body, boundary, "name=\"result\"", "application/json", utf8(json));
        for (Attachment file : files) {
            String name = file.name().replaceAll("[\"\\\\\\p{Cntrl}]", "_");
            part(body, boundary, "name=\"files\"; filename=\"" + name + "\"", file.contentType(), file.content());
        }
        body.write(utf8("--" + boundary + "--\r\n"));
        return post("/" + run + "/results", "multipart/form-data; boundary=" + boundary, body.toByteArray());
    }

    private static void part(ByteArrayOutputStream out, String boundary, String name, String type, byte[] content)
            throws IOException {
        out.write(utf8("--" + boundary + "\r\nContent-Disposition: form-data; " + name + "\r\nContent-Type: " + type
                + "\r\n\r\n"));
        out.write(content);
        out.write(utf8("\r\n"));
    }

    private HttpResponse<String> post(String path, String contentType, byte[] body)
            throws IOException, InterruptedException {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(runs + path))
                .timeout(Duration.ofSeconds(60))
                .header("Content-Type", contentType)
                .POST(HttpRequest.BodyPublishers.ofByteArray(body));
        if (apiKey != null) {
            request.header("X-Api-Key", apiKey);
        }
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static byte[] utf8(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }
}
