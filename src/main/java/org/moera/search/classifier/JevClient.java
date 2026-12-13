package org.moera.search.classifier;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;
import jakarta.inject.Inject;

import org.moera.search.config.Config;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

@Component
public class JevClient {

    public static class JevException extends IOException {

        private final String retryAfter;

        public JevException(String message, String retryAfter, Throwable cause) {
            super(message, cause);
            this.retryAfter = retryAfter;
        }

        public String getRetryAfter() {
            return retryAfter;
        }

    }

    private static final Logger log = LoggerFactory.getLogger(JevClient.class);

    private static final URI ENDPOINT = URI.create("https://api.typesafe.ai/v1/systemone");
    private static final int MAX_RETRIES = 4;

    @Inject
    private Config config;

    @Inject
    private ObjectMapper objectMapper;

    private final HttpClient httpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    private final RetryBackoff backoff = new RetryBackoff();

    private HttpRequest buildRequest(String message) {
        return HttpRequest.newBuilder(ENDPOINT)
            .header("Authorization", "Bearer " + config.getJevApiKey())
            .header("Content-Type", "application/json")
            .timeout(Duration.ofSeconds(30))
            .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(Map.of(
                "model", "jev-latest",
                "state", Map.of("message", message),
                "questions", Map.of("advertising", Map.of(
                    "type", "noul",
                    "instructions", "Is `message` an advertising?"
                ))
            ))))
            .build();
    }

    public double classify(String message) throws IOException, InterruptedException {
        var request = buildRequest(message);
        backoff.reset();
        int retries = 0;
        while (true) {
            HttpResponse<String> response;
            try {
                response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            } catch (IOException e) {
                if (retries >= MAX_RETRIES) {
                    throw new JevException("Jev connection failed after retries", null, e);
                }
                retries++;
                retry("connection error", null);
                continue;
            }

            int status = response.statusCode();
            String body = response.body();
            if (status >= 200 && status < 300) {
                try {
                    return readProbability(body);
                } catch (IOException e) {
                    log.debug("Jev returned an invalid response body: {}", body);
                    throw e;
                }
            }

            log.debug("Jev returned HTTP {} with response body: {}", status, body);
            if (status == 400 && isTokenLimitExceeded(body)) {
                message = shorten(message);
                if (!message.isEmpty()) {
                    request = buildRequest(message);
                    continue;
                }
            }

            String retryAfter = response.headers().firstValue("Retry-After").orElse(null);
            boolean retryable = status == 408 || status == 429 || status >= 500;
            if (!retryable || retries >= MAX_RETRIES) {
                throw new JevException("Jev returned HTTP " + status, retryAfter, null);
            }
            retries++;
            retry("HTTP " + status, retryAfter);
        }
    }

    private boolean isTokenLimitExceeded(String body) {
        try {
            var errorType = objectMapper.readTree(body).path("detail").path("error_type");
            return "max_tokens_exceeded".equals(errorType.asString());
        } catch (JacksonException e) {
            return false;
        }
    }

    private static String shorten(String message) {
        int length = message.codePointCount(0, message.length());
        int end = message.offsetByCodePoints(0, (int) (length * 0.8));
        int boundary = end;
        while (boundary > 0 && !Character.isWhitespace(message.charAt(boundary))) {
            boundary--;
        }
        return message.substring(0, boundary > 0 ? boundary : end).stripTrailing();
    }

    private void retry(String reason, String retryAfter) throws InterruptedException {
        var delay = backoff.nextDelay(retryAfter);
        log.warn("Jev request failed ({}), retrying in {} ms", reason, delay.toMillis());
        Thread.sleep(delay);
    }

    private double readProbability(String body) throws IOException {
        try {
            var answer = objectMapper.readTree(body).path("answers").path("advertising");
            var value = answer.path("noul");
            if (!"noul".equals(answer.path("type").asString()) || !value.isNumber()) {
                throw new IOException("Jev returned an invalid advertising answer");
            }
            double probability = value.doubleValue();
            if (!Double.isFinite(probability) || probability < 0 || probability > 1) {
                throw new IOException("Jev returned an invalid advertising probability");
            }
            return probability;
        } catch (JacksonException e) {
            throw new IOException("Jev returned invalid JSON", e);
        }
    }

}
