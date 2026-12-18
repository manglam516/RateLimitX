package com.ratelimitx;

import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.*;

import com.ratelimitx.ratelimit.RateLimitPolicy;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.authentication.BadCredentialsException;
import tools.jackson.databind.JsonNode;

import static org.assertj.core.api.Assertions.*;

class KeysAndPlansTests extends ManagementTest {
    private void rejected(String credential) {
        assertThatThrownBy(() -> authentication.authenticate(credential))
                .isInstanceOf(BadCredentialsException.class).hasMessage("Invalid API key");
    }

    @Test
    void creationIsTheOnlyDisclosureAndMetadataIsOwnerScoped() throws Exception {
        String token = user();
        var created = create(token);
        long id = created.get("id").asLong();
        String key = raw(created);
        String hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(key.getBytes(StandardCharsets.UTF_8)));
        assertThat(key.matches("rlx_[A-Za-z0-9_-]{43}")).isTrue();
        assertThat(created.get("keyPrefix").asString().equals(key.substring(0, 12))).isTrue();
        String row = jdbc.queryForObject("SELECT row_to_json(k)::text FROM api_keys k WHERE id=?", String.class, id);
        assertThat(row.contains(key)).isFalse();
        assertThat(json.readTree(row).get("key_hash").asString().equals(hash)).isTrue();
        assertThat(created.toString().contains(hash)).isFalse();
        var identity = authentication.authenticate(key);
        assertThat(identity.apiKeyId()).isEqualTo(id);
        assertThat(identity.toString().contains(key) || identity.toString().contains(hash)).isFalse();
        assertThat(identity.policy().userId()).isEqualTo(call("GET", "/api/v1/users/me", token, null, 200)
                .get("id").asLong());
        var metadata = call("GET", KEYS + "/" + id, token, null, 200);
        assertThat(metadata.get("name").asString()).isEqualTo("Build agent");
        assertThat(metadata.get("status").asString()).isEqualTo("ACTIVE");
        assertThat(metadata.get("revokedAt").isNull()).isTrue();
        assertThat(metadata.has("apiKey") || metadata.toString().contains(hash)).isFalse();
        var second = create(token);
        assertThat(raw(second).equals(key)).isFalse();
        var page = call("GET", KEYS + "?size=1&page=1", token, null, 200);
        assertThat(page.get("totalElements").asInt()).isEqualTo(2);
        assertThat(page.get("keys").get(0).get("id")).isEqualTo(second.get("id"));
        assertThat(call("GET", KEYS, token, null, 200).get("keys").get(0)).isEqualTo(metadata);
    }

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void failedInsertNeverDisclosesCredentialOrDigest(CapturedOutput logs) throws Exception {
        String token = user();
        jdbc.execute("ALTER TABLE api_keys ADD CONSTRAINT test_reject_insert CHECK (name <> 'reject-insert')");
        try {
            var error = call("POST", KEYS, token, Map.of("name", "reject-insert"), 500);
            assertThat(error.get("detail").asString()).isEqualTo("Internal Server Error");
            assertThat(error.has("apiKey") || error.has("trace")).isFalse();
            assertThat(call("GET", KEYS, token, null, 200).get("totalElements").asLong()).isZero();
            assertThat(logs.getAll().contains("Failing row contains")).isFalse();
            assertThat(logs.getAll().matches("(?s).*(rlx_[A-Za-z0-9_-]{43}|[a-f0-9]{64}).*")).isFalse();
        } finally {
            jdbc.execute("ALTER TABLE api_keys DROP CONSTRAINT test_reject_insert");
        }
    }

    @Test
    void retriesOneDigestConflictButStopsAfterThree() throws Exception {
        String token = user();
        var first = create(token);
        // Only in the disposable PostgreSQL fixture. The sequence counts attempts even on rollback.
        jdbc.execute("CREATE SEQUENCE test_attempts");
        try {
            jdbc.execute("""
                    CREATE FUNCTION test_collision() RETURNS trigger LANGUAGE plpgsql AS $$
                    DECLARE attempt BIGINT := nextval('test_attempts');
                    BEGIN
                        IF NEW.name = 'always-conflict' OR attempt = 1 THEN
                            SELECT key_hash INTO NEW.key_hash FROM api_keys
                            WHERE user_id = NEW.user_id ORDER BY id LIMIT 1;
                        END IF;
                        RETURN NEW;
                    END $$
                    """);
            jdbc.execute("""
                    CREATE TRIGGER test_digest BEFORE INSERT ON api_keys
                    FOR EACH ROW WHEN (NEW.name IN ('retry-once', 'always-conflict'))
                    EXECUTE FUNCTION test_collision()
                    """);
            var second = call("POST", KEYS, token, Map.of("name", "retry-once"), 201);
            String attempts = "SELECT last_value FROM test_attempts";
            assertThat(jdbc.queryForObject(attempts, Long.class)).isEqualTo(2);
            assertThat(authentication.authenticate(raw(second)).apiKeyId()).isEqualTo(second.get("id").asLong());
            var error = call("POST", KEYS, token, Map.of("name", "always-conflict"), 500);
            assertThat(error.has("apiKey")).isFalse();
            assertThat(jdbc.queryForObject(attempts, Long.class)).isEqualTo(5);
            assertThat(call("GET", KEYS, token, null, 200).get("totalElements").asInt()).isEqualTo(2);
            assertThat(authentication.authenticate(raw(first)).apiKeyId()).isEqualTo(first.get("id").asLong());
        } finally {
            jdbc.execute("DROP TRIGGER IF EXISTS test_digest ON api_keys");
            jdbc.execute("DROP FUNCTION IF EXISTS test_collision()");
            jdbc.execute("DROP SEQUENCE test_attempts");
        }
    }

    @Test
    void lookupAndListingUseBoundedQueries(@Autowired jakarta.persistence.EntityManagerFactory factory)
            throws Exception {
        String token = user();
        String rawKey = raw(create(token));
        create(token);
        var stats = factory.unwrap(org.hibernate.SessionFactory.class).getStatistics();
        boolean enabled = stats.isStatisticsEnabled();
        try {
            stats.setStatisticsEnabled(true);
            stats.clear();
            authentication.authenticate(rawKey);
            assertThat(stats.getPrepareStatementCount()).isOne();
            stats.clear();
            call("GET", KEYS + "?size=2", token, null, 200);
            assertThat(stats.getPrepareStatementCount()).isBetween(1L, 2L);
        } finally {
            stats.setStatisticsEnabled(enabled);
        }
    }

    @Test
    void databaseEnforcesHashUniquenessAndFormat() throws Exception {
        var created = create(user());
        long id = created.get("id").asLong();
        assertThatThrownBy(() -> jdbc.update("""
                INSERT INTO api_keys(user_id, name, key_hash, key_prefix)
                SELECT user_id, name, key_hash, key_prefix FROM api_keys WHERE id=?
                """, id)).isInstanceOf(org.springframework.dao.DuplicateKeyException.class);
        assertThatThrownBy(() -> jdbc.update("UPDATE api_keys SET key_hash = 'BAD' WHERE id=?", id))
                .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
        assertThat(authentication.authenticate(raw(created)).apiKeyId()).isEqualTo(id);
    }

    @Test
    void invalidNamesOwnerOverridesAndBadPagesAreRejected() throws Exception {
        String token = user();
        for (var name : List.of(" ", "x".repeat(101), "a\nb")) {
            call("POST", KEYS, token, Map.of("name", name), 400);
        }
        call("POST", KEYS, token, Map.of(), 400);
        call("POST", KEYS, token, Map.of("name", 123), 400);
        for (String field : List.of("id", "userId", "owner", "revokedAt", "keyHash", "keyPrefix", "apiKey")) {
            call("POST", KEYS, token, Map.of("name", "CI", field, 1), 400);
        }
        call("POST", KEYS, token, Map.of("name", "copy rlx_" + "A".repeat(43)), 400);
        call("POST", KEYS, token, Map.of("name", "f".repeat(64)), 400);
        call("GET", KEYS + "?size=100", token, null, 200);
        for (String query : List.of("size=0", "size=101", "page=-1", "page=2147483647")) {
            call("GET", KEYS + "?" + query, token, null, 400);
        }
        assertThat(call("GET", KEYS, token, null, 200).get("totalElements").asLong()).isZero();
    }

    @Test
    void anotherUserOrAnAdminCannotReadOrRevokeAnOwnersKey() throws Exception {
        String owner = user();
        var created = create(owner);
        String path = KEYS + "/" + created.get("id").asLong();
        String peer = user();
        var own = create(peer);
        var visible = call("GET", KEYS, peer, null, 200);
        assertThat(visible.get("totalElements").asLong()).isOne();
        assertThat(visible.get("keys").get(0).get("id")).isEqualTo(own.get("id"));
        for (String other : List.of(peer, login(ADMIN_EMAIL))) {
            var absent = call("GET", KEYS + "/99999999", other, null, 404);
            var foreign = call("GET", path, other, null, 404);
            assertThat(foreign.get("detail")).isEqualTo(absent.get("detail"));
            call("DELETE", path, other, null, 404);
            call("DELETE", KEYS + "/99999999", other, null, 404);
            assertThat(call("GET", KEYS, other, null, 200).get("keys").size())
                    .isEqualTo(other.equals(peer) ? 1 : 0);
        }
        assertThat(authentication.authenticate(raw(created))).isNotNull();
    }

    @Test
    void concurrentRevocationKeepsOneTimestampAndBlocksAuthentication() throws Exception {
        String token = user();
        var created = create(token);
        String path = KEYS + "/" + created.get("id").asLong();
        concurrent(() -> call("DELETE", path, token, null, 204),
                () -> call("DELETE", path, token, null, 204));
        var revoked = call("GET", path, token, null, 200);
        assertThat(revoked.get("status").asString()).isEqualTo("REVOKED");
        assertThat(revoked.get("revokedAt").isString()).isTrue();
        call("DELETE", path, token, null, 204);
        assertThat(call("GET", path, token, null, 200)).isEqualTo(revoked);
        assertThat(call("GET", KEYS, token, null, 200).get("keys").get(0)).isEqualTo(revoked);
        rejected(raw(created));
    }

    @Test
    void malformedAndUnknownKeysHaveTheSameFailure() {
        rejected(null);
        for (String bad : List.of("", "rlx_", "x".repeat(10000), "rlx_" + "!".repeat(43),
                "rlx_" + "A".repeat(43), "rlx_" + "A".repeat(42) + "B")) {
            rejected(bad);
        }
    }

    @Test
    void managementRequiresJwtAndAdministrativeWritesRequireAdmin() throws Exception {
        call("GET", PLANS, null, null, 401);
        call("GET", KEYS, null, null, 401);
        call("GET", KEYS + "/1", null, null, 401);
        call("POST", KEYS, null, Map.of("name", "CI"), 401);
        call("DELETE", KEYS + "/1", null, null, 401);
        String user = user();
        for (var path : List.of(POLICY + "1", "/api/v1/admin/users/1/plan")) {
            call("PATCH", path, null, Map.of(), 401);
            call("PATCH", path, user, Map.of(), 403);
        }
        call("POST", KEYS, "invalid.token.format", Map.of("name", "denied"), 401);
        call("GET", KEYS, raw(create(user)), null, 401);
        call("POST", KEYS + "/validate", user, Map.of(), 403);
        call("GET", "/gateway/products/1", user, null, 404);
    }

    @Test
    void invalidChangesNeverModifyPolicy() throws Exception {
        String admin = login(ADMIN_EMAIL);
        String path = POLICY + planId("FREE");
        var before = call("GET", PLANS, admin, null, 200);
        call("PATCH", path, admin, Map.of("refillRate", 2, "burstCapacity", 0), 400);
        call("PATCH", path, admin, Map.of("id", 9, "burstCapacity", 8), 400);
        assertThat(before.size()).isEqualTo(3);
        assertThat(before.get(0).get("name").asString()).isEqualTo("FREE");
        assertThat(before.get(0).get("refillRate").asInt()).isOne();
        assertThat(before.get(0).get("burstCapacity").asInt()).isEqualTo(10);
        call("PATCH", path, admin, Map.of(), 400);
        call("PATCH", path, admin, Map.of("name", "VIP"), 400);
        call("PATCH", path, admin, Collections.singletonMap("refillRate", null), 400);
        for (Object invalid : List.of(0, -1, 1.5, "5", true, 1_000_001, Long.MAX_VALUE)) {
            call("PATCH", path, admin, Map.of("refillRate", invalid), 400);
            call("PATCH", path, admin, Map.of("burstCapacity", invalid), 400);
        }
        call("PATCH", POLICY + "99999999", admin, Map.of("refillRate", 5), 404);
        assertThat(call("GET", PLANS, admin, null, 200)).isEqualTo(before);
    }

    @Test
    void simultaneousPartialUpdatesRetainBothChanges() throws Exception {
        String admin = login(ADMIN_EMAIL);
        String path = POLICY + planId("ENTERPRISE");
        var original = call("GET", PLANS, admin, null, 200).get(2);
        String timestamp = "SELECT updated_at::text FROM plans WHERE name='ENTERPRISE'";
        String before = jdbc.queryForObject(timestamp, String.class);
        var updated = call("PATCH", path, admin, Map.of("refillRate", 150, "burstCapacity", 250), 200);
        assertThat(updated.get("id")).isEqualTo(original.get("id"));
        assertThat(updated.get("name")).isEqualTo(original.get("name"));
        assertThat(updated.get("refillRate").asInt()).isEqualTo(150);
        assertThat(updated.get("burstCapacity").asInt()).isEqualTo(250);
        assertThat(jdbc.queryForObject(timestamp, String.class)).isNotEqualTo(before);
        var partial = call("PATCH", path, admin, Map.of("burstCapacity", 350), 200);
        assertThat(partial.get("refillRate").asInt()).isEqualTo(150);
        assertThat(partial.get("burstCapacity").asInt()).isEqualTo(350);
        concurrent(() -> call("PATCH", path, admin, Map.of("refillRate", 401), 200),
                () -> call("PATCH", path, admin, Map.of("burstCapacity", 1_000_000), 200));
        var result = call("GET", PLANS, admin, null, 200).get(2);
        assertThat(result.get("refillRate").asInt()).isEqualTo(401);
        assertThat(result.get("burstCapacity").asInt()).isEqualTo(1_000_000);
    }

    @Test
    void policyIsSharedPerUserAndTracksAssignmentsAndPlanEdits() throws Exception {
        String first = user();
        String second = user();
        String admin = login(ADMIN_EMAIL);
        String key = raw(create(first));
        String sibling = raw(create(first));
        String other = raw(create(second));
        var original = authentication.authenticate(key).policy();
        assertThat(authentication.authenticate(sibling).policy()).isEqualTo(original);
        var peer = authentication.authenticate(other).policy();
        assertThat(peer.userId()).isNotEqualTo(original.userId());
        assertThat(peer).isEqualTo(new RateLimitPolicy(peer.userId(), original.planId(),
                original.refillRate(), original.burstCapacity()));
        assertThat(original.planId()).isEqualTo(planId("FREE"));
        String path = "/api/v1/admin/users/" + original.userId() + "/plan";
        long pro = planId("PRO");
        var change = Map.of("planId", pro);
        call("PATCH", path, first, change, 403);
        call("PATCH", path, second, change, 403);
        call("PATCH", path, admin, Map.of("planId", 0), 400);
        call("PATCH", path, admin, Map.of("planId", 1.5), 400);
        call("PATCH", path, admin, Map.of("planId", "2"), 400);
        call("PATCH", path, admin, Map.of("planId", 99999999), 404);
        call("PATCH", "/api/v1/admin/users/99999999/plan", admin, change, 404);
        String timestamp = "SELECT updated_at::text FROM users WHERE id=?";
        String before = jdbc.queryForObject(timestamp, String.class, original.userId());
        var updated = call("PATCH", path, admin, change, 200);
        String after = jdbc.queryForObject(timestamp, String.class, original.userId());
        assertThat(after).isNotEqualTo(before);
        assertThat(updated.get("role").asString()).isEqualTo("USER");
        assertThat(updated.get("plan").asString()).isEqualTo("PRO");
        assertThat(call("PATCH", path, admin, change, 200)).isEqualTo(updated);
        assertThat(jdbc.queryForObject(timestamp, String.class, original.userId())).isEqualTo(after);
        assertThat(call("GET", "/api/v1/users/me", first, null, 200)).isEqualTo(updated);
        var assigned = new RateLimitPolicy(original.userId(), pro, 10, 50, 1, 0);
        assertThat(authentication.authenticate(key).policy()).isEqualTo(assigned);
        assertThat(authentication.authenticate(sibling).policy()).isEqualTo(assigned);
        var edited = call("PATCH", POLICY + pro, admin, Map.of("refillRate", 30), 200);
        assertThat(edited.get("burstCapacity").asInt()).isEqualTo(50);
        var current = new RateLimitPolicy(original.userId(), pro, 30, 50, 1, 1);
        assertThat(authentication.authenticate(key).policy()).isEqualTo(current);
        assertThat(authentication.authenticate(sibling).policy()).isEqualTo(current);
        for (String plan : List.of("ENTERPRISE", "FREE")) {
            long id = planId(plan);
            var profile = call("PATCH", path, admin, Map.of("planId", id), 200);
            assertThat(profile.get("role").asString()).isEqualTo("USER");
            assertThat(profile.get("plan").asString()).isEqualTo(plan);
            assertThat(authentication.authenticate(key).policy().userId()).isEqualTo(original.userId());
            assertThat(authentication.authenticate(sibling).policy().planId()).isEqualTo(id);
        }
        assertThat(authentication.authenticate(key).policy()).isEqualTo(
                new RateLimitPolicy(original.userId(), original.planId(), 1, 10, 3, 0));
        assertThat(authentication.authenticate(other).policy()).isEqualTo(peer);
    }

    private void concurrent(Callable<JsonNode> a, Callable<JsonNode> b) throws Exception {
        var barrier = new CyclicBarrier(2);
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var first = pool.submit(() -> { barrier.await(10, TimeUnit.SECONDS); return a.call(); });
            var second = pool.submit(() -> { barrier.await(10, TimeUnit.SECONDS); return b.call(); });
            first.get(30, TimeUnit.SECONDS);
            second.get(30, TimeUnit.SECONDS);
        }
    }
}
