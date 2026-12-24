package pe.edu.utp.coronyx.backend.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.mail.internet.MimeMessage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.data.domain.PageRequest;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import pe.edu.utp.coronyx.backend.dto.*;
import pe.edu.utp.coronyx.backend.model.*;
import pe.edu.utp.coronyx.backend.repository.*;
import pe.edu.utp.coronyx.backend.security.UserPrincipal;

import java.math.BigDecimal;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.Collectors;

@Service
public class SmartReminderService {

    private static final Logger log = LoggerFactory.getLogger(SmartReminderService.class);
    private static final ZoneId LIMA_ZONE = ZoneId.of("America/Lima");
    private static final Locale ES_PE = Locale.forLanguageTag("es-PE");

    private final PatientRepository patientRepository;
    private final AppointmentRepository appointmentRepository;
    private final CashChargeRepository cashChargeRepository;
    private final CashPaymentRepository cashPaymentRepository;
    private final ClinicRepository clinicRepository;
    private final ClinicUserRepository clinicUserRepository;
    private final NotificationRepository notificationRepository;

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final HttpClient httpClient;

    // Estado en vivo del Piloto Automático 24/7
    private volatile OffsetDateTime ultimoLatidoEn = null;
    private volatile OffsetDateTime proximoLatidoEn = OffsetDateTime.now(LIMA_ZONE).plusSeconds(10);
    private volatile int ciclosEjecutados = 0;
    private final CopyOnWriteArrayList<Map<String, Object>> liveDispatchFeed = new CopyOnWriteArrayList<>();
    private final Map<Long, Set<String>> ledgerCacheByClinic = new ConcurrentHashMap<>();
    private final Map<Long, String> configJsonCacheByClinic = new ConcurrentHashMap<>();
    private volatile Map<String, Object> cachedWppStatus = null;
    private volatile String cachedWppGateway = null;
    private volatile long cachedWppExpiresAtMs = 0L;
    private static final long WPP_STATUS_CACHE_TTL_MS = 5_000L;

    @Value("${coronyx.reminders.interval-ms:${CORONYX_REMINDERS_INTERVAL_MS:180000}}")
    private long reminderIntervalMs = 180_000L;

    @Value("${storage.local.directory:${user.home}/.coronyx/storage}")
    private String storageDirectory;

    @Value("${coronyx.reminders.resend-api-key:${CORONYX_RESEND_API_KEY:}}")
    private String resendApiKey;

    @Value("${coronyx.reminders.resend-from:${CORONYX_RESEND_FROM:Coronyx Dental <onboarding@resend.dev>}}")
    private String resendFrom;

    @Value("${coronyx.reminders.smtp-user:${CORONYX_SMTP_USER:}}")
    private String envSmtpUser;

    @Value("${coronyx.reminders.smtp-pass:${CORONYX_SMTP_PASS:}}")
    private String envSmtpPass;

    @Value("${coronyx.reminders.whatsapp-gateway-url:${CORONYX_WHATSAPP_GATEWAY_URL:http://127.0.0.1:8092}}")
    private String envWhatsappGatewayUrl;

    @Value("${coronyx.reminders.callmebot-api-key:${CORONYX_CALLMEBOT_API_KEY:}}")
    private String envCallMeBotKey;

    public SmartReminderService(
            PatientRepository patientRepository,
            AppointmentRepository appointmentRepository,
            CashChargeRepository cashChargeRepository,
            CashPaymentRepository cashPaymentRepository,
            ClinicRepository clinicRepository,
            ClinicUserRepository clinicUserRepository,
            NotificationRepository notificationRepository) {
        this.patientRepository = patientRepository;
        this.appointmentRepository = appointmentRepository;
        this.cashChargeRepository = cashChargeRepository;
        this.cashPaymentRepository = cashPaymentRepository;
        this.clinicRepository = clinicRepository;
        this.clinicUserRepository = clinicUserRepository;
        this.notificationRepository = notificationRepository;
        this.httpClient = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(Duration.ofSeconds(6))
                .build();
    }

    private Long resolveClinicId(UserPrincipal principal) {
        if (principal == null || principal.getUserId() == null) {
            throw new AccessDeniedException("Sesión no autorizada.");
        }
        if (principal.getClinicaId() != null) {
            return principal.getClinicaId();
        }
        return clinicRepository.findAll().stream()
                .map(Clinic::getId)
                .findFirst()
                .orElseThrow(() -> new NoSuchElementException("No existe clínica activa registrada."));
    }

    // ── Persistencia Durable de Configuración del Piloto Automático ──────────────

    private Path getConfigPath(Long clinicaId) {
        Path dir = Paths.get(storageDirectory, "automation");
        try {
            Files.createDirectories(dir);
        } catch (Exception ignored) {
        }
        return dir.resolve("pilot-config-clinic-" + clinicaId + ".json");
    }

    private Path getLedgerPath(Long clinicaId) {
        Path dir = Paths.get(storageDirectory, "automation");
        try {
            Files.createDirectories(dir);
        } catch (Exception ignored) {
        }
        return dir.resolve("pilot-ledger-clinic-" + clinicaId + ".json");
    }

    public AutomationConfigDto loadInternalConfig(Long clinicaId) {
        AutomationConfigDto cfg = new AutomationConfigDto();
        String cachedRaw = configJsonCacheByClinic.computeIfAbsent(clinicaId, id -> {
            Path path = getConfigPath(id);
            if (Files.exists(path)) {
                try {
                    return Files.readString(path, StandardCharsets.UTF_8);
                } catch (Exception ex) {
                    log.warn("No se pudo leer configuración de automatización: {}", ex.getMessage());
                }
            }
            return "";
        });
        if (cachedRaw != null && !cachedRaw.isBlank()) {
            try {
                cfg = objectMapper.readValue(cachedRaw, AutomationConfigDto.class);
            } catch (Exception ex) {
                log.warn("No se pudo parsear configuración de automatización: {}", ex.getMessage());
            }
        }
        if ((cfg.smtpUsername == null || cfg.smtpUsername.isBlank()) && envSmtpUser != null && !envSmtpUser.isBlank()) {
            cfg.smtpUsername = envSmtpUser.trim();
        }
        if ((cfg.smtpAppPassword == null || cfg.smtpAppPassword.isBlank()) && envSmtpPass != null && !envSmtpPass.isBlank()) {
            cfg.smtpAppPassword = envSmtpPass.trim();
        }
        boolean defaultLocalGateway = cfg.whatsappGatewayUrl == null
                || cfg.whatsappGatewayUrl.isBlank()
                || "http://127.0.0.1:8092".equals(cfg.whatsappGatewayUrl.trim())
                || "http://localhost:8092".equals(cfg.whatsappGatewayUrl.trim());
        if (defaultLocalGateway) {
            cfg.whatsappGatewayUrl = envWhatsappGatewayUrl != null && !envWhatsappGatewayUrl.isBlank()
                    ? envWhatsappGatewayUrl.trim().replaceAll("/+$", "")
                    : "http://127.0.0.1:8092";
        }
        if ((cfg.callMeBotApiKey == null || cfg.callMeBotApiKey.isBlank()) && envCallMeBotKey != null && !envCallMeBotKey.isBlank()) {
            cfg.callMeBotApiKey = envCallMeBotKey.trim();
        }
        cfg.smtpPasswordConfigurado = cfg.smtpAppPassword != null && !cfg.smtpAppPassword.isBlank();
        return cfg;
    }

    public AutomationConfigDto getSanitizedConfig(UserPrincipal principal) {
        Long clinicaId = resolveClinicId(principal);
        AutomationConfigDto cfg = loadInternalConfig(clinicaId);
        cfg.smtpPasswordConfigurado = cfg.smtpAppPassword != null && !cfg.smtpAppPassword.isBlank();
        cfg.smtpAppPassword = ""; // No exponer secreto en texto plano en GET
        return cfg;
    }

