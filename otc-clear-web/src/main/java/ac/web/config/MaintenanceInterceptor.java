package ac.web.config;

import ac.core.service.archive.MaintenanceGate;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

/**
 * Rejects requests while the tenant database is being archived or restored.
 *
 * <p>The archive endpoints themselves are exempt, they are the ones running the operation. Everything
 * else gets a {@code 503} with a retry hint, so no page reads a half rebuilt schema.
 */
@Component
public class MaintenanceInterceptor implements HandlerInterceptor {

    /** Paths that may run while the maintenance gate is open. */
    private static final String ARCHIVE_PATH = "/api/archives";

    private final MaintenanceGate gate;

    public MaintenanceInterceptor(MaintenanceGate gate) {
        this.gate = gate;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler)
            throws IOException {
        if (!gate.open() || request.getRequestURI().startsWith(ARCHIVE_PATH)) {
            return true;
        }
        response.setStatus(HttpServletResponse.SC_SERVICE_UNAVAILABLE);
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.setHeader("Retry-After", "5");
        String operation = gate.operation();
        response.getWriter().write("{\"code\":\"MAINTENANCE\",\"message\":\"数据正在"
                + ("LOAD".equals(operation) ? "加载归档" : "归档") + "，请稍后重试\"}");
        return false;
    }
}
