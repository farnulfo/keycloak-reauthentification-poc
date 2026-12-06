package demo.brokerage;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.time.*;
import java.util.*;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.util.UriComponentsBuilder;

@RestController
class Orders {
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Map<String, BigDecimal> PRICES = Map.of(
            "AIR", new BigDecimal("168.40"), "TTE", new BigDecimal("57.20"),
            "MC", new BigDecimal("512.80"), "ACA", new BigDecimal("16.30"));
    private final Store store;
    private final App.Settings settings;
    private final Proof proof;
    private final Clock clock;

    Orders(Store store, App.Settings settings, Proof proof, Clock clock) {
        this.store = store;
        this.settings = settings;
        this.proof = proof;
        this.clock = clock;
    }

    enum Status { PENDING_AUTHENTICATION, AUTHENTICATED, SUBMITTING, SUBMITTED, REJECTED, CANCELLED, EXPIRED }
    enum Side { BUY }
    enum Type { MARKET, LIMIT }

    record Draft(@NotBlank String account, @NotBlank String symbol, @NotNull Side side,
                 @Min(1) @Max(100000) int quantity, @NotNull Type type,
                 @DecimalMin("0.01") @Digits(integer = 10, fraction = 2) BigDecimal limitPrice) {}
    record Prepared(UUID orderId, String authorizationUrl) {}
    record Attempt(UUID id, String subject, Instant createdAt, String nonce, String verifier) {}
    record View(UUID orderId, Draft order, BigDecimal estimate, Status status, Instant createdAt,
                Instant expiresAt, Instant callbackAt, Instant authTime, String acr, Boolean identityOk,
                Boolean nonceOk, Boolean freshnessOk, Instant submittedAt) {}

    @PostMapping("/api/orders/prepare")
    @ResponseStatus(HttpStatus.CREATED)
    Prepared prepare(@AuthenticationPrincipal Jwt jwt, @Valid @RequestBody Draft order)
            throws NoSuchAlgorithmException {
        var quote = PRICES.get(order.symbol());
        if (!Set.of("CTO-001", "CTO-002").contains(order.account()) || quote == null
                || (order.type() == Type.LIMIT) != (order.limitPrice() != null)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        }

        UUID id = UUID.randomUUID();
        String state = secret();
        String verifier = secret();
        String nonce = secret();
        String challenge = Base64.getUrlEncoder().withoutPadding().encodeToString(
                MessageDigest.getInstance("SHA-256").digest(verifier.getBytes(StandardCharsets.US_ASCII)));
        Instant now = clock.instant();
        BigDecimal price = order.type() == Type.LIMIT ? order.limitPrice() : quote;
        store.create(new Attempt(id, jwt.getSubject(), now, nonce, verifier), order,
                price.multiply(BigDecimal.valueOf(order.quantity())), state, now.plusSeconds(settings.ttl()));
        var authorization = UriComponentsBuilder.fromUriString(settings.issuer() + App.OIDC + "/auth")
                .queryParam("client_id", App.VALIDATION).queryParam("response_type", "code")
                .queryParam("scope", "openid").queryParam("prompt", "login").queryParam("max_age", "0")
                .queryParam("acr_values", App.ACR).queryParam("state", state).queryParam("nonce", nonce)
                .queryParam("code_challenge", challenge).queryParam("code_challenge_method", "S256")
                .queryParam("redirect_uri", settings.redirect());
        String username = jwt.getClaimAsString("preferred_username");
        Map<String, String> variables = Map.of();
        if (username != null && !username.isBlank()) {
            authorization.queryParam("login_hint", "{username}");
            variables = Map.of("username", username);
        }
        String url = authorization.encode().buildAndExpand(variables).toUriString();
        return new Prepared(id, url);
    }

    @GetMapping("/api/orders")
    List<View> list(@AuthenticationPrincipal Jwt jwt) {
        return store.list(jwt.getSubject());
    }

    @GetMapping("/api/orders/{id}/status")
    View status(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id) {
        return store.owned(jwt.getSubject(), id);
    }

