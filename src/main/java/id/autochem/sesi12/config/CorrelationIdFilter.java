package id.autochem.sesi12.config;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import io.micrometer.common.KeyValue;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.filter.ServerHttpObservationFilter;

import java.io.IOException;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Created by IntelliJ IDEA.
 * Project : belajar-sesi12
 * User: hendisantika
 * Email: hendisantika@gmail.com
 * Telegram : @hendisantika34
 * Link : s.id/hendisantika
 * Date: 11/12/26
 * Time: 06.46
 * <p>
 * Membaca header {@code X-Correlation-Id} (dibuat oleh gateway) atau membuat ID baru,
 * lalu menaruhnya di MDC agar muncul di setiap baris log (JSON ECS maupun pattern),
 * dan mengembalikannya di response header. Satu correlationId = satu request yang
 * bisa ditelusuri lintas service.
 * <p>
 * Berjalan SETELAH {@link ServerHttpObservationFilter} (order {@code HIGHEST_PRECEDENCE + 1}) sehingga berada di
 * dalam span HTTP: setiap log (termasuk access log di bawah) berisi {@code traceId}/{@code spanId}, dan
 * correlationId ikut dicatat sebagai atribut span {@code correlation.id} (bisa dicari di Tempo).
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 2)
public class CorrelationIdFilter extends OncePerRequestFilter {

    public static final String HEADER = "X-Correlation-Id";
    public static final String MDC_KEY = "correlationId";

    private static final Logger log = LoggerFactory.getLogger(CorrelationIdFilter.class);
    /**
     * Hanya terima ID yang aman (cegah log injection / header berukuran besar).
     */
    private static final Pattern SAFE_ID = Pattern.compile("^[A-Za-z0-9._-]{1,64}$");

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String correlationId = resolve(request.getHeader(HEADER));
        MDC.put(MDC_KEY, correlationId);
        response.setHeader(HEADER, correlationId);
        ServerHttpObservationFilter.findObservationContext(request)
                .ifPresent(context -> context.addHighCardinalityKeyValue(KeyValue.of("correlation.id", correlationId)));
        long start = System.nanoTime();
        try {
            chain.doFilter(request, response);
        } finally {
            long ms = (System.nanoTime() - start) / 1_000_000;
            if (isApiRequest(request.getRequestURI())) {
                log.info("{} {} -> {} ({} ms)", request.getMethod(), request.getRequestURI(), response.getStatus(), ms);
            }
            MDC.remove(MDC_KEY);
        }
    }

    /**
     * Log akses hanya untuk API (bukan actuator / aset Swagger UI) agar log tidak bising.
     */
    private static boolean isApiRequest(String uri) {
        return !uri.startsWith("/actuator") && !uri.startsWith("/swagger-ui") && !uri.startsWith("/v3/api-docs");
    }

    private String resolve(String incoming) {
        if (incoming != null && SAFE_ID.matcher(incoming).matches()) {
            return incoming;
        }
        return UUID.randomUUID().toString().replace("-", "").substring(0, 12);
    }
}
