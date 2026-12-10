package app.mindspen.server.security;

import java.io.IOException;
import java.time.Clock;
import java.util.UUID;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import app.mindspen.server.auth.SessionRepository;
import app.mindspen.server.error.ProblemWriter;

/** Odrzuca access tokeny zakończonych sesji (zdalne wylogowanie działa od razu, nie po 15 minutach). */
@Component
public class SessionActiveFilter extends OncePerRequestFilter {

    private final SessionRepository sessions;
    private final ProblemWriter problems;
    private final Clock clock;

    public SessionActiveFilter(SessionRepository sessions, ProblemWriter problems, Clock clock) {
        this.sessions = sessions;
        this.problems = problems;
        this.clock = clock;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth instanceof JwtAuthenticationToken jwt) {
            String sid = jwt.getToken().getClaimAsString("sid");
            if (sid == null || !sessions.isActive(UUID.fromString(sid), clock.instant())) {
                SecurityContextHolder.clearContext();
                problems.write(response, HttpStatus.UNAUTHORIZED, "session_revoked", "Sesja została zakończona");
                return;
            }
        }
        chain.doFilter(request, response);
    }
}