    @PostMapping("/api/orders/{id}/cancel")
    View cancel(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id) {
        return store.cancel(jwt.getSubject(), id);
    }

    @GetMapping(value = "/reauth/callback", produces = MediaType.TEXT_HTML_VALUE)
    ResponseEntity<String> callback(@RequestParam(required = false) String state,
                                    @RequestParam(required = false) String code,
                                    @RequestParam(required = false) String error) {
        String message = "Validation refusée.";
        if (state != null && state.matches("[A-Za-z0-9_-]{43}")) {
            Instant received = clock.instant();
            var claim = store.claim(state, received);
            if (claim.status() == Status.EXPIRED) {
                message = "Validation expirée.";
            }
            if (claim.attempt() != null) {
                Proof.Result result = null;
                if (error == null && code != null && !code.isBlank()) {
                    try {
                        result = proof.exchange(code, claim.attempt(), received);
                    } catch (RuntimeException ignored) {
                        // OAuth and JWT exceptions can contain sensitive response data.
                    }
                }
                var status = store.finish(claim.attempt().id(), result);
                if (status == Status.SUBMITTED) message = "Validation réussie.";
                if (status == Status.EXPIRED) message = "Validation expirée.";
            }
        }
        String scriptNonce = secret();
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .header("Content-Security-Policy", "default-src 'none'; script-src 'nonce-" + scriptNonce + "'")
                .header("Referrer-Policy", "no-referrer")
                .body("""
                        <!doctype html><html lang="fr"><meta charset="utf-8">
                        <title>Validation de l’ordre</title><h1>%s</h1>
                        <p>Vous pouvez fermer cette fenêtre.</p>
                        <script nonce="%s">history.replaceState(null, '', location.pathname); window.close();</script>
                        </html>
                        """.formatted(message, scriptNonce));
    }

    private static String secret() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }
}

@Service
class Store {
    private final JdbcTemplate db;
    private final Clock clock;
    private final SimulatedBroker broker;

    Store(JdbcTemplate db, Clock clock, SimulatedBroker broker) {
        this.db = db;
        this.clock = clock;
        this.broker = broker;
    }

    void create(Orders.Attempt attempt, Orders.Draft order, BigDecimal estimate, String state, Instant expires) {
        db.update("""
                INSERT INTO orders (id, subject, account, symbol, side, quantity, order_type, limit_price,
                    estimate, status, created_at, expires_at, state, nonce, verifier)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, 'PENDING_AUTHENTICATION', ?, ?, ?, ?, ?)
                """, attempt.id(), attempt.subject(), order.account(), order.symbol(), order.side().name(),
                order.quantity(), order.type().name(), order.limitPrice(), estimate, utc(attempt.createdAt()),
                utc(expires), state, attempt.nonce(), attempt.verifier());
    }

    record Claim(Orders.Attempt attempt, Orders.Status status) {}

    @Transactional
    public Claim claim(String state, Instant receivedAt) {
        var candidates = db.query("""
                SELECT id, subject, created_at, nonce, verifier, status, expires_at
                FROM orders WHERE state = ? FOR UPDATE
                """, (row, index) -> {
            var id = row.getObject("id", UUID.class);
            var status = Orders.Status.valueOf(row.getString("status"));
            if (status != Orders.Status.PENDING_AUTHENTICATION) return new Claim(null, status);
            if (!receivedAt.isBefore(instant(row, "expires_at"))) return new Claim(
                    new Orders.Attempt(id, null, null, null, null), Orders.Status.EXPIRED);
            return new Claim(new Orders.Attempt(id, row.getString("subject"), instant(row, "created_at"),
                    row.getString("nonce"), row.getString("verifier")), status);
        }, state);
        if (candidates.isEmpty()) return new Claim(null, Orders.Status.REJECTED);
        var claim = candidates.get(0);
        if (claim.attempt() == null) return claim;
        db.update("""
                UPDATE orders SET state = NULL, nonce = NULL, verifier = NULL, callback_at = ?, status = ?
                WHERE id = ?
                """, utc(receivedAt), claim.status().name(), claim.attempt().id());
        return claim.status() == Orders.Status.EXPIRED ? new Claim(null, claim.status()) : claim;
    }