    public AutomationConfigDto saveAutomationConfig(AutomationConfigDto incoming, UserPrincipal principal) {
        Long clinicaId = resolveClinicId(principal);
        AutomationConfigDto existing = loadInternalConfig(clinicaId);

        existing.pilotoAutomaticoActivo = incoming.pilotoAutomaticoActivo;
        existing.autoConfirmarNuevaCita = incoming.autoConfirmarNuevaCita;
        existing.autoRecordatorio24h = incoming.autoRecordatorio24h;
        existing.autoRecordatorio2h = incoming.autoRecordatorio2h;
        existing.autoFelizCumpleanos = incoming.autoFelizCumpleanos;
        existing.autoPagosPendientes = incoming.autoPagosPendientes;
        existing.autoClienteFielVip = incoming.autoClienteFielVip;
        existing.autoRecallPreventivo = incoming.autoRecallPreventivo;

        if (incoming.nombreNegocio != null) existing.nombreNegocio = incoming.nombreNegocio.trim();
        if (incoming.direccion != null) existing.direccion = incoming.direccion.trim();
        if (incoming.simboloMoneda != null) existing.simboloMoneda = incoming.simboloMoneda.trim();
        if (incoming.ladaPais != null) existing.ladaPais = incoming.ladaPais.replaceAll("\\D", "");

        existing.emailAutomaticoActivo = incoming.emailAutomaticoActivo;
        if (incoming.smtpHost != null && !incoming.smtpHost.isBlank()) existing.smtpHost = incoming.smtpHost.trim();
        if (incoming.smtpPort > 0) existing.smtpPort = incoming.smtpPort;
        if (incoming.smtpUsername != null) existing.smtpUsername = incoming.smtpUsername.trim();
        if (incoming.smtpAppPassword != null && !incoming.smtpAppPassword.isBlank()
                && !incoming.smtpAppPassword.contains("••••")) {
            existing.smtpAppPassword = incoming.smtpAppPassword.replace(" ", "").trim();
        }

        existing.whatsappAutomaticoActivo = incoming.whatsappAutomaticoActivo;
        if (incoming.whatsappGatewayUrl != null && !incoming.whatsappGatewayUrl.isBlank()) {
            existing.whatsappGatewayUrl = incoming.whatsappGatewayUrl.trim().replaceAll("/+$", "");
        }
        if (incoming.callMeBotApiKey != null) {
            existing.callMeBotApiKey = incoming.callMeBotApiKey.trim();
        }

        if (incoming.plantillasMensaje != null && !incoming.plantillasMensaje.isEmpty()) {
            existing.plantillasMensaje.putAll(incoming.plantillasMensaje);
        }
        if (incoming.plantillasAsunto != null && !incoming.plantillasAsunto.isEmpty()) {
            existing.plantillasAsunto.putAll(incoming.plantillasAsunto);
        }

        try {
            String serialized = objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(existing);
            Files.writeString(getConfigPath(clinicaId), serialized, StandardCharsets.UTF_8);
            configJsonCacheByClinic.put(clinicaId, serialized);
        } catch (Exception ex) {
            log.error("Error guardando configuración del piloto automático: {}", ex.getMessage());
        }

        return getSanitizedConfig(principal);
    }

    private Set<String> getClinicLedger(Long clinicaId) {
        return ledgerCacheByClinic.computeIfAbsent(clinicaId, id -> {
            Set<String> set = ConcurrentHashMap.newKeySet();
            Path p = getLedgerPath(id);
            if (Files.exists(p)) {
                try {
                    List<String> loaded = objectMapper.readValue(
                            Files.readString(p, StandardCharsets.UTF_8),
                            new TypeReference<List<String>>() {});
                    set.addAll(loaded);
                } catch (Exception ignored) {
                }
            }
            return set;
        });
    }

    private void persistClinicLedger(Long clinicaId, Set<String> ledger) {
        try {
            // Conservar máximo las últimas 1500 claves para ligereza
            List<String> list = new ArrayList<>(ledger);
            if (list.size() > 1500) {
                list = list.subList(list.size() - 1500, list.size());
            }
            Files.writeString(
                    getLedgerPath(clinicaId),
                    objectMapper.writeValueAsString(list),
                    StandardCharsets.UTF_8
            );
        } catch (Exception ignored) {
        }
    }

    // ── Estado en Vivo del Puente WhatsApp QR + Piloto Automático ────────────────

    public Map<String, Object> getWhatsappBridgeStatus(UserPrincipal principal) {
        Long clinicaId = resolveClinicId(principal);
        AutomationConfigDto cfg = loadInternalConfig(clinicaId);
        return queryWhatsappBridgeStatusInternal(cfg.whatsappGatewayUrl);
    }

