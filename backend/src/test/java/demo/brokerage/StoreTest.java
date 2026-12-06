package demo.brokerage;

import java.math.BigDecimal;
import java.time.*;
import java.util.UUID;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.server.ResponseStatusException;
import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:orders")
@AutoConfigureMockMvc
class StoreTest {
    @Autowired Store store;
    @Autowired JdbcTemplate db;
    @Autowired MockMvc mvc;

    @Test
    void requiresAccessTokenAndRejectsUnknownState() throws Exception {
        mvc.perform(get("/api/orders")).andExpect(status().isUnauthorized());
        mvc.perform(get("/reauth/callback").param("state", "x".repeat(43)))
                .andExpect(status().isOk()).andExpect(content().string(org.hamcrest.Matchers.containsString("Validation refusée.")));
    }

    @Test
    void onlyOneCallbackConsumesStateAndOnlyOneTransmissionOccurs() throws Exception {
        var id = create(Instant.now().plusSeconds(120));
        var executor = Executors.newFixedThreadPool(2);
        try {
            var start = new CountDownLatch(1);
            Callable<Store.Claim> callback = () -> {
                start.await();
                return store.claim(id.toString(), Instant.now());
            };
            var first = executor.submit(callback);
            var second = executor.submit(callback);
            start.countDown();
            assertThat(new Store.Claim[]{first.get(5, TimeUnit.SECONDS), second.get(5, TimeUnit.SECONDS)})
                    .filteredOn(result -> result.attempt() != null).hasSize(1);
            assertThat(store.finish(id, accepted())).isEqualTo(Orders.Status.SUBMITTED);
            assertThat(store.finish(id, accepted())).isEqualTo(Orders.Status.SUBMITTED);
            assertThat(store.cancel("alice", id).status()).isEqualTo(Orders.Status.SUBMITTED);
            assertThat(transmissions(id)).isEqualTo(1);
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void cancellationDuringTokenExchangeWinsAndOwnershipIsEnforced() {
        var id = create(Instant.now().plusSeconds(120));
        assertThatThrownBy(() -> store.owned("bob", id)).isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(() -> store.cancel("bob", id)).isInstanceOf(ResponseStatusException.class);
        assertThat(store.claim(id.toString(), Instant.now()).attempt()).isNotNull();
        assertThat(store.cancel("alice", id).status()).isEqualTo(Orders.Status.CANCELLED);
        assertThat(store.finish(id, accepted())).isEqualTo(Orders.Status.CANCELLED);
        assertThat(transmissions(id)).isZero();
    }

    @Test
    void expirationDuringExchangePreventsTransmission() {
        var now = Instant.now();
        var id = create(now.minusSeconds(1));
        assertThat(store.claim(id.toString(), now.minusSeconds(2)).attempt()).isNotNull();
        assertThat(store.finish(id, accepted())).isEqualTo(Orders.Status.EXPIRED);
        assertThat(transmissions(id)).isZero();
    }

    @Test
    void persistsRejectionDiagnosticsWithoutSubmitting() {
        var id = create(Instant.now().plusSeconds(120));
        assertThat(store.claim(id.toString(), Instant.now()).attempt()).isNotNull();
        var proof = new Proof.Result(Instant.now(), App.ACR, true, false, true, false);
        assertThat(store.finish(id, proof)).isEqualTo(Orders.Status.REJECTED);
        assertThat(store.owned("alice", id).nonceOk()).isFalse();
        assertThat(transmissions(id)).isZero();
    }

    private UUID create(Instant expiresAt) {
        var id = UUID.randomUUID();
        var attempt = new Orders.Attempt(id, "alice", expiresAt.minusSeconds(120), "nonce", "verifier");
        store.create(attempt, new Orders.Draft("CTO-001", "AIR", Orders.Side.BUY, 2, Orders.Type.MARKET, null),
                new BigDecimal("336.80"), id.toString(), expiresAt);
        return id;
    }

    private Proof.Result accepted() {
        return new Proof.Result(Instant.now(), App.ACR, true, true, true, true);
    }

    private Integer transmissions(UUID id) {
        return db.queryForObject("SELECT COUNT(*) FROM simulated_submissions WHERE order_id = ?", Integer.class, id);
    }
}
