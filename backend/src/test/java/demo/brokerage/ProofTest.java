package demo.brokerage;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.Jwt;
import static org.assertj.core.api.Assertions.assertThat;

class ProofTest {
    private static final Instant CREATED = Instant.parse("2026-01-01T10:00:00.800Z");
    private static final Instant RECEIVED = CREATED.plusSeconds(5);
    private final Orders.Attempt attempt = new Orders.Attempt(UUID.randomUUID(), "alice", CREATED, "nonce", "verifier");

    @Test
    void acceptsFreshProofWithSecondPrecision() {
        assertThat(check("alice", "nonce", CREATED, App.ACR).accepted()).isTrue();
    }

    @Test
    void rejectsWrongNonce() {
        var proof = check("alice", "other-nonce", CREATED, App.ACR);
        assertThat(proof.nonceOk()).isFalse();
        assertThat(proof.accepted()).isFalse();
    }

    @Test
    void rejectsOldAndFutureAuthentication() {
        var old = check("alice", "nonce", CREATED.minusSeconds(2), App.ACR);
        assertThat(old.freshnessOk()).isFalse();
        assertThat(old.accepted()).isFalse();
        var future = check("alice", "nonce", RECEIVED.plusSeconds(4), App.ACR);
        assertThat(future.freshnessOk()).isFalse();
        assertThat(future.accepted()).isFalse();
    }

    @Test
    void rejectsInsufficientAcr() {
        assertThat(check("alice", "nonce", CREATED, "1").accepted()).isFalse();
    }

    @Test
    void rejectsDifferentSubject() {
        assertThat(check("bob", "nonce", CREATED, App.ACR).identityOk()).isFalse();
        assertThat(check("bob", "nonce", CREATED, App.ACR).accepted()).isFalse();
    }

    private Proof.Result check(String subject, String nonce, Instant time, String acr) {
        var token = Jwt.withTokenValue("fixture").header("alg", "RS256").subject(subject)
                .audience(List.of(App.VALIDATION)).claim("nonce", nonce)
                .claim("auth_time", time.getEpochSecond()).claim("acr", acr).build();
        return Proof.verify(token, attempt, RECEIVED);
    }
}