    private Map<String, Object> queryWhatsappBridgeStatusInternal(String gatewayUrl) {
        Map<String, Object> fallback = new LinkedHashMap<>();
        fallback.put("serviceOnline", false);
        fallback.put("connected", false);
        fallback.put("phone", null);
        fallback.put("qrDataUrl", null);
        fallback.put("gatewayUrl", gatewayUrl);

        if (gatewayUrl == null || gatewayUrl.isBlank()) return fallback;
        String normalizedGateway = gatewayUrl.replaceAll("/+$", "");
        long now = System.currentTimeMillis();
        Map<String, Object> hit = cachedWppStatus;
        if (hit != null && now < cachedWppExpiresAtMs && normalizedGateway.equals(cachedWppGateway)) {
            return new LinkedHashMap<>(hit);
        }
        try {
            HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create(normalizedGateway + "/status"))
                    .timeout(Duration.ofMillis(1500))
                    .GET()
                    .build();
            HttpResponse<String> res = httpClient.send(req, HttpResponse.BodyHandlers.ofString());
            if (res.statusCode() == 200) {
                Map<String, Object> parsed = objectMapper.readValue(res.body(), new TypeReference<Map<String, Object>>() {});
                parsed.put("serviceOnline", true);
                parsed.put("gatewayUrl", gatewayUrl);
                cachedWppGateway = normalizedGateway;
                cachedWppStatus = Map.copyOf(parsed);
                cachedWppExpiresAtMs = now + WPP_STATUS_CACHE_TTL_MS;
                return parsed;
            }
        } catch (Exception ignored) {
        }
        cachedWppGateway = normalizedGateway;
        cachedWppStatus = Map.copyOf(fallback);
        cachedWppExpiresAtMs = now + WPP_STATUS_CACHE_TTL_MS;
        return fallback;
    }

    public Map<String, Object> logoutWhatsappBridge(UserPrincipal principal) {
        Long clinicaId = resolveClinicId(principal);
        AutomationConfigDto cfg = loadInternalConfig(clinicaId);
        try {
            HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create(cfg.whatsappGatewayUrl.replaceAll("/+$", "") + "/logout"))
                    .timeout(Duration.ofSeconds(5))
                    .POST(HttpRequest.BodyPublishers.noBody())
                    .build();
            httpClient.send(req, HttpResponse.BodyHandlers.ofString());
        } catch (Exception ignored) {
        }
        cachedWppExpiresAtMs = 0L;
        return queryWhatsappBridgeStatusInternal(cfg.whatsappGatewayUrl);
    }

    public Map<String, Object> getAutomationLiveStatus(UserPrincipal principal) {
        Long clinicaId = resolveClinicId(principal);
        AutomationConfigDto cfg = loadInternalConfig(clinicaId);
        Map<String, Object> wppStatus = queryWhatsappBridgeStatusInternal(cfg.whatsappGatewayUrl);

        boolean smtpReady = (cfg.smtpUsername != null && !cfg.smtpUsername.isBlank()
                && cfg.smtpAppPassword != null && !cfg.smtpAppPassword.isBlank())
                || (resendApiKey != null && !resendApiKey.isBlank());

        boolean wppReady = Boolean.TRUE.equals(wppStatus.get("connected"))
                || (cfg.callMeBotApiKey != null && !cfg.callMeBotApiKey.isBlank());

        long intervalSec = Math.max(15L, reminderIntervalMs / 1000L);
        Map<String, Object> status = new LinkedHashMap<>();
        status.put("pilotoAutomaticoActivo", cfg.pilotoAutomaticoActivo);
        status.put("intervaloSegundos", intervalSec);
        status.put("ciclosEjecutados", ciclosEjecutados);
        status.put("ultimoLatidoEn", ultimoLatidoEn);
        status.put("proximoLatidoEn", proximoLatidoEn);
        status.put("emailReady", smtpReady && cfg.emailAutomaticoActivo);
        status.put("smtpConfigured", smtpReady);
        status.put("smtpUsername", cfg.smtpUsername);
        status.put("whatsappReady", wppReady && cfg.whatsappAutomaticoActivo);
        status.put("whatsappBridge", wppStatus);
        status.put("recentDispatches", new ArrayList<>(liveDispatchFeed));
        return status;
    }

    public Map<String, Object> sendZeroClickTest(Map<String, String> payload, UserPrincipal principal) {
        Long clinicaId = resolveClinicId(principal);
        Clinic clinic = clinicRepository.findById(clinicaId)
                .orElseThrow(() -> new NoSuchElementException("Clínica no encontrada."));
        AutomationConfigDto cfg = loadInternalConfig(clinicaId);

        String phone = formatPhoneWithLada(payload.getOrDefault("telefono", ""), cfg.ladaPais);
        String email = payload.getOrDefault("correo", "").trim();
        String nombre = payload.getOrDefault("nombre", "Paciente de Prueba").trim();

        String subject = "🤖 Prueba de Automatización Real 24/7 — " + cfg.nombreNegocio;
        String message = "Hola *" + nombre + "* 👋, este es un mensaje enviado *100% de forma automática por el servidor de "
                + cfg.nombreNegocio + "* sin intervención humana ni clics manuales. 🦷✨\n\n"
                + "Tus recordatorios de citas, cumpleaños, pagos y beneficios VIP ya están operando en piloto automático.";

        boolean emailOk = false;
        String emailError = null;
        if (!email.isBlank()) {
            try {
                emailOk = sendAutomatedEmail(cfg, email, subject, message, clinic.getNombre(), null, null, null);
                if (!emailOk) emailError = "Revisa el correo Gmail o la contraseña de aplicación de 16 caracteres.";
            } catch (Exception ex) {
                emailError = ex.getMessage();
            }
        }

        boolean wppOk = false;
        String wppError = null;
        if (!phone.isBlank()) {
            wppOk = sendAutomatedWhatsApp(cfg, phone, message);
            if (!wppOk) wppError = "Vincula primero el código QR de WhatsApp o verifica que el microservicio esté activo.";
        }

        recordLiveEvent("PRUEBA_PILOTO_AUTO", nombre, emailOk, wppOk, false, "Prueba directa del motor desatendido");

        Map<String, Object> res = new LinkedHashMap<>();
        res.put("emailSent", emailOk);
        res.put("emailError", emailError);
        res.put("whatsappSent", wppOk);
        res.put("whatsappError", wppError);
        res.put("timestamp", OffsetDateTime.now(LIMA_ZONE));
        return res;
    }

    // ── Directorio CRM Completo con Datos Reales ─────────────────────────────────

    @Transactional(readOnly = true)
    public List<PatientCrmSummaryDto> getCrmDirectory(UserPrincipal principal) {
        Long clinicaId = resolveClinicId(principal);
        return buildCrmDirectoryForClinic(clinicaId);
    }

    private record ClinicCrmSnapshot(
            List<PatientCrmSummaryDto> directory,
            Map<Long, Patient> patientEntities,
            List<Appointment> appointments) {}

    @Transactional(readOnly = true)
    public List<PatientCrmSummaryDto> buildCrmDirectoryForClinic(Long clinicaId) {
        return buildCrmSnapshotForClinic(clinicaId).directory();
    }

    private ClinicCrmSnapshot buildCrmSnapshotForClinic(Long clinicaId) {
        List<Patient> patients = patientRepository.findByClinicaIdOrderByFechaCreacionDesc(clinicaId);
        List<Appointment> appointments = appointmentRepository.findAllWithDetailsByClinicaId(clinicaId);
        List<CashCharge> charges = cashChargeRepository.findAllWithPatientByClinicaId(clinicaId);
        List<CashPayment> payments = cashPaymentRepository.findValidByClinicaId(clinicaId);

        Map<Long, List<Appointment>> apptsByPatient = appointments.stream()
                .filter(a -> a.getPaciente() != null)
                .collect(Collectors.groupingBy(a -> a.getPaciente().getId()));

        Map<Long, BigDecimal> paidByCharge = new HashMap<>();
        for (CashPayment p : payments) {
            if (p.cargo != null && p.cargo.id != null && p.importe != null) {
                paidByCharge.merge(p.cargo.id, p.importe, BigDecimal::add);
            }
        }

        Map<Long, BigDecimal> balanceByPatient = new HashMap<>();
        Map<Long, Integer> pendingCountByPatient = new HashMap<>();
        Map<Long, String> pendingConceptByPatient = new HashMap<>();

        for (CashCharge c : charges) {
            if (c.paciente == null || c.paciente.getId() == null) continue;
            if ("ANULADO".equalsIgnoreCase(c.estado)) continue;
            BigDecimal importe = c.importe != null ? c.importe : BigDecimal.ZERO;
            BigDecimal pagado = paidByCharge.getOrDefault(c.id, BigDecimal.ZERO);
            BigDecimal saldo = importe.subtract(pagado);
            if (saldo.compareTo(new BigDecimal("0.01")) > 0) {
                Long pid = c.paciente.getId();
                balanceByPatient.merge(pid, saldo, BigDecimal::add);
                pendingCountByPatient.merge(pid, 1, Integer::sum);
                pendingConceptByPatient.putIfAbsent(pid, c.concepto != null ? c.concepto : "Atención odontológica");
            }
        }

        OffsetDateTime now = OffsetDateTime.now(LIMA_ZONE);
        LocalDate todayLima = now.toLocalDate();

        List<PatientCrmSummaryDto> result = new ArrayList<>();
        for (Patient p : patients) {
            if ("ARCHIVADO".equalsIgnoreCase(p.getEstado())) continue;

            PatientCrmSummaryDto dto = new PatientCrmSummaryDto();
            dto.pacienteId = String.valueOf(p.getId());
            dto.usuarioId = p.getUsuario() != null ? String.valueOf(p.getUsuario().getId()) : null;
            dto.nombres = p.getNombres();
            dto.apellidos = p.getApellidos();
            dto.nombreCompleto = ((p.getNombres() != null ? p.getNombres() : "") + " " +
                    (p.getApellidos() != null ? p.getApellidos() : "")).trim();
            dto.tipoDocumento = p.getTipoDocumento();
            dto.numeroDocumento = p.getNumeroDocumento();
            dto.telefono = p.getTelefono();
            dto.correo = (p.getCorreo() != null && !p.getCorreo().isBlank())
                    ? p.getCorreo()
                    : (p.getUsuario() != null ? p.getUsuario().getCorreo() : null);
            dto.fechaNacimiento = p.getFechaNacimiento();
            dto.ciudad = p.getCiudad();
            dto.seguro = p.getSeguro();
            dto.estado = p.getEstado();

            List<Appointment> pAppts = apptsByPatient.getOrDefault(p.getId(), Collections.emptyList());
            List<Appointment> nonCancelled = pAppts.stream()
                    .filter(a -> !"CANCELADA".equalsIgnoreCase(a.getEstado()))
                    .toList();

            dto.totalCitas = nonCancelled.size();
            dto.citasCompletadas = (int) nonCancelled.stream()
                    .filter(a -> "FINALIZADA".equalsIgnoreCase(a.getEstado()) || a.getInicioEn().isBefore(now))
                    .count();

            nonCancelled.stream()
                    .filter(a -> a.getInicioEn().isBefore(now) || "FINALIZADA".equalsIgnoreCase(a.getEstado()))
                    .max(Comparator.comparing(Appointment::getInicioEn))
                    .ifPresent(last -> {
                        dto.ultimaVisitaFecha = last.getInicioEn();
                        dto.ultimaVisitaMotivo = last.getMotivo();
                        dto.ultimaVisitaDoctor = formatDoctorName(last.getOdontologo());
                    });

            nonCancelled.stream()
                    .filter(a -> !a.getInicioEn().isBefore(now.minusHours(1))
                            && !"FINALIZADA".equalsIgnoreCase(a.getEstado()))
                    .min(Comparator.comparing(Appointment::getInicioEn))
                    .ifPresent(next -> {
                        dto.proximaCitaId = String.valueOf(next.getId());
                        dto.proximaCitaInicio = next.getInicioEn();
                        dto.proximaCitaFin = next.getFinEn();
                        dto.proximaCitaMotivo = next.getMotivo();
                        dto.proximaCitaDoctor = formatDoctorName(next.getOdontologo());
                        dto.proximaCitaConsultorio = next.getConsultorio();
                        dto.proximaCitaModalidad = next.getModalidad();
                        dto.proximaCitaMeetUrl = next.getEnlaceTeleconsulta();
                        dto.proximaCitaEstado = next.getEstado();
                    });

            dto.saldoPendiente = balanceByPatient.getOrDefault(p.getId(), BigDecimal.ZERO);
            dto.cargosPendientesCount = pendingCountByPatient.getOrDefault(p.getId(), 0);
            dto.conceptoPendiente = pendingConceptByPatient.get(p.getId());

            if (p.getFechaNacimiento() != null) {
                LocalDate dob = p.getFechaNacimiento();
                dto.edadCumplir = todayLima.getYear() - dob.getYear();
                LocalDate nextBday = dob.withYear(todayLima.getYear());
                if (nextBday.isBefore(todayLima)) {
                    nextBday = nextBday.plusYears(1);
                    dto.edadCumplir = dto.edadCumplir + 1;
                }
                long days = ChronoUnit.DAYS.between(todayLima, nextBday);
                dto.diasParaCumpleanos = (int) days;
                dto.esCumpleanosHoy = (days == 0);
            }

            if (dto.totalCitas >= 4) {
                dto.esClienteFiel = true;
                dto.nivelFidelidad = "VIP";
                dto.etiquetasInteligentes.add("Paciente VIP");
            } else if (dto.totalCitas >= 2) {
                dto.esClienteFiel = true;
                dto.nivelFidelidad = "FIEL";
                dto.etiquetasInteligentes.add("Paciente frecuente");
            } else if (dto.totalCitas == 1) {
                dto.nivelFidelidad = "REGULAR";
            } else {
                dto.nivelFidelidad = "NUEVO";
                dto.etiquetasInteligentes.add("Nuevo ingreso");
            }

            if (dto.esCumpleanosHoy) {
                dto.etiquetasInteligentes.add("Cumpleaños hoy");
            } else if (dto.diasParaCumpleanos != null && dto.diasParaCumpleanos <= 7) {
                dto.etiquetasInteligentes.add("Cumpleaños en " + dto.diasParaCumpleanos + "d");
            }

            if (dto.saldoPendiente.compareTo(BigDecimal.ZERO) > 0) {
                dto.etiquetasInteligentes.add("Saldo pendiente");
            }

            if (dto.proximaCitaInicio == null && dto.ultimaVisitaFecha != null) {
                long daysSinceLast = ChronoUnit.DAYS.between(
                        dto.ultimaVisitaFecha.atZoneSameInstant(LIMA_ZONE).toLocalDate(), todayLima);
                if (daysSinceLast >= 60) {
                    dto.requiereRecallPreventivo = true;
                    dto.etiquetasInteligentes.add("Control preventivo");
                }
            }

            if (dto.esCumpleanosHoy) dto.escenarioRecomendado = "CUMPLEANOS";
            else if (dto.proximaCitaInicio != null) dto.escenarioRecomendado = "CITA_PROXIMA";
            else if (dto.saldoPendiente.compareTo(BigDecimal.ZERO) > 0) dto.escenarioRecomendado = "PAGO_PENDIENTE";
            else if (dto.requiereRecallPreventivo) dto.escenarioRecomendado = "RECALL_PREVENTIVO";
            else if (dto.esClienteFiel) dto.escenarioRecomendado = "CLIENTE_FIEL";
            else dto.escenarioRecomendado = "CITA_PROXIMA";

            result.add(dto);
        }

        Map<Long, Patient> patientEntities = patients.stream()
                .collect(Collectors.toMap(Patient::getId, p -> p, (a, b) -> a));
        return new ClinicCrmSnapshot(result, patientEntities, appointments);
    }

    /**
     * Despacho individual desde modal: si el puente WhatsApp o SMTP está activo,
     * ¡también lo envía automáticamente por servidor sin abrir ventanas extras!
     */
    @Transactional
    public Map<String, Object> dispatchReminder(ReminderDispatchRequestDto req, UserPrincipal principal) {
        Long clinicaId = resolveClinicId(principal);
        Clinic clinic = clinicRepository.findById(clinicaId)
                .orElseThrow(() -> new NoSuchElementException("Clínica no encontrada."));
        AutomationConfigDto cfg = loadInternalConfig(clinicaId);

        Patient patient = patientRepository.findByIdAndClinicaId(req.pacienteId, clinicaId)
                .orElseThrow(() -> new NoSuchElementException("Paciente no encontrado en esta clínica."));

        String escenario = (req.escenario != null && !req.escenario.isBlank()) ? req.escenario.trim().toUpperCase() : "RECORDATORIO";
        String tipoEvento = safeTruncate("REM_" + escenario, 40);
        String asunto = safeTruncate(
                (req.asunto != null && !req.asunto.isBlank()) ? req.asunto.trim() : ("Recordatorio de " + clinic.getNombre()),
                160);
        String mensajeCompleto = req.mensaje != null ? req.mensaje.trim() : "";
        String mensajeDb = safeTruncate(mensajeCompleto, 500);

        boolean persistedForPatient = false;
        if (patient.getUsuario() != null) {
            Notification n = new Notification(clinic, patient.getUsuario(), tipoEvento, asunto, mensajeDb);
            notificationRepository.save(n);
            persistedForPatient = true;
        }

        String targetEmail = (req.correoDestino != null && !req.correoDestino.isBlank())
                ? req.correoDestino.trim()
                : (patient.getCorreo() != null && !patient.getCorreo().isBlank()
                    ? patient.getCorreo().trim()
                    : (patient.getUsuario() != null ? patient.getUsuario().getCorreo() : ""));

        String targetPhone = formatPhoneWithLada(
                (req.telefonoDestino != null && !req.telefonoDestino.isBlank()) ? req.telefonoDestino : patient.getTelefono(),
                cfg.ladaPais
        );

        boolean emailSentServerSide = false;
        if (("EMAIL".equalsIgnoreCase(req.canal) || "AMBOS".equalsIgnoreCase(req.canal)) && !targetEmail.isBlank()) {
            emailSentServerSide = sendAutomatedEmail(cfg, targetEmail, asunto, mensajeCompleto, cfg.nombreNegocio, null, null, null);
        }

        boolean whatsappSentServerSide = false;
        if (("WHATSAPP".equalsIgnoreCase(req.canal) || "AMBOS".equalsIgnoreCase(req.canal)) && !targetPhone.isBlank()) {
            whatsappSentServerSide = sendAutomatedWhatsApp(cfg, targetPhone, mensajeCompleto);
        }

        String fullName = (patient.getNombres() + " " + (patient.getApellidos() != null ? patient.getApellidos() : "")).trim();
        recordLiveEvent(escenario, fullName, emailSentServerSide, whatsappSentServerSide, persistedForPatient, asunto);

        String whatsappUrl = !targetPhone.isBlank()
                ? "https://wa.me/" + targetPhone + "?text=" + URLEncoder.encode(mensajeCompleto, StandardCharsets.UTF_8)
                : "";
        String mailtoUrl = !targetEmail.isBlank()
                ? "mailto:" + targetEmail + "?subject=" + URLEncoder.encode(asunto, StandardCharsets.UTF_8)
                  + "&body=" + URLEncoder.encode(mensajeCompleto, StandardCharsets.UTF_8)
                : "";

        Map<String, Object> response = new LinkedHashMap<>();
        response.put("ok", true);
        response.put("pacienteNombre", fullName);
        response.put("persistedInPortal", persistedForPatient);
        response.put("emailSentServerSide", emailSentServerSide);
        response.put("whatsappSentServerSide", whatsappSentServerSide);
        response.put("whatsappUrl", whatsappUrl);
        response.put("mailtoUrl", mailtoUrl);
        response.put("ejecutadoEn", OffsetDateTime.now(LIMA_ZONE));
        return response;
    }

    // ── DEMONIO AUTÓNOMO 24/7 (CADA 45 SEGUNDOS — CERO INTERVENCIÓN HUMANA) ─────

    @Scheduled(fixedDelayString = "${coronyx.reminders.interval-ms:180000}", initialDelay = 15000)
    @Transactional
    public void autonomousContinuousWatchdog() {
        long intervalSec = Math.max(15L, reminderIntervalMs / 1000L);
        ultimoLatidoEn = OffsetDateTime.now(LIMA_ZONE);
        proximoLatidoEn = ultimoLatidoEn.plusSeconds(intervalSec);
        ciclosEjecutados++;

        List<Clinic> clinics = clinicRepository.findAll();
        for (Clinic clinic : clinics) {
            if (!"ABIERTO".equalsIgnoreCase(clinic.getEstado()) && !"ACTIVO".equalsIgnoreCase(clinic.getEstado())) {
                continue;
            }
            AutomationConfigDto cfg = loadInternalConfig(clinic.getId());
            if (!cfg.pilotoAutomaticoActivo) {
                continue;
            }
            try {
                ReminderSweepReportDto rep = executeSweepForClinic(clinic, cfg, "PILOTO_AUTOMATICO_24_7");
                if (rep.totalNotificacionesEmitidas > 0) {
                    log.info("[Piloto Automático 24/7] Clínica #{}: {} envíos automáticos procesados sin clics humanos.",
                            clinic.getId(), rep.totalNotificacionesEmitidas);
                }
            } catch (Exception ex) {
                log.warn("[Piloto Automático 24/7] Aviso en clínica #{}: {}", clinic.getId(), ex.getMessage());
            }
        }
    }

    @Transactional
    public ReminderSweepReportDto runManualSweep(UserPrincipal principal) {
        Long clinicaId = resolveClinicId(principal);
        Clinic clinic = clinicRepository.findById(clinicaId)
                .orElseThrow(() -> new NoSuchElementException("Clínica no encontrada."));
        AutomationConfigDto cfg = loadInternalConfig(clinicaId);
        ultimoLatidoEn = OffsetDateTime.now(LIMA_ZONE);
        proximoLatidoEn = ultimoLatidoEn.plusSeconds(45);
        return executeSweepForClinic(clinic, cfg, "BARRIDO_INMEDIATO");
    }

    private ReminderSweepReportDto executeSweepForClinic(Clinic clinic, AutomationConfigDto cfg, String modo) {
        ReminderSweepReportDto report = new ReminderSweepReportDto();
        report.ejecutadoEn = OffsetDateTime.now(LIMA_ZONE);
        report.modoEjecucion = modo;

        ClinicCrmSnapshot snapshot = buildCrmSnapshotForClinic(clinic.getId());
        List<PatientCrmSummaryDto> directory = snapshot.directory();
        report.pacientesAnalizados = directory.size();

        Map<Long, Patient> patientEntities = snapshot.patientEntities();
        List<Appointment> allAppointments = snapshot.appointments();
        Map<String, Appointment> apptById = allAppointments.stream()
                .collect(Collectors.toMap(a -> String.valueOf(a.getId()), a -> a, (a, b) -> a));

        Set<String> ledger = getClinicLedger(clinic.getId());
        boolean ledgerDirty = false;

        OffsetDateTime now = OffsetDateTime.now(LIMA_ZONE);
        LocalDate today = now.toLocalDate();
        String todayKey = today.toString();

        // 0. Detección instantánea de NUEVAS CITAS recién agendadas (últimas 12h)
        if (cfg.autoConfirmarNuevaCita) {
            for (Appointment appt : allAppointments) {
                if ("CANCELADA".equalsIgnoreCase(appt.getEstado()) || "FINALIZADA".equalsIgnoreCase(appt.getEstado())) continue;
                if (appt.getInicioEn().isBefore(now)) continue;
                if (appt.getFechaCreacion() == null || appt.getFechaCreacion().isBefore(now.minusHours(12))) continue;

                String eventKey = "NEW_APPT_" + appt.getId();
                if (!ledger.contains(eventKey)) {
                    Patient p = appt.getPaciente();
                    PatientCrmSummaryDto item = directory.stream()
                            .filter(d -> d.pacienteId.equals(String.valueOf(p.getId())))
                            .findFirst()
                            .orElse(null);
                    if (item != null) {
                        String subject = compileTemplate(
                                cfg.plantillasAsunto.getOrDefault("CITA_PROXIMA", "✅ Cita registrada en {negocio} — {fecha}"),
                                item, cfg, appt);
                        String msg = compileTemplate(
                                cfg.plantillasMensaje.getOrDefault("CITA_PROXIMA",
                                        "Hola *{cliente}* 👋, tu cita de *{servicio}* quedó registrada para el *{fecha}* a las *{hora}* con *{doctor}* en *{negocio}* ({direccion}). 🦷✨"),
                                item, cfg, appt);
                        if (deliverAutonomousEvent(clinic, cfg, p, "AUTO_CITA_NUEVA", subject, msg, appt, report)) {
                            ledger.add(eventKey);
                            // Si la cita nueva ya está dentro de la ventana de 24h, evitar enviar un segundo recordatorio duplicado al instante
                            if (appt.getInicioEn().isBefore(now.plusHours(28))) {
                                ledger.add("REM24H_APPT_" + appt.getId());
                            }
                            ledgerDirty = true;
                            report.citasProximasNotificadas++;
                            report.detalleEventos.add("Confirmación automática de cita #" + appt.getId() + " enviada a " + item.nombreCompleto);
                        }
                    }
                }
            }
        }

        for (PatientCrmSummaryDto item : directory) {
            Patient p = patientEntities.get(Long.parseLong(item.pacienteId));
            if (p == null) continue;

            if (item.esClienteFiel) report.clientesFielesDetectados++;
            if (item.requiereRecallPreventivo) report.recallPreventivoDetectados++;

            Appointment nextAppt = item.proximaCitaId != null ? apptById.get(item.proximaCitaId) : null;

            // 1. Recordatorio automático 24 horas antes de la cita
            if (cfg.autoRecordatorio24h && item.proximaCitaInicio != null
                    && !item.proximaCitaInicio.isBefore(now.plusHours(2))
                    && item.proximaCitaInicio.isBefore(now.plusHours(28))) {
                String key24h = "REM24H_APPT_" + item.proximaCitaId;
                if (!ledger.contains(key24h)) {
                    String subject = compileTemplate(
                            cfg.plantillasAsunto.getOrDefault("CITA_PROXIMA", "📅 Recordatorio de tu cita mañana en {negocio}"),
                            item, cfg, nextAppt);
                    String msg = compileTemplate(
                            cfg.plantillasMensaje.getOrDefault("CITA_PROXIMA",
                                    "Hola *{cliente}* 👋, te recordamos tu cita de *{servicio}* el *{fecha}* a las *{hora}* con *{doctor}* en *{negocio}* ({direccion}). ¿Nos confirmas tu asistencia?"),
                            item, cfg, nextAppt);
                    if (deliverAutonomousEvent(clinic, cfg, p, "AUTO_CITA_24H", subject, msg, nextAppt, report)) {
                        ledger.add(key24h);
                        ledgerDirty = true;
                        report.citasProximasNotificadas++;
                        report.detalleEventos.add("Recordatorio 24h automático enviado a " + item.nombreCompleto);
                    }
                }
            }

            // 2. Recordatorio urgente 2 horas antes de la cita
            if (cfg.autoRecordatorio2h && item.proximaCitaInicio != null
                    && !item.proximaCitaInicio.isBefore(now)
                    && item.proximaCitaInicio.isBefore(now.plusMinutes(135))) {
                String key2h = "REM2H_APPT_" + item.proximaCitaId;
                if (!ledger.contains(key2h)) {
                    String subject = "⏰ Tu cita en " + cfg.nombreNegocio + " inicia pronto (" + fmtTime(item.proximaCitaInicio) + ")";
                    String msg = compileTemplate(
                            "Hola *{nombre}* ⏰, te recordamos que tu atención de *{servicio}* con *{doctor}* inicia hoy a las *{hora}* en *{negocio}* ({direccion}). ¡Te esperamos!",
                            item, cfg, nextAppt);
                    if (deliverAutonomousEvent(clinic, cfg, p, "AUTO_CITA_2H", subject, msg, nextAppt, report)) {
                        ledger.add(key2h);
                        ledgerDirty = true;
                        report.citasProximasNotificadas++;
                        report.detalleEventos.add("Alerta previa (2h antes) enviada a " + item.nombreCompleto);
                    }
                }
            }

            // 3. Feliz cumpleaños automático hoy
            if (cfg.autoFelizCumpleanos && item.esCumpleanosHoy) {
                String keyBday = "BDAY_" + today.getYear() + "_PAT_" + item.pacienteId;
                if (!ledger.contains(keyBday)) {
                    String subject = compileTemplate(
                            cfg.plantillasAsunto.getOrDefault("CUMPLEANOS", "🎂 ¡Feliz cumpleaños {nombre}! Regalo especial de {negocio}"),
                            item, cfg, null);
                    String msg = compileTemplate(
                            cfg.plantillasMensaje.getOrDefault("CUMPLEANOS",
                                    "¡Feliz cumpleaños, *{nombre}*! 🎂🎉 Todo el equipo de *{negocio}* te desea un gran día. Tienes *20% de descuento* en profilaxis o blanqueamiento con tu cupón *{cupon}*."),
                            item, cfg, null);
                    if (deliverAutonomousEvent(clinic, cfg, p, "AUTO_FELIZ_CUMPLE", subject, msg, null, report)) {
                        ledger.add(keyBday);
                        ledgerDirty = true;
                        report.cumpleanosNotificados++;
                        report.detalleEventos.add("Saludo automático de cumpleaños enviado a " + item.nombreCompleto);
                    }
                }
            }

            // 4. Pagos / Saldos pendientes en Caja (máximo 1 aviso automático por día)
            if (cfg.autoPagosPendientes && item.saldoPendiente != null && item.saldoPendiente.compareTo(BigDecimal.ZERO) > 0) {
                String keyDebt = "DEBT_" + todayKey + "_PAT_" + item.pacienteId;
                if (!ledger.contains(keyDebt)) {
                    String subject = compileTemplate(
                            cfg.plantillasAsunto.getOrDefault("PAGO_PENDIENTE", "💳 Estado de cuenta de tu tratamiento en {negocio}"),
                            item, cfg, null);
                    String msg = compileTemplate(
                            cfg.plantillasMensaje.getOrDefault("PAGO_PENDIENTE",
                                    "Hola *{nombre}* 👋, te saludamos cordialmente de *{negocio}*. Te recordamos tu saldo pendiente de *{monto}* correspondiente a *{servicio}*. ¡Gracias por tu preferencia!"),
                            item, cfg, null);
                    if (deliverAutonomousEvent(clinic, cfg, p, "AUTO_PAGO_PENDIENTE", subject, msg, null, report)) {
                        ledger.add(keyDebt);
                        ledgerDirty = true;
                        report.pagosPendientesNotificados++;
                        report.detalleEventos.add("Recordatorio automático de saldo (" + cfg.simboloMoneda + " " + item.saldoPendiente + ") enviado a " + item.nombreCompleto);
                    }
                }
            }

            // 5. Beneficio automático por ser Cliente Fiel VIP (3+ citas)
            if (cfg.autoClienteFielVip && item.totalCitas >= 3) {
                String keyVip = "VIP_TIER_" + today.getYear() + "_" + today.getMonthValue() + "_PAT_" + item.pacienteId;
                if (!ledger.contains(keyVip)) {
                    String subject = compileTemplate(
                            cfg.plantillasAsunto.getOrDefault("CLIENTE_FIEL", "⭐ Beneficio Preferencial VIP para ti en {negocio}"),
                            item, cfg, null);
                    String msg = compileTemplate(
                            cfg.plantillasMensaje.getOrDefault("CLIENTE_FIEL",
                                    "Hola *{nombre}* 🌟, ¡gracias por tus *{visitas}* visitas en *{negocio}*! Como paciente frecuente tienes activo tu código preferencial *{cupon}* para fluorización o evaluación estética de cortesía."),
                            item, cfg, null);
                    if (deliverAutonomousEvent(clinic, cfg, p, "AUTO_CLIENTE_FIEL", subject, msg, null, report)) {
                        ledger.add(keyVip);
                        ledgerDirty = true;
                        report.detalleEventos.add("Beneficio VIP automático enviado a " + item.nombreCompleto);
                    }
                }
            }
        }

        if (ledgerDirty) {
            persistClinicLedger(clinic.getId(), ledger);
        }

        return report;
    }

    private boolean deliverAutonomousEvent(
            Clinic clinic,
            AutomationConfigDto cfg,
            Patient patient,
            String tipoEvento,
            String subject,
            String message,
            Appointment apptForIcs,
            ReminderSweepReportDto report) {

        boolean portalSaved = false;
        if (patient.getUsuario() != null) {
            notificationRepository.save(new Notification(
                    clinic,
                    patient.getUsuario(),
                    safeTruncate(tipoEvento, 40),
                    safeTruncate(subject, 160),
                    safeTruncate(message, 500)
            ));
            portalSaved = true;
        }

        String correo = (patient.getCorreo() != null && !patient.getCorreo().isBlank())
                ? patient.getCorreo().trim()
                : (patient.getUsuario() != null ? patient.getUsuario().getCorreo() : "");
        String phone = formatPhoneWithLada(patient.getTelefono(), cfg.ladaPais);

        boolean emailSent = false;
        if (cfg.emailAutomaticoActivo && correo != null && !correo.isBlank()) {
            emailSent = sendAutomatedEmail(
                    cfg,
                    correo,
                    subject,
                    message,
                    cfg.nombreNegocio,
                    apptForIcs != null ? apptForIcs.getInicioEn() : null,
                    apptForIcs != null ? apptForIcs.getFinEn() : null,
                    apptForIcs != null ? apptForIcs.getMotivo() : null
            );
            if (emailSent) report.correosExternosEnviados++;
        }

        boolean wppSent = false;
        if (cfg.whatsappAutomaticoActivo && !phone.isBlank()) {
            wppSent = sendAutomatedWhatsApp(cfg, phone, message);
        }

        boolean deliveredAnything = portalSaved || emailSent || wppSent;
        if (deliveredAnything) {
            report.totalNotificacionesEmitidas++;
            String fullName = (patient.getNombres() + " " + (patient.getApellidos() != null ? patient.getApellidos() : "")).trim();
            recordLiveEvent(tipoEvento, fullName, emailSent, wppSent, portalSaved, subject);
        }
        return deliveredAnything;
    }

    private void recordLiveEvent(String tipo, String paciente, boolean emailOk, boolean wppOk, boolean portalOk, String resumen) {
        List<String> canales = new ArrayList<>();
        if (wppOk) canales.add("WhatsApp Auto");
        if (emailOk) canales.add("Correo HTML");
        if (portalOk) canales.add("Portal Paciente");
        if (canales.isEmpty()) canales.add("Preparado");

        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("id", UUID.randomUUID().toString());
        entry.put("fecha", OffsetDateTime.now(LIMA_ZONE).toString());
        entry.put("tipo", tipo);
        entry.put("paciente", paciente);
        entry.put("canales", canales);
        entry.put("resumen", resumen);

        liveDispatchFeed.add(0, entry);
        while (liveDispatchFeed.size() > 35) {
            liveDispatchFeed.remove(liveDispatchFeed.size() - 1);
        }
    }

    // ── Despachadores Reales Sin Intervención Humana (SMTP + Resend + Baileys QR) ──

    private boolean sendAutomatedEmail(
            AutomationConfigDto cfg,
            String toEmail,
            String subject,
            String plainMessage,
            String clinicName,
            OffsetDateTime apptStart,
            OffsetDateTime apptEnd,
            String apptTitle) {

        String html = buildClinicalHtmlEmail(clinicName, cfg.direccion, plainMessage);
        byte[] icsBytes = (apptStart != null && apptEnd != null)
                ? buildIcsCalendarAttachment(
                        apptTitle != null ? ("Cita Dental: " + apptTitle) : ("Cita en " + clinicName),
                        apptStart, apptEnd, plainMessage, cfg.direccion)
                : null;

        // 1. Intentar SMTP directo (ej. Gmail + Contraseña de Aplicación de 16 caracteres)
        if (cfg.smtpUsername != null && !cfg.smtpUsername.isBlank()
                && cfg.smtpAppPassword != null && !cfg.smtpAppPassword.isBlank()) {
            try {
                JavaMailSenderImpl mailSender = new JavaMailSenderImpl();
                mailSender.setHost(cfg.smtpHost != null && !cfg.smtpHost.isBlank() ? cfg.smtpHost : "smtp.gmail.com");
                mailSender.setPort(cfg.smtpPort > 0 ? cfg.smtpPort : 587);
                mailSender.setUsername(cfg.smtpUsername.trim());
                mailSender.setPassword(cfg.smtpAppPassword.replace(" ", "").trim());
                mailSender.setDefaultEncoding("UTF-8");

                Properties props = mailSender.getJavaMailProperties();
                props.put("mail.transport.protocol", "smtp");
                props.put("mail.smtp.auth", "true");
                props.put("mail.smtp.starttls.enable", "true");
                props.put("mail.smtp.connectiontimeout", "6000");
                props.put("mail.smtp.timeout", "8000");

                MimeMessage mimeMessage = mailSender.createMimeMessage();
                MimeMessageHelper helper = new MimeMessageHelper(mimeMessage, icsBytes != null, "UTF-8");
                helper.setFrom(cfg.smtpUsername.trim(), clinicName);
                helper.setTo(toEmail);
                helper.setSubject(subject);
                helper.setText(html, true);
                if (icsBytes != null) {
                    helper.addAttachment("Cita_Coronyx.ics", new ByteArrayResource(icsBytes), "text/calendar");
                }
                mailSender.send(mimeMessage);
                return true;
            } catch (Exception ex) {
                log.warn("[Auto-SMTP] Error enviando correo a {}: {}", toEmail, ex.getMessage());
            }
        }

        // 2. Alternativa Cloud Resend API si está configurada
        if (resendApiKey != null && !resendApiKey.isBlank()) {
            try {
                Map<String, Object> body = Map.of(
                        "from", resendFrom,
                        "to", List.of(toEmail),
                        "subject", subject,
                        "html", html
                );
                HttpRequest request = HttpRequest.newBuilder()
                        .uri(URI.create("https://api.resend.com/emails"))
                        .timeout(Duration.ofSeconds(8))
                        .header("Authorization", "Bearer " + resendApiKey.trim())
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(body)))
                        .build();
                HttpResponse<String> res = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
                return res.statusCode() >= 200 && res.statusCode() < 300;
            } catch (Exception e) {
                log.warn("[Auto-Resend] Error enviando email externo: {}", e.getMessage());
            }
        }
        return false;
    }

    private boolean sendAutomatedWhatsApp(AutomationConfigDto cfg, String phone, String message) {
        // 1. Puente local/Railway de WhatsApp QR (whatsapp-service en puerto 8092)
        if (cfg.whatsappGatewayUrl != null && !cfg.whatsappGatewayUrl.isBlank()) {
            try {
                Map<String, String> payload = Map.of("phone", phone, "message", message);
                HttpRequest req = HttpRequest.newBuilder()
                        .uri(URI.create(cfg.whatsappGatewayUrl.replaceAll("/+$", "") + "/send"))
                        .timeout(Duration.ofSeconds(8))
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(payload)))
                        .build();
                HttpResponse<String> res = httpClient.send(req, HttpResponse.BodyHandlers.ofString());
                if (res.statusCode() >= 200 && res.statusCode() < 300) {
                    return true;
                }
            } catch (Exception ignored) {
                // Si el microservicio QR no está levantado, intenta CallMeBot si existe API key
            }
        }

        // 2. Alternativa CallMeBot gratuita
        if (cfg.callMeBotApiKey != null && !cfg.callMeBotApiKey.isBlank()) {
            try {
                String url = "https://api.callmebot.com/whatsapp.php?phone="
                        + URLEncoder.encode(phone, StandardCharsets.UTF_8)
                        + "&text=" + URLEncoder.encode(message, StandardCharsets.UTF_8)
                        + "&apikey=" + URLEncoder.encode(cfg.callMeBotApiKey.trim(), StandardCharsets.UTF_8);
                HttpRequest req = HttpRequest.newBuilder()
                        .uri(URI.create(url))
                        .timeout(Duration.ofSeconds(8))
                        .GET()
                        .build();
                HttpResponse<String> res = httpClient.send(req, HttpResponse.BodyHandlers.ofString());
                return res.statusCode() >= 200 && res.statusCode() < 300;
            } catch (Exception e) {
                log.warn("No se pudo enviar WhatsApp vía CallMeBot: {}", e.getMessage());
            }
        }
        return false;
    }

    @Transactional(readOnly = true)
    public List<NotificationDto> getClinicDispatchHistory(UserPrincipal principal) {
        Long clinicaId = resolveClinicId(principal);
        return notificationRepository.findRecentByClinicaId(clinicaId, PageRequest.of(0, 40))
                .stream()
                .map(n -> {
                    NotificationDto dto = new NotificationDto();
                    dto.setId(String.valueOf(n.getId()));
                    dto.setTipoEvento(n.getTipoEvento());
                    dto.setTitulo(n.getTitulo());
                    dto.setCuerpoMensaje(n.getCuerpoMensaje());
                    dto.setEstado(n.getEstado());
                    dto.setFechaCreacion(n.getFechaCreacion());
                    dto.setFechaLectura(n.getFechaLectura());
                    return dto;
                })
                .toList();
    }

    // ── Compilador de Variables Dinámicas en Servidor ────────────────────────────

    private String compileTemplate(String template, PatientCrmSummaryDto item, AutomationConfigDto cfg, Appointment appt) {
        String firstName = item.nombres != null && !item.nombres.isBlank()
                ? item.nombres.trim().split("\\s+")[0]
                : "Paciente";
        String servicio = appt != null && appt.getMotivo() != null
                ? appt.getMotivo()
                : (item.proximaCitaMotivo != null ? item.proximaCitaMotivo
                : (item.conceptoPendiente != null ? item.conceptoPendiente : "Consulta Odontológica"));
        String doctor = appt != null
                ? formatDoctorName(appt.getOdontologo())
                : (item.proximaCitaDoctor != null ? item.proximaCitaDoctor : "Especialista Coronyx");
        OffsetDateTime targetStart = appt != null ? appt.getInicioEn() : item.proximaCitaInicio;
        String fecha = targetStart != null ? fmtDate(targetStart) : "próxima fecha";
        String hora = targetStart != null ? fmtTime(targetStart) : "horario acordado";
        BigDecimal saldo = item.saldoPendiente != null ? item.saldoPendiente : BigDecimal.ZERO;
        String monto = (cfg.simboloMoneda != null ? cfg.simboloMoneda : "S/") + " " + String.format(Locale.US, "%.2f", saldo);
        String dniDigits = item.numeroDocumento != null ? item.numeroDocumento.replaceAll("\\D", "") : "2026";
        String suffix = dniDigits.length() >= 4 ? dniDigits.substring(dniDigits.length() - 4) : "2026";
        String cupon = "CORONYX-" + suffix;

        return template
                .replace("{cliente}", item.nombreCompleto)
                .replace("{paciente}", item.nombreCompleto)
                .replace("{nombre}", firstName)
                .replace("{servicio}", servicio)
                .replace("{doctor}", doctor)
                .replace("{fecha}", fecha)
                .replace("{hora}", hora)
                .replace("{negocio}", cfg.nombreNegocio != null ? cfg.nombreNegocio : "Coronyx Dental")
                .replace("{clinica}", cfg.nombreNegocio != null ? cfg.nombreNegocio : "Coronyx Dental")
                .replace("{direccion}", cfg.direccion != null ? cfg.direccion : "Sede Central")
                .replace("{monto}", monto)
                .replace("{cupon}", cupon)
                .replace("{visitas}", String.valueOf(Math.max(item.totalCitas, 1)));
    }

    private String buildClinicalHtmlEmail(String clinicName, String address, String rawMessage) {
        String formatted = escapeHtml(rawMessage)
                .replaceAll("\\*([^*\\n]+)\\*", "<strong>$1</strong>");
        return "<div style='font-family:Inter,Segoe UI,Arial,sans-serif;max-width:580px;margin:0 auto;background:#ffffff;border:1px solid #e2e8f0;border-radius:20px;overflow:hidden;box-shadow:0 8px 24px rgba(15,23,42,0.06)'>"
                + "<div style='background:linear-gradient(135deg,#0f172a,#0d9488);padding:26px 28px;color:#ffffff'>"
                + "<div style='font-size:11px;text-transform:uppercase;letter-spacing:1.2px;opacity:0.85;margin-bottom:4px'>Notificación Automática Oficial</div>"
                + "<h2 style='margin:0;font-size:20px;font-weight:700'>" + escapeHtml(clinicName) + "</h2>"
                + "<p style='margin:6px 0 0;font-size:12px;opacity:0.85'>📍 " + escapeHtml(address != null ? address : "") + "</p>"
                + "</div>"
                + "<div style='padding:28px;color:#1e293b;font-size:14px;line-height:1.7;white-space:pre-line'>"
                + formatted
                + "</div>"
                + "<div style='background:#f8fafc;padding:16px 28px;font-size:11px;color:#64748b;border-top:1px solid #e2e8f0'>"
                + "Mensaje generado automáticamente por el motor inteligente 24/7 de " + escapeHtml(clinicName) + "."
                + "</div></div>";
    }

    private byte[] buildIcsCalendarAttachment(String title, OffsetDateTime start, OffsetDateTime end, String desc, String location) {
        DateTimeFormatter icsFmt = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'").withZone(ZoneOffset.UTC);
        String ics = String.join("\r\n",
                "BEGIN:VCALENDAR",
                "VERSION:2.0",
                "PRODID:-//Coronyx Dental Auto Engine//ES",
                "METHOD:PUBLISH",
                "BEGIN:VEVENT",
                "UID:coronyx-auto-" + UUID.randomUUID() + "@coronyx.pe",
                "DTSTAMP:" + icsFmt.format(Instant.now()),
                "DTSTART:" + icsFmt.format(start.toInstant()),
                "DTEND:" + icsFmt.format(end.toInstant()),
                "SUMMARY:" + title.replace("\n", " "),
                "DESCRIPTION:" + desc.replace("\n", "\\n"),
                "LOCATION:" + (location != null ? location.replace("\n", " ") : "Coronyx Dental"),
                "STATUS:CONFIRMED",
                "BEGIN:VALARM",
                "TRIGGER:-PT2H",
                "ACTION:DISPLAY",
                "DESCRIPTION:Recordatorio de cita dental",
                "END:VALARM",
                "END:VEVENT",
                "END:VCALENDAR"
        );
        return ics.getBytes(StandardCharsets.UTF_8);
    }

    private String fmtDate(OffsetDateTime odt) {
        return odt.atZoneSameInstant(LIMA_ZONE).format(DateTimeFormatter.ofPattern("d MMM yyyy", ES_PE));
    }

    private String fmtTime(OffsetDateTime odt) {
        return odt.atZoneSameInstant(LIMA_ZONE).format(DateTimeFormatter.ofPattern("hh:mm a", ES_PE));
    }

    private String formatDoctorName(ClinicUser odontologo) {
        if (odontologo == null || odontologo.getUsuario() == null) return "Especialista Coronyx";
        User u = odontologo.getUsuario();
        String full = ((u.getNombres() != null ? u.getNombres() : "") + " " +
                (u.getApellidos() != null ? u.getApellidos() : "")).trim();
        return full.isEmpty() ? "Especialista Coronyx" : "Dr(a). " + full;
    }

    private String formatPhoneWithLada(String raw, String lada) {
        if (raw == null) return "";
        String digits = raw.replaceAll("\\D", "");
        if (digits.isEmpty()) return "";
        String cleanLada = (lada != null && !lada.isBlank()) ? lada.replaceAll("\\D", "") : "51";
        if (digits.length() == 9 && "51".equals(cleanLada)) return "51" + digits;
        if (!digits.startsWith(cleanLada) && digits.length() <= 10) return cleanLada + digits;
        return digits;
    }

    private String safeTruncate(String s, int max) {
        if (s == null) return "";
        return s.length() <= max ? s : s.substring(0, max - 1) + "…";
    }

    private String escapeHtml(String s) {
        if (s == null) return "";
        return s.replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;");
    }
}
