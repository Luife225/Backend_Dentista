package pe.edu.utp.coronyx.backend.config;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import pe.edu.utp.coronyx.backend.security.UserPrincipal;

import java.util.Map;

/** Operational audit metadata only: never records prompts, audio or patient content. */
@Configuration
public class CoroVozAuditConfiguration implements WebMvcConfigurer {
    private static final Logger AUDIT = LoggerFactory.getLogger("coronyx.audit.corovoz");
    private static final String ACTOR = CoroVozAuditConfiguration.class.getName() + ".actor";
    private static final Map<String, String> ACTIONS = Map.of(
            "/api/v1/corovoz/general", "GENERAL",
            "/api/v1/corovoz/odontograma/interpretar", "DENTAL_INTERPRET",
            "/api/v1/corovoz/odontograma/editar", "DENTAL_REVISE",
            "/api/v1/corovoz/transcribir", "TRANSCRIBE",
            "/api/v1/corovoz/analytics/capabilities", "METRIC_CATALOGUE");

    private record Actor(Long user, Long clinic, String role, String action) {}

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(new HandlerInterceptor() {
            @Override
            public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
                var authentication = SecurityContextHolder.getContext().getAuthentication();
                String action = ACTIONS.get(request.getRequestURI());
                if (action != null && authentication != null
                        && authentication.getPrincipal() instanceof UserPrincipal principal) {
                    request.setAttribute(ACTOR, new Actor(principal.getUserId(), principal.getClinicaId(), principal.getRol(), action));
                }
                return true;
            }

            @Override
            public void afterCompletion(HttpServletRequest request, HttpServletResponse response, Object handler, Exception exception) {
                if (request.getAttribute(ACTOR) instanceof Actor actor) {
                    AUDIT.info("event=corovoz action={} actor={} clinic={} role={} httpStatus={}",
                            actor.action(), actor.user(), actor.clinic(), actor.role(), response.getStatus());
                }
            }
        }).addPathPatterns("/api/v1/corovoz/**");
    }
}
