package com.ratelimitx.gateway;

import java.util.Set;
import com.ratelimitx.route.Origins;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import static org.assertj.core.api.Assertions.*;

class GatewayBoundaryTests {
    @Test
    void connectionCanNominateOtherwiseAllowedFields() {
        HttpHeaders source = new HttpHeaders();
        source.add("Connection", "Accept, keep-alive");
        source.add("Connection", "content-LANGUAGE");
        source.add("Accept", "*/*");
        source.add("Content-Language", "fr");
        source.add("Content-Type", "application/json");
        source.add("X-Forwarded-For", "example");
        var clean = GatewayConfiguration.sanitize(source, Set.of("accept", "content-language", "content-type"));
        assertThat(clean.size()).isOne();
        assertThat(clean.getFirst("Content-Type")).isEqualTo("application/json");
    }

    @Test
    void onlyExactOriginsWithSafeAddresses() {
        Origins origins = new Origins("http://127.0.0.1:8081");
        assertThat(origins.permits("http://127.0.0.1:8081")).isTrue();
        for (String suffix : new String[]{"0", "/x", "?url=other", "#part", "@example.org"})
            assertThat(origins.permits("http://127.0.0.1:8081" + suffix)).isFalse();
        assertThat(new Origins("").permits("http://127.0.0.1:8081")).isFalse();
        for (String invalid : new String[]{"http://169.254.169.254:80", "https://user@host:443",
                "http://metadata.google.internal:80", "http://example.org", "ftp://test:21"})
            assertThatIllegalArgumentException().isThrownBy(() -> new Origins(invalid));
    }

    @Test
    void rejectsAmbiguousPathsBeforeMatching() {
        assertThat(GatewayAuthenticationFilter.safe("/gateway/items/a%20b.json")).isTrue();
        for (String path : new String[]{"//host", "/./", "/../", "/%2f", "/%5C", "/%252F", "/x;y", "/x\\y"})
            assertThat(GatewayAuthenticationFilter.safe("/gateway/items" + path)).isFalse();
    }
}
