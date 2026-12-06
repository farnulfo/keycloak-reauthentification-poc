package demo.brokerage;

import java.time.Clock;
import java.time.Instant;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.web.client.RestClient;
import java.util.Map;

@Component
class Proof {
    private final RestClient http;
    private final App.Settings settings;
    private final JwtDecoder decoder;

    Proof(RestClient http, App.Settings settings, Clock clock) {
        this.http = http;
        this.settings = settings;
        this.decoder = App.decoder(settings, App.VALIDATION, clock);
    }

    Result exchange(String code, Orders.Attempt attempt, Instant receivedAt) {
        var form = new LinkedMultiValueMap<String, String>();
        form.add("grant_type", "authorization_code");
        form.add("code", code);
        form.add("redirect_uri", settings.redirect());
        form.add("code_verifier", attempt.verifier());
        var tokens = http.post().uri(settings.internal() + App.OIDC + "/token")
                .headers(headers -> headers.setBasicAuth(App.VALIDATION, settings.secret()))
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .body(form).retrieve().body(new ParameterizedTypeReference<Map<String, Object>>() {});
        if (tokens == null || !(tokens.get("id_token") instanceof String idToken)) {
            throw new IllegalArgumentException("Missing ID token");
        }
        return verify(decoder.decode(idToken), attempt, receivedAt);
    }

    static Result verify(Jwt token, Orders.Attempt attempt, Instant receivedAt) {
        var authTime = token.getClaims().get("auth_time");
        Instant authenticatedAt = authTime instanceof Number seconds
                ? Instant.ofEpochSecond(seconds.longValue()) : null;
        String acr = token.getClaimAsString("acr");
        boolean identityOk = attempt.subject().equals(token.getSubject());
        boolean nonceOk = attempt.nonce().equals(token.getClaimAsString("nonce"));
        boolean freshnessOk = authenticatedAt != null
                && !authenticatedAt.isBefore(attempt.createdAt().minusSeconds(1))
                && !authenticatedAt.isAfter(receivedAt.plusSeconds(2));
        var azp = token.getClaimAsString("azp");
        boolean authorizedPartyOk = azp == null ? token.getAudience().size() == 1 : App.VALIDATION.equals(azp);
        return new Result(authenticatedAt, acr, identityOk, nonceOk, freshnessOk,
                identityOk && nonceOk && freshnessOk && App.ACR.equals(acr) && authorizedPartyOk);
    }

    record Result(Instant authTime, String acr, boolean identityOk, boolean nonceOk,
                  boolean freshnessOk, boolean accepted) {}
}
