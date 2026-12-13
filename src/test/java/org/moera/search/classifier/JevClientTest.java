package org.moera.search.classifier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.lang.reflect.Proxy;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Flow;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.moera.search.config.Config;
import org.slf4j.LoggerFactory;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.ObjectMapper;

class JevClientTest {

    private static final String TOKEN_LIMIT = """
        {"detail":{"error_type":"max_tokens_exceeded"}}
        """;

    private final HttpClient httpClient = mock(HttpClient.class);
    private final RetryBackoff backoff = mock(RetryBackoff.class);
    private final ObjectMapper objectMapper = new ObjectMapper();
    private JevClient client;

    @BeforeEach
    void setUp() {
        var config = new Config();
        config.setJevApiKey("test-key");
        when(backoff.nextDelay(any())).thenReturn(Duration.ZERO);
        client = new JevClient();
        ReflectionTestUtils.setField(client, "config", config);
        ReflectionTestUtils.setField(client, "objectMapper", objectMapper);
        ReflectionTestUtils.setField(client, "httpClient", httpClient);
        ReflectionTestUtils.setField(client, "backoff", backoff);
    }

    @Test
    void sendsMessageAndExactQuestionAndReturnsProbability() throws Exception {
        when(httpClient.send(any(), any(HttpResponse.BodyHandler.class))).thenReturn(response(200, success(), null));

        assertThat(client.classify("Buy <b>this</b> today")).isEqualTo(0.97);

        var request = ArgumentCaptor.forClass(HttpRequest.class);
        verify(httpClient).send(request.capture(), any(HttpResponse.BodyHandler.class));
        assertThat(request.getValue().uri().toString()).isEqualTo("https://api.typesafe.ai/v1/systemone");
        assertThat(request.getValue().headers().firstValue("Authorization")).contains("Bearer test-key");
        assertThat(request.getValue().timeout()).isPresent();
        var payload = objectMapper.readTree(body(request.getValue()));
        assertThat(payload.path("state").path("message").asString()).isEqualTo("Buy <b>this</b> today");
        assertThat(payload.path("model").asString()).isEqualTo("jev-latest");
        assertThat(payload.path("questions").path("advertising").path("type").asString()).isEqualTo("noul");
        assertThat(payload.path("questions").path("advertising").path("instructions").asString())
            .isEqualTo("Is `message` an advertising?");
    }

    @Test
    void tokenLimitShortensTheCurrentMessageAtWordBoundariesWithoutBackoff() throws Exception {
        var tooLong = response(400, TOKEN_LIMIT, null);
        when(httpClient.send(any(), any(HttpResponse.BodyHandler.class)))
            .thenReturn(tooLong, tooLong, response(200, success(), null));

        assertThat(client.classify("zero one two three four five")).isEqualTo(0.97);

        assertMessages("zero one two three four five", "zero one two three", "zero one two");
        verify(backoff, never()).nextDelay(any());
    }

    @Test
    void tokenLimitKeepsEightyPercentOfCodePointsWithoutSpacesAndPreservesRetries() throws Exception {
        var rateLimit = response(429, "{}", "2");
        when(httpClient.send(any(), any(HttpResponse.BodyHandler.class)))
            .thenReturn(response(400, TOKEN_LIMIT, null), rateLimit, rateLimit, rateLimit, rateLimit,
                response(200, success(), null));

        assertThat(client.classify("1234567🙂90")).isEqualTo(0.97);

        assertMessages("1234567🙂90", "1234567🙂", "1234567🙂", "1234567🙂", "1234567🙂", "1234567🙂");
        verify(backoff, times(4)).nextDelay("2");
    }

    @Test
    void tokenLimitNeverSendsAnEmptyMessage() throws Exception {
        when(httpClient.send(any(), any(HttpResponse.BodyHandler.class))).thenReturn(response(400, TOKEN_LIMIT, null));

        assertThatThrownBy(() -> client.classify("🙂")).isInstanceOf(JevClient.JevException.class)
            .hasMessageContaining("400");
        verify(httpClient).send(any(), any(HttpResponse.BodyHandler.class));
    }

    @ParameterizedTest
    @ValueSource(strings = {"not json", "{}", "{\"detail\":{\"message\":\"max_tokens_exceeded\"}}"})
    void otherBadRequestsAreNotRetried(String body) throws Exception {
        when(httpClient.send(any(), any(HttpResponse.BodyHandler.class))).thenReturn(response(400, body, null));

        assertThatThrownBy(() -> client.classify("long message")).isInstanceOf(JevClient.JevException.class)
            .hasMessageContaining("400");
        verify(httpClient).send(any(), any(HttpResponse.BodyHandler.class));
    }

    @Test
    void retriesRateLimitsAndServerErrorsWithBackoff() throws Exception {
        when(httpClient.send(any(), any(HttpResponse.BodyHandler.class)))
            .thenReturn(response(429, "{}", "2"), response(529, "{}", null), response(200, success(), null));

        assertThat(client.classify("message")).isEqualTo(0.97);
        verify(backoff).nextDelay("2");
        verify(backoff).nextDelay(null);
    }

    @Test
    void retriesTransportFailures() throws Exception {
        when(httpClient.send(any(), any(HttpResponse.BodyHandler.class)))
            .thenThrow(new IOException("Connection reset"))
            .thenReturn(response(200, success(), null));

        assertThat(client.classify("message")).isEqualTo(0.97);
        verify(backoff).nextDelay(null);
    }

