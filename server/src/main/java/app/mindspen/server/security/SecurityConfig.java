package app.mindspen.server.security;

import java.security.SecureRandom;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Set;

import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;

import com.nimbusds.jose.jwk.source.ImmutableSecret;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.argon2.Argon2PasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.security.oauth2.server.resource.web.BearerTokenResolver;
import org.springframework.security.oauth2.server.resource.web.DefaultBearerTokenResolver;
import org.springframework.security.oauth2.server.resource.web.authentication.BearerTokenAuthenticationFilter;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;
import app.mindspen.server.sync.ws.WebSocketConfig;
import app.mindspen.server.config.MindsPenProperties;
import app.mindspen.server.error.ProblemWriter;

@Configuration
public class SecurityConfig {

    public static final String ISSUER = "mindspen";
    private static final Logger log = LoggerFactory.getLogger(SecurityConfig.class);

    /** Endpointy dostępne bez logowania. Nagłówek Authorization jest w nich ignorowany. */
    private static final Set<String> PUBLIC_POST = Set.of("/api/v1/auth/login", "/api/v1/auth/refresh", "/api/v1/auth/register",
            "/api/v1/auth/register/code", "/api/v1/auth/password-reset", "/api/v1/auth/password-reset/check",
            "/api/v1/auth/password-reset/request");

    @Bean
    SecretKey jwtKey(MindsPenProperties props) {
        byte[] bytes;
        if (props.jwtSecret() == null || props.jwtSecret().isBlank()) {
            bytes = new byte[32];
            new SecureRandom().nextBytes(bytes);
            log.warn("Brak JWT_SECRET — wygenerowano klucz tymczasowy. Po restarcie wszyscy będą musieli odświeżyć tokeny.");
        } else {
            bytes = Base64.getDecoder().decode(props.jwtSecret());
            if (bytes.length < 32) throw new IllegalStateException("JWT_SECRET musi mieć co najmniej 32 bajty (Base64)");
        }
        return new SecretKeySpec(bytes, "HmacSHA256");
    }

    @Bean
    JwtEncoder jwtEncoder(SecretKey key) {
        return new NimbusJwtEncoder(new ImmutableSecret<>(key));
    }

    @Bean
    JwtDecoder jwtDecoder(SecretKey key) {
        NimbusJwtDecoder decoder = NimbusJwtDecoder.withSecretKey(key).macAlgorithm(MacAlgorithm.HS256).build();
        decoder.setJwtValidator(JwtValidators.createDefaultWithIssuer(ISSUER));
        return decoder;
    }

    @Bean
    PasswordEncoder passwordEncoder() {
        return Argon2PasswordEncoder.defaultsForSpringSecurity_v5_8();
    }

    @Bean
    SecurityFilterChain api(HttpSecurity http, SessionActiveFilter sessionActiveFilter, ProblemWriter problems,
                            JwtDecoder decoder, MindsPenProperties props) throws Exception {
        AuthenticationEntryPoint entryPoint = (req, res, ex) -> {
            boolean expired = ex.getMessage() != null && ex.getMessage().toLowerCase().contains("expired");
            problems.write(res, HttpStatus.UNAUTHORIZED, expired ? "token_expired" : "unauthorized",
                    expired ? "Access token wygasł" : "Wymagane zalogowanie");
        };
        http
                .csrf(c -> c.disable()) // brak ciasteczek sesyjnych; ciasteczko refresh ma SameSite=Strict
                .cors(c -> c.configurationSource(corsSource(props)))
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(a -> a
                        .requestMatchers(HttpMethod.GET, "/api/v1/health").permitAll()
                        .requestMatchers(HttpMethod.POST, PUBLIC_POST.toArray(String[]::new)).permitAll()
                        .requestMatchers(HttpMethod.GET, "/api/v1/invites/check/*").permitAll()
                        // WebSocket uwierzytelnia się pierwszą wiadomością (token nie trafia do URL)
                        .requestMatchers(HttpMethod.GET, WebSocketConfig.PATH).permitAll()
                        .requestMatchers("/error").permitAll()
                        .anyRequest().authenticated())
                .oauth2ResourceServer(o -> o
                        .jwt(j -> j.decoder(decoder))
                        .bearerTokenResolver(bearerTokenResolver())
                        .authenticationEntryPoint(entryPoint))
                .exceptionHandling(e -> e
                        .authenticationEntryPoint(entryPoint)
                        .accessDeniedHandler((req, res, ex) ->
                                problems.write(res, HttpStatus.FORBIDDEN, "forbidden", "Brak uprawnień")))
                .addFilterAfter(sessionActiveFilter, BearerTokenAuthenticationFilter.class);
        return http.build();
    }

    /** Filtr działa tylko w łańcuchu Spring Security — nie rejestrujemy go drugi raz jako zwykłego filtra. */
    @Bean
    FilterRegistrationBean<SessionActiveFilter> sessionActiveFilterRegistration(SessionActiveFilter filter) {
        FilterRegistrationBean<SessionActiveFilter> registration = new FilterRegistrationBean<>(filter);
        registration.setEnabled(false);
        return registration;
    }

    /** CORS dla klientów spoza adresu aplikacji (np. Tauri). Tokeny idą w nagłówku, więc bez ciasteczek. */
    private static CorsConfigurationSource corsSource(MindsPenProperties props) {
        CorsConfiguration cors = new CorsConfiguration();
        cors.setAllowedOrigins(props.allowedOrigins());
        cors.setAllowedMethods(List.of("GET", "HEAD", "POST", "PUT", "PATCH", "DELETE"));
        cors.setAllowedHeaders(List.of("Authorization", "Content-Type"));
        cors.setExposedHeaders(List.of("Retry-After"));
        cors.setMaxAge(Duration.ofHours(1));
        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/api/**", cors);
        return source;
    }

    private static BearerTokenResolver bearerTokenResolver() {
        DefaultBearerTokenResolver delegate = new DefaultBearerTokenResolver();
        return request -> {
            String path = request.getRequestURI().substring(request.getContextPath().length());
            boolean isPublic = (HttpMethod.POST.matches(request.getMethod()) && PUBLIC_POST.contains(path))
                    || path.equals("/api/v1/health")
                    || path.startsWith("/api/v1/invites/check/")
                    || path.equals(WebSocketConfig.PATH);
            return isPublic ? null : delegate.resolve(request);
        };
    }
}
