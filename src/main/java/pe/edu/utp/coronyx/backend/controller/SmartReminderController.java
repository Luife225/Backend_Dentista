package pe.edu.utp.coronyx.backend.controller;

import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import pe.edu.utp.coronyx.backend.dto.*;
import pe.edu.utp.coronyx.backend.security.SecurityUtils;
import pe.edu.utp.coronyx.backend.security.UserPrincipal;
import pe.edu.utp.coronyx.backend.service.SmartReminderService;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping({"/api/v1/reminders", "/reminders", "/api/v1/recordatorios", "/recordatorios"})
public class SmartReminderController {

    private final SmartReminderService smartReminderService;

    public SmartReminderController(SmartReminderService smartReminderService) {
        this.smartReminderService = smartReminderService;
    }

    private UserPrincipal resolvePrincipal(UserPrincipal principal) {
        if (principal != null) return principal;
        try {
            UserPrincipal current = SecurityUtils.getCurrentPrincipal();
            if (current != null) return current;
        } catch (Exception ignored) {
        }
        throw new AccessDeniedException("No se encontró una sesión activa o autorizada.");
    }

    @GetMapping("/crm-directory")
    public ResponseEntity<List<PatientCrmSummaryDto>> getCrmDirectory(
            @AuthenticationPrincipal UserPrincipal principal) {
        return ResponseEntity.ok(smartReminderService.getCrmDirectory(resolvePrincipal(principal)));
    }

    @PostMapping("/dispatch")
    public ResponseEntity<Map<String, Object>> dispatchReminder(
            @RequestBody ReminderDispatchRequestDto request,
            @AuthenticationPrincipal UserPrincipal principal) {
        return ResponseEntity.ok(smartReminderService.dispatchReminder(request, resolvePrincipal(principal)));
    }

    @PostMapping("/run-sweep")
    public ResponseEntity<ReminderSweepReportDto> runSweep(
            @AuthenticationPrincipal UserPrincipal principal) {
        return ResponseEntity.ok(smartReminderService.runManualSweep(resolvePrincipal(principal)));
    }

    @GetMapping("/dispatch-history")
    public ResponseEntity<List<NotificationDto>> getDispatchHistory(
            @AuthenticationPrincipal UserPrincipal principal) {
        return ResponseEntity.ok(smartReminderService.getClinicDispatchHistory(resolvePrincipal(principal)));
    }

    @GetMapping("/automation-status")
    public ResponseEntity<Map<String, Object>> getAutomationStatus(
            @AuthenticationPrincipal UserPrincipal principal) {
        return ResponseEntity.ok(smartReminderService.getAutomationLiveStatus(resolvePrincipal(principal)));
    }

    @GetMapping("/automation-config")
    public ResponseEntity<AutomationConfigDto> getAutomationConfig(
            @AuthenticationPrincipal UserPrincipal principal) {
        return ResponseEntity.ok(smartReminderService.getSanitizedConfig(resolvePrincipal(principal)));
    }

    @PutMapping("/automation-config")
    public ResponseEntity<AutomationConfigDto> saveAutomationConfig(
            @RequestBody AutomationConfigDto config,
            @AuthenticationPrincipal UserPrincipal principal) {
        return ResponseEntity.ok(smartReminderService.saveAutomationConfig(config, resolvePrincipal(principal)));
    }

    @PostMapping("/test-auto-send")
    public ResponseEntity<Map<String, Object>> testAutoSend(
            @RequestBody Map<String, String> payload,
            @AuthenticationPrincipal UserPrincipal principal) {
        return ResponseEntity.ok(smartReminderService.sendZeroClickTest(payload, resolvePrincipal(principal)));
    }

    @GetMapping("/whatsapp-bridge/status")
    public ResponseEntity<Map<String, Object>> getWhatsappBridgeStatus(
            @AuthenticationPrincipal UserPrincipal principal) {
        return ResponseEntity.ok(smartReminderService.getWhatsappBridgeStatus(resolvePrincipal(principal)));
    }

    @PostMapping("/whatsapp-bridge/logout")
    public ResponseEntity<Map<String, Object>> logoutWhatsappBridge(
            @AuthenticationPrincipal UserPrincipal principal) {
        return ResponseEntity.ok(smartReminderService.logoutWhatsappBridge(resolvePrincipal(principal)));
    }
}