    @Transactional
    public Orders.Status finish(UUID id, Proof.Result proof) {
        var order = db.queryForObject("SELECT * FROM orders WHERE id = ? FOR UPDATE", Store::view, id);
        if (order.status() != Orders.Status.PENDING_AUTHENTICATION) return order.status();
        Instant now = clock.instant();
        Orders.Status status = !now.isBefore(order.expiresAt()) ? Orders.Status.EXPIRED
                : proof != null && proof.accepted() ? Orders.Status.AUTHENTICATED : Orders.Status.REJECTED;
        db.update("""
                UPDATE orders SET status = ?, auth_time = ?, acr = ?, identity_ok = ?, nonce_ok = ?, freshness_ok = ?
                WHERE id = ?
                """, status.name(), proof == null ? null : utc(proof.authTime()),
                proof == null ? null : proof.acr(), proof == null ? null : proof.identityOk(),
                proof == null ? null : proof.nonceOk(), proof == null ? null : proof.freshnessOk(), id);
        if (status != Orders.Status.AUTHENTICATED) return status;
        db.update("UPDATE orders SET status = 'SUBMITTING' WHERE id = ?", id);
        broker.submit(order, now);
        db.update("UPDATE orders SET status = 'SUBMITTED', submitted_at = ? WHERE id = ?", utc(now), id);
        return Orders.Status.SUBMITTED;
    }

    List<Orders.View> list(String subject) {
        expire(subject);
        return db.query("SELECT * FROM orders WHERE subject = ? ORDER BY created_at DESC", Store::view, subject);
    }

    Orders.View owned(String subject, UUID id) {
        expire(subject);
        return db.query("SELECT * FROM orders WHERE subject = ? AND id = ?", Store::view, subject, id)
                .stream().findFirst().orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }

    @Transactional
    public Orders.View cancel(String subject, UUID id) {
        db.update("""
                UPDATE orders SET status = 'CANCELLED', state = NULL, nonce = NULL, verifier = NULL
                WHERE subject = ? AND id = ? AND status = 'PENDING_AUTHENTICATION' AND expires_at > ?
                """, subject, id, utc(clock.instant()));
        return owned(subject, id);
    }

    private void expire(String subject) {
        db.update("""
                UPDATE orders SET status = 'EXPIRED', nonce = NULL, verifier = NULL
                WHERE subject = ? AND status = 'PENDING_AUTHENTICATION' AND expires_at <= ?
                """, subject, utc(clock.instant()));
    }

    private static Orders.View view(java.sql.ResultSet row, int index) throws java.sql.SQLException {
        var draft = new Orders.Draft(row.getString("account"), row.getString("symbol"),
                Orders.Side.valueOf(row.getString("side")), row.getInt("quantity"),
                Orders.Type.valueOf(row.getString("order_type")), row.getBigDecimal("limit_price"));
        return new Orders.View(row.getObject("id", UUID.class), draft, row.getBigDecimal("estimate"),
                Orders.Status.valueOf(row.getString("status")), instant(row, "created_at"),
                instant(row, "expires_at"), instant(row, "callback_at"), instant(row, "auth_time"),
                row.getString("acr"), row.getObject("identity_ok", Boolean.class),
                row.getObject("nonce_ok", Boolean.class), row.getObject("freshness_ok", Boolean.class),
                instant(row, "submitted_at"));
    }

    private static Instant instant(java.sql.ResultSet row, String name) throws java.sql.SQLException {
        var value = row.getObject(name, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }

    private static OffsetDateTime utc(Instant time) {
        return time == null ? null : time.atOffset(ZoneOffset.UTC);
    }
}

@Service
class SimulatedBroker {
    private final JdbcTemplate db;

    SimulatedBroker(JdbcTemplate db) {
        this.db = db;
    }

    void submit(Orders.View order, Instant time) {
        db.update("INSERT INTO simulated_submissions (order_id, submitted_at) VALUES (?, ?)",
                order.orderId(), time.atOffset(ZoneOffset.UTC));
    }
}
