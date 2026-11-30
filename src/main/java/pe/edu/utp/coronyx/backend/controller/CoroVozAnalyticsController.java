package pe.edu.utp.coronyx.backend.controller;
import org.springframework.web.bind.annotation.*;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import pe.edu.utp.coronyx.backend.security.UserPrincipal;
import pe.edu.utp.coronyx.backend.service.corovoz.CoroVozAnalytics;
import java.util.List;

@RestController
@RequestMapping("/api/v1/corovoz/analytics")
public class CoroVozAnalyticsController {
    private final CoroVozAnalytics analytics;
    public CoroVozAnalyticsController(CoroVozAnalytics analytics) { this.analytics = analytics; }
    @GetMapping("/capabilities")
    public List<CoroVozAnalytics.Metric> catalogue(@AuthenticationPrincipal UserPrincipal p) { return analytics.catalogue(p); }
}
