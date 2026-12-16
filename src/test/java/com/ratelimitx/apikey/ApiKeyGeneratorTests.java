package com.ratelimitx.apikey;

import java.util.Base64;
import java.util.HashSet;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.*;

class ApiKeyGeneratorTests {
    @Test
    void generatedKeysContain32BytesInCanonicalUrlEncoding() {
        var generator = new ApiKeyGenerator();
        var sample = new HashSet<String>();
        for (int i = 0; i < 100; i++) {
            String key = generator.generate();
            assertThat(key.matches("rlx_[A-Za-z0-9_-]{43}")).isTrue();
            assertThat(ApiKeyGenerator.validFormat(key)).isTrue();
            assertThat(Base64.getUrlDecoder().decode(key.substring(4)).length).isEqualTo(32);
            assertThat(ApiKeyGenerator.displayPrefix(key).length()).isEqualTo(12);
            assertThat(sample.add(key)).isTrue();
        }
    }

    @Test
    void hashIncludesTheFullPrefixAndUsesCanonicalLowercaseHex() {
        String digest = ApiKeyGenerator.digest("rlx_example");
        assertThat(digest).isEqualTo("2cfd5bca993982c31608b635039bb89f016ae1665299938da4a23beb0982ca8d");
        assertThat(ApiKeyGenerator.digest("rlx_example")).isEqualTo(digest);
        assertThat(ApiKeyGenerator.digest("example")).isNotEqualTo(digest);
    }

    @Test
    void rejectsNonCanonicalTrailingBits() {
        assertThat(ApiKeyGenerator.validFormat("rlx_" + "A".repeat(42) + "B")).isFalse();
    }
}
