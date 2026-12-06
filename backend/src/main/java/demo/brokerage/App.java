package demo.brokerage;

import jakarta.servlet.DispatcherType;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.core.*;
import org.springframework.security.oauth2.jwt.*;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.cors.*;

@SpringBootApplication
@EnableConfigurationProperties(App.Settings.class)
public class App {
    static final String VALIDATION = "brokerage-validation";
    static final String ACR = "order-validation";
    static final String OIDC = "/protocol/openid-connect";

    @ConfigurationProperties("broker")
    record Settings(String issuer, String internal, String redirect, String secret, long ttl) {}

    public static void main(String[] args) {
        SpringApplication.run(App.class, args);
    }

    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }

    static SimpleClientHttpRequestFactory timeouts() {
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(3));
        factory.setReadTimeout(Duration.ofSeconds(5));
        return factory;
    }

    @Bean
    RestClient oidcHttp() {
        return RestClient.builder().requestFactory(timeouts()).build();
    }

    static NimbusJwtDecoder decoder(Settings settings, String audience, Clock clock) {
        var decoder = NimbusJwtDecoder.withJwkSetUri(settings.internal() + OIDC + "/certs")
                .restOperations(new RestTemplate(timeouts())).build();
        var timestamps = new JwtTimestampValidator(Duration.ofSeconds(2));
        timestamps.setClock(clock);
        decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(timestamps,
                new JwtIssuerValidator(settings.issuer()),
                new JwtClaimValidator<List<String>>("aud", aud -> aud != null && aud.contains(audience)),
                new JwtClaimValidator<>("exp", exp -> exp != null)));
        return decoder;
    }

    @Bean
    SecurityFilterChain security(HttpSecurity http, Settings settings, Clock clock) throws Exception {
        var cors = new CorsConfiguration();
        cors.setAllowedOrigins(List.of("http://localhost:4200"));
        cors.setAllowedMethods(List.of("GET", "POST"));
        cors.setAllowedHeaders(List.of("Authorization", "Content-Type"));
        var source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/api/**", cors);
        return http.cors(config -> config.configurationSource(source))
                .csrf(csrf -> csrf.disable())
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth
                        .dispatcherTypeMatchers(DispatcherType.ERROR).permitAll()
                        .requestMatchers("/reauth/callback", "/actuator/health").permitAll()
                        .requestMatchers("/api/orders", "/api/orders/**").authenticated()
                        .anyRequest().denyAll())
                .oauth2ResourceServer(oauth -> oauth.jwt(jwt ->
                        jwt.decoder(decoder(settings, "brokerage-api", clock))))
                .build();
    }
}
