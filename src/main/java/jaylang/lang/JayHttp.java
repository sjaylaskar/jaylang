/**
 * Copyright Reserved - <a href=https://in.linkedin.com/in/subhajoylaskar>Subhajoy Laskar</a>.
 */
package jaylang.lang;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class JayHttp {
    private static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(30);
    private static final HttpClient CLIENT = HttpClient.newBuilder()
            .followRedirects(HttpClient.Redirect.NORMAL)
            .connectTimeout(DEFAULT_TIMEOUT)
            .build();

    private JayHttp() {
    }

    public record TextResponse(int status, String body, HttpHeaders headers) {
        public Map<String, List<String>> headerMap() {
            return headers.map();
        }
    }

    public static TextResponse get(String uri) {
        return request("GET", uri, null, null, Map.of());
    }

    public static TextResponse get(String uri, Map<String, String> headers) {
        return request("GET", uri, null, null, headers);
    }

    public static TextResponse post(String uri, String contentType, String body) {
        return request("POST", uri, contentType, body, Map.of());
    }

    public static TextResponse postJson(String uri, String body) {
        return request("POST", uri, "application/json; charset=utf-8", body, Map.of());
    }

    public static TextResponse putJson(String uri, String body) {
        return request("PUT", uri, "application/json; charset=utf-8", body, Map.of());
    }

    public static TextResponse delete(String uri) {
        return request("DELETE", uri, null, null, Map.of());
    }

    public static TextResponse request(String method,
                                       String uri,
                                       String contentType,
                                       String body,
                                       Map<String, String> headers) {
        String normalizedMethod = method == null || method.isBlank() ? "GET" : method.trim().toUpperCase();
        try {
            HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(uri))
                    .timeout(DEFAULT_TIMEOUT);
            Map<String, String> merged = new LinkedHashMap<>();
            if (headers != null) {
                merged.putAll(headers);
            }
            if (contentType != null && !contentType.isBlank() && !merged.containsKey("Content-Type")) {
                merged.put("Content-Type", contentType);
            }
            for (Map.Entry<String, String> entry : merged.entrySet()) {
                builder.header(entry.getKey(), entry.getValue());
            }
            String requestBody = body == null ? "" : body;
            if (normalizedMethod.equals("GET") || normalizedMethod.equals("DELETE")) {
                builder.method(normalizedMethod, requestBody.isEmpty()
                        ? HttpRequest.BodyPublishers.noBody()
                        : HttpRequest.BodyPublishers.ofString(requestBody));
            } else {
                builder.method(normalizedMethod, HttpRequest.BodyPublishers.ofString(requestBody));
            }
            HttpResponse<String> response = CLIENT.send(builder.build(), HttpResponse.BodyHandlers.ofString());
            return new TextResponse(response.statusCode(), response.body(), response.headers());
        } catch (IOException ex) {
            throw new IllegalStateException("HTTP request failed for " + normalizedMethod + " " + uri + ": " + describeIOException(ex), ex);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("HTTP request interrupted for " + normalizedMethod + " " + uri, ex);
        }
    }

    private static String describeIOException(IOException ex) {
        if (ex.getMessage() != null && !ex.getMessage().isBlank()) {
            return ex.getMessage();
        }
        Throwable cause = ex.getCause();
        if (cause != null && cause.getMessage() != null && !cause.getMessage().isBlank()) {
            return cause.getClass().getSimpleName() + ": " + cause.getMessage();
        }
        return ex.getClass().getSimpleName();
    }
}
