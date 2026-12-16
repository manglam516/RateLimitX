package com.ratelimitx.config;

import java.util.Base64;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

class JwtConfigTests {
    @Test
    void rejectsMissingMalformedAndShortSigningMaterial() {
        var config = new JwtConfig();
        assertThatIllegalArgumentException().isThrownBy(() -> config.signingKey(""));
        assertThatIllegalArgumentException().isThrownBy(() -> config.signingKey("!"));
        assertThatIllegalArgumentException().isThrownBy(() ->
                config.signingKey(Base64.getEncoder().encodeToString(new byte[31])));
    }
}
