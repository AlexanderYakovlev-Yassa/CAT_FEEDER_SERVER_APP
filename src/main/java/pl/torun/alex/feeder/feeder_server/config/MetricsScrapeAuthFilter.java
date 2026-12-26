package pl.torun.alex.feeder.feeder_server.config;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.lang.NonNull;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;

@Component
public class MetricsScrapeAuthFilter extends OncePerRequestFilter {

    private static final String METRICS_PATH = "/actuator/prometheus";
    private static final String BEARER_PREFIX = "Bearer ";

    private final byte[] expectedTokenBytes;

    public MetricsScrapeAuthFilter(@Value("${metrics.scrape-token:}") String scrapeToken) {
        String trimmed = scrapeToken == null ? "" : scrapeToken.trim();
        this.expectedTokenBytes = trimmed.isEmpty() ? null : trimmed.getBytes(StandardCharsets.UTF_8);
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !METRICS_PATH.equals(request.getServletPath());
    }

    @Override
    protected void doFilterInternal(
            @NonNull HttpServletRequest request,
            @NonNull HttpServletResponse response,
            @NonNull FilterChain filterChain
    ) throws ServletException, IOException {
        if (expectedTokenBytes != null && SecurityContextHolder.getContext().getAuthentication() == null) {
            String header = request.getHeader("Authorization");
            if (StringUtils.hasText(header) && header.startsWith(BEARER_PREFIX)) {
                byte[] provided = header.substring(BEARER_PREFIX.length()).trim().getBytes(StandardCharsets.UTF_8);
                if (MessageDigest.isEqual(provided, expectedTokenBytes)) {
                    var auth = new UsernamePasswordAuthenticationToken(
                            "prometheus-scraper",
                            null,
                            List.of(new SimpleGrantedAuthority("read-metrics"))
                    );
                    SecurityContextHolder.getContext().setAuthentication(auth);
                }
            }
        }
        filterChain.doFilter(request, response);
    }
}
