package org.moera.search.index;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.moera.search.config.Config;
import org.opensearch.client.opensearch.OpenSearchClient;
import org.opensearch.client.opensearch.core.UpdateByQueryRequest;
import org.opensearch.client.opensearch.core.UpdateByQueryResponse;
import org.opensearch.client.transport.OpenSearchTransport;
import org.springframework.test.util.ReflectionTestUtils;

class IndexTest {

    @ParameterizedTest
    @ValueSource(strings = {"search-index", "another-search-index"})
    void publisherUpdateTargetsConfiguredIndex(String indexName) {
        var requests = new ArrayList<UpdateByQueryRequest>();
        var transport = (OpenSearchTransport) Proxy.newProxyInstance(
            OpenSearchTransport.class.getClassLoader(), new Class<?>[]{OpenSearchTransport.class},
            (proxy, method, args) -> {
                if (method.getName().equals("options")) {
                    return null;
                }
                if (method.getName().equals("performRequest")) {
                    requests.add((UpdateByQueryRequest) args[0]);
                    return new UpdateByQueryResponse.Builder().updated(1L).build();
                }
                throw new UnsupportedOperationException(method.getName());
            }
        );
        var config = new Config();
        config.getIndex().setIndexName(indexName);
        var index = new Index();
        ReflectionTestUtils.setField(index, "config", config);
        ReflectionTestUtils.setField(index, "client", new OpenSearchClient(transport));

        assertThatCode(() ->
            index.updatePublishersByPostingId("posting-id", List.of("source", "publisher"), List.of("subscriber"))
        ).doesNotThrowAnyException();

        assertThat(requests).hasSize(1);
        var request = requests.getFirst();
        assertThat(request.index()).containsExactly(indexName);
        assertThat(request.query().term().field()).isEqualTo("postingId");
        assertThat(request.query().term().value().stringValue()).isEqualTo("posting-id");
        var parameters = request.script().inline().params();
        assertThat((Object) parameters.get("publishers").to(List.class)).isEqualTo(List.of("source", "publisher"));
        assertThat((Object) parameters.get("news").to(List.class)).isEqualTo(List.of("subscriber"));
    }

}