    @Test
    void permanentHttpErrorsDoNotRetryImmediately() throws Exception {
        when(httpClient.send(any(), any(HttpResponse.BodyHandler.class))).thenReturn(response(401, "{}", null));

        assertThatThrownBy(() -> client.classify("message")).isInstanceOf(IOException.class).hasMessageContaining("401");
        verify(backoff, never()).nextDelay(any());
        verify(httpClient).send(any(), any(HttpResponse.BodyHandler.class));
    }

    @Test
    void persistentErrorsStopAfterFourRetriesAndPreserveRetryAfter() throws Exception {
        when(httpClient.send(any(), any(HttpResponse.BodyHandler.class))).thenReturn(response(503, "{}", "120"));

        assertThatThrownBy(() -> client.classify("message"))
            .isInstanceOf(JevClient.JevException.class)
            .satisfies(e -> assertThat(((JevClient.JevException) e).getRetryAfter()).isEqualTo("120"));
        verify(backoff, times(4)).nextDelay("120");
        verify(httpClient, times(5)).send(any(), any(HttpResponse.BodyHandler.class));
    }

    @Test
    void invalidMissingAndNonNumericProbabilitiesAreRejected() throws Exception {
        for (String value : List.of("-0.1", "1.1", "null", "\"0.5\"")) {
            when(httpClient.send(any(), any(HttpResponse.BodyHandler.class)))
                .thenReturn(response(200, "{\"answers\":{\"advertising\":{\"type\":\"noul\",\"noul\":" + value + "}}}", null));
            assertThatThrownBy(() -> client.classify("message")).isInstanceOf(IOException.class);
        }
        when(httpClient.send(any(), any(HttpResponse.BodyHandler.class))).thenReturn(response(200, "not json", null));
        assertThatThrownBy(() -> client.classify("message")).isInstanceOf(IOException.class);
    }

    @ParameterizedTest
    @ValueSource(ints = {200, 401, 429})
    void logsFullFailedResponseAtDebugLevel(int status) throws Exception {
        String body = """
            {
              "error": {"message": "Request failed", "details": ["first", "last"]}
            }
            """;
        when(httpClient.send(any(), any(HttpResponse.BodyHandler.class))).thenReturn(response(status, body, null));
        var logger = (Logger) LoggerFactory.getLogger(JevClient.class);
        var previousLevel = logger.getLevel();
        var appender = new ListAppender<ILoggingEvent>();
        appender.start();
        logger.addAppender(appender);
        logger.setLevel(Level.DEBUG);

        try {
            assertThatThrownBy(() -> client.classify("message")).isInstanceOf(IOException.class);
            assertThat(appender.list).filteredOn(event -> event.getLevel() == Level.DEBUG)
                .extracting(ILoggingEvent::getFormattedMessage)
                .hasSize(status == 429 ? 5 : 1)
                .allSatisfy(message -> assertThat(message).contains(body));
        } finally {
            logger.setLevel(previousLevel);
            logger.detachAppender(appender);
            appender.stop();
        }
    }

    @Test
    void interruptionIsPropagatedWithoutRetry() throws Exception {
        when(httpClient.send(any(), any(HttpResponse.BodyHandler.class))).thenThrow(new InterruptedException());

        assertThatThrownBy(() -> client.classify("message")).isInstanceOf(InterruptedException.class);
        verify(backoff, never()).nextDelay(any());
    }

    private void assertMessages(String... expected) throws Exception {
        var requests = ArgumentCaptor.forClass(HttpRequest.class);
        verify(httpClient, times(expected.length)).send(requests.capture(), any(HttpResponse.BodyHandler.class));
        assertThat(requests.getAllValues())
            .extracting(request -> objectMapper.readTree(body(request)).path("state").path("message").asString())
            .containsExactly(expected);
    }

    private static String success() {
        return "{\"answers\":{\"advertising\":{\"type\":\"noul\",\"noul\":0.97}}}";
    }

    @SuppressWarnings("unchecked")
    private static HttpResponse<String> response(int status, String body, String retryAfter) {
        var headers = HttpHeaders.of(
            retryAfter == null ? Map.of() : Map.of("Retry-After", List.of(retryAfter)), (name, value) -> true);
        return (HttpResponse<String>) Proxy.newProxyInstance(
            HttpResponse.class.getClassLoader(), new Class<?>[]{HttpResponse.class}, (proxy, method, arguments) ->
                switch (method.getName()) {
                    case "statusCode" -> status;
                    case "body" -> body;
                    case "headers" -> headers;
                    default -> throw new UnsupportedOperationException(method.getName());
                }
        );
    }

    private static String body(HttpRequest request) {
        var result = new StringBuilder();
        request.bodyPublisher().orElseThrow().subscribe(new Flow.Subscriber<>() {

            @Override
            public void onSubscribe(Flow.Subscription subscription) {
                subscription.request(Long.MAX_VALUE);
            }

            @Override
            public void onNext(ByteBuffer item) {
                result.append(StandardCharsets.UTF_8.decode(item));
            }

            @Override
            public void onError(Throwable throwable) {
                throw new AssertionError(throwable);
            }

            @Override
            public void onComplete() {
            }

        });
        return result.toString();
    }

}
