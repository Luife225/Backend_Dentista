package pe.edu.utp.coronyx.backend.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Size;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import pe.edu.utp.coronyx.backend.dto.PatientDto;
import pe.edu.utp.coronyx.backend.dto.SlotDto;
import pe.edu.utp.coronyx.backend.model.ClinicUser;
import pe.edu.utp.coronyx.backend.repository.ClinicUserRepository;
import pe.edu.utp.coronyx.backend.security.UserPrincipal;
import pe.edu.utp.coronyx.backend.service.AvailabilityService;
import pe.edu.utp.coronyx.backend.service.PatientService;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.text.Normalizer;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Gatekeeper seguro para el Modo Llamada y Razonamiento Autónomo de CoroVoz.
 * Incluye Guardia Estricta de Dominio CORONYX y Pool TTS multi-modelo con voz única ("Aoede").
 */
@RestController
@RequestMapping("/api/v1/corovoz/live")
public class CoroVozLiveController {

    private static final ZoneId LIMA_ZONE = ZoneId.of("America/Lima");
    private static final Set<String> ALLOWED_ROLES = Set.of("ODONTOLOGO", "RECEPCIONISTA", "ADMIN_CLINICA");
    private static final List<String> FALLBACK_REASON_MODELS = List.of(
            "gemini-3.5-flash-lite",
            "gemini-3.1-flash-lite",
            "gemini-3.5-flash"
    );
    private static final List<String> TTS_MODEL_POOL = List.of(
            "gemini-3.1-flash-tts-preview",
            "gemini-2.5-flash-preview-tts",
            "gemini-3.8-flash-lite-tts",
            "gemini-3.8-flash-tts"
    );
    private static final Pattern RATE_PATTERN = Pattern.compile("rate\\s*=\\s*(\\d+)", Pattern.CASE_INSENSITIVE);
    private static final Pattern OFF_TOPIC_PATTERN = Pattern.compile(
            "\\b(comida|ceviche|lomo saltado|aji de gallina|pollo a la brasa|gastronomia|cocinar|receta de cocina|futbol|mundial|champions|messi|cristiano|politica|presidente|congreso|elecciones|bitcoin|criptomoneda|pelicula|netflix|anime|horoscopo|astrologia|chiste)\\b"
    );
    private static final Pattern DOMAIN_RESCUE_PATTERN = Pattern.compile(
            "\\b(coronyx|cita|agenda|paciente|odontograma|diente|muela|caries|alergia|clinica|odontologo|doctor|inventario|caja|horario|usuario|radiografia|teleconsulta|soporte|incidencia|ticket|pantalla|modulo|pestana|boton)\\b"
    );

    private final PatientService patientService;
    private final ClinicUserRepository clinicUserRepository;
    private final AvailabilityService availabilityService;
    private final ObjectMapper json = new ObjectMapper();
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    private final ConcurrentHashMap<String, AtomicInteger> dailySessions = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Long> ttsCooldownUntilMs = new ConcurrentHashMap<>();
    private final AtomicInteger ttsCursor = new AtomicInteger(0);

    private final Map<String, String> ttsAudioCache = Collections.synchronizedMap(
            new LinkedHashMap<>(36, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, String> eldest) {
                    return size() > 30;
                }
            }
    );
    private volatile String cachedResolvedGeminiKey = null;

    @Value("${coronyx.corovoz.gemini-api-key:}")
    private String configuredGeminiKey = "";

    @Value("${coronyx.corovoz.reason-model:gemini-3.5-flash-lite}")
    private String configuredReasonModel = "gemini-3.5-flash-lite";

    @Value("${coronyx.corovoz.tts-model:gemini-3.8-flash-tts}")
    private String configuredTtsModel = "gemini-3.8-flash-tts";

    @Value("${coronyx.corovoz.live-voice:Aoede}")
    private String configuredVoiceName = "Aoede";

    @Value("${coronyx.corovoz.live-daily-limit:120}")
    private int dailySessionLimit = 120;

    public CoroVozLiveController(PatientService patientService,
                                 ClinicUserRepository clinicUserRepository,
                                 AvailabilityService availabilityService) {
        this.patientService = patientService;
        this.clinicUserRepository = clinicUserRepository;
        this.availabilityService = availabilityService;
    }

    public record LiveSessionResponse(
            String provider,
            String wsUrl,
            String liveModel,
            String voiceName,
            String userFirstName,
            String fullName,
            String role,
            String clinicName,
            String todayLima,
            int remainingDailySessions
    ) {}

    public record ReasonTurnItem(@Size(max = 20) String role, @Size(max = 500) String text) {}
    public record ScreenControlDto(@Size(max = 80) String targetId, @Size(max = 90) String label, @Size(max = 20) String kind, boolean disabled) {}

    public record AutonomousReasonRequest(
            @Size(max = 600) String message,
            @Size(max = 1_400_000) String audioWavBase64,
            @Size(max = 120) String currentRoute,
            @Size(max = 100) String activePatientName,
            @Size(max = 8) List<@Size(max = 100) String> screenHeadings,
            @Size(max = 45) List<ScreenControlDto> screenControls,
            @Size(max = 8) List<@Size(max = 100) String> screenFacts,
            @Size(max = 10) List<ReasonTurnItem> history
    ) {}

    public record PlannedUiAction(String type, String targetId, String route, String value, String caption) {}
    public record AutonomousReasonResponse(
            boolean usedLlm,
            String userTranscript,
            String reply,
            List<PlannedUiAction> actions,
            String audioWavBase64
    ) {}

    public record SpeakRequest(@Size(max = 500) String text) {}
    public record SpeakResponse(String audioWavBase64) {}

    public record AppointmentOptionsRequest(
            @Size(max = 100) String patientQuery,
            @Size(max = 100) String doctorQuery,
            @Size(max = 30) String dentistId,
            @Size(max = 20) String date
    ) {}

    public record OptionItem(String id, String name, String hint) {}
    public record SlotOption(String time, String endTime) {}

    public record AppointmentOptionsResponse(
            List<OptionItem> patients,
            List<OptionItem> doctors,
            List<SlotOption> availableSlots,
            String resolvedDate,
            String todayLima
    ) {}

    @PostMapping("/session")
    public LiveSessionResponse createLiveSession(@AuthenticationPrincipal UserPrincipal principal) {
        authorize(principal);
        LocalDate today = LocalDate.now(LIMA_ZONE);
        String todaySuffix = ":" + today;
        if (dailySessions.size() > 64) {
            dailySessions.keySet().removeIf(k -> !k.endsWith(todaySuffix));
        }
        String quotaKey = principal.getUserId() + todaySuffix;
        int used = dailySessions.computeIfAbsent(quotaKey, k -> new AtomicInteger(0)).incrementAndGet();
        if (used > dailySessionLimit) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS,
                    "Alcanzaste el límite diario de sesiones en vivo (" + dailySessionLimit + "). Se restablece mañana.");
        }

        String fullName = principal.getUser() != null
                ? ((Optional.ofNullable(principal.getUser().getNombres()).orElse("") + " "
                + Optional.ofNullable(principal.getUser().getApellidos()).orElse("")).trim())
                : "Usuario";
        String firstName = fullName.isBlank() ? "hola" : fullName.split("\\s+")[0];
        String clinicName = principal.getClinic() != null && principal.getClinic().getNombre() != null
                ? principal.getClinic().getNombre()
                : "Coronyx Dental";

        String apiKey = resolveGeminiKey();
        int remaining = Math.max(0, dailySessionLimit - used);
        return new LiveSessionResponse(
                apiKey.isBlank() ? "local-guided" : "gemini",
                "",
                configuredReasonModel,
                configuredVoiceName,
                firstName,
                fullName,
                principal.getRol(),
                clinicName,
                today.toString(),
                remaining
        );
    }

    @PostMapping("/speak")
    public SpeakResponse synthesizeVoice(@Valid @RequestBody SpeakRequest req,
                                         @AuthenticationPrincipal UserPrincipal principal) {
        authorize(principal);
        String apiKey = resolveGeminiKey();
        if (apiKey.isBlank() || req == null || req.text() == null || req.text().isBlank()) {
            return new SpeakResponse("");
        }
        return new SpeakResponse(synthesizeGeminiWavBase64(apiKey, req.text().trim()));
    }

    @PostMapping("/reason")
    public AutonomousReasonResponse reasonOverScreen(
            @Valid @RequestBody AutonomousReasonRequest req,
            @AuthenticationPrincipal UserPrincipal principal) {
        authorize(principal);
        String apiKey = resolveGeminiKey();
        boolean hasText = req != null && req.message() != null && !req.message().isBlank();
        boolean hasAudio = req != null && req.audioWavBase64() != null && !req.audioWavBase64().isBlank();
        if (apiKey.isBlank() || (!hasText && !hasAudio)) {
            return new AutonomousReasonResponse(false, "", "", List.of(), "");
        }

        // Filtro rápido determinista cuando llega texto claramente ajeno a CORONYX
        if (hasText && isClearlyOffTopic(req.message())) {
            String politeReject = offTopicRedirectReply();
            String wav = synthesizeGeminiWavBase64(apiKey, politeReject);
            return new AutonomousReasonResponse(true, req.message().trim(), politeReject, List.of(), wav);
        }

        String firstName = principal.getUser() != null && principal.getUser().getNombres() != null
                ? principal.getUser().getNombres().trim().split("\\s+")[0]
                : "Usuario";
        String clinicName = principal.getClinic() != null && principal.getClinic().getNombre() != null
                ? principal.getClinic().getNombre()
                : "Coronyx Dental";

        StringBuilder controlsSummary = new StringBuilder();
        if (req.screenControls() != null) {
            for (ScreenControlDto c : req.screenControls()) {
                if (c.disabled()) continue;
                controlsSummary.append("- targetId=\"").append(c.targetId())
                        .append("\" [").append(c.kind()).append("]: \"").append(c.label()).append("\"\n");
            }
        }

        StringBuilder historySummary = new StringBuilder();
        if (req.history() != null) {
            for (ReasonTurnItem h : req.history()) {
                historySummary.append(h.role()).append(": ").append(h.text()).append("\n");
            }
        }

        String systemContext = """
                Eres CoroVoz, la asistente virtual de voz exclusiva de la plataforma odontológica CORONYX Dental en "%s".
                Hablas siempre en femenino ("estoy lista", " soy tu asistente") con %s (rol activo: %s, fecha hoy Lima: %s).
                Ruta actual: %s
                Paciente visible en pantalla: %s
                Encabezados visibles: %s
                Datos visibles en tarjetas: %s
                Controles interactivos reales disponibles en pantalla (targetId):
                %s
                Historial reciente de la llamada:
                %s
                %s

                GUARDIA ESTRICTA DE DOMINIO (OBLIGATORIA):
                1. SOLO puedes hablar y responder sobre: funcionalidades, módulos, pantallas, botones y flujos de CORONYX Dental (Dashboard, Agenda, Citas, Pacientes, Historia Clínica, Odontograma, Radiografías IA, Teleodontología, Inventario, Caja, Configuración de usuarios/horarios y Mesa de Ayuda), además de saludos o confirmaciones breves dentro de la sesión.
                2. PROHIBIDO OPINAR O RESPONDER SOBRE TEMAS AJENOS: si el usuario pregunta por comida/gastronomía (ej. comida peruana, recetas), deportes, política, películas, chistes ajenos, tareas escolares, programación externa o cultura general, pon `"inScope": false`, `"actions": []` y en `"reply"` declina con amabilidad en 1 sola oración sin opinar del tema externo, invitándolo a continuar en CORONYX.

                REGLAS DE AUTONOMÍA EN CORONYX:
                3. Si recibiste audio del usuario, escribe en `"userTranscript"` lo que dijo en español (si solo hubo ruido o silencio sin palabras claras, devuelve `"userTranscript": ""` y `"reply": ""`).
                4. Si el usuario es nuevo o pide explicación del sistema/pantalla, guíalo con naturalidad señalando con `{"type":"highlight","targetId":"...","caption":"..."}` el apartado de su rol (%s).
                5. Si pide abrir un módulo, pestaña (ej. Odontograma, Radiografías, Historia clínica, Horarios, Usuarios) o botón visible, usa `{"type":"click","targetId":"...","caption":"..."}` con el targetId exacto.
                6. Si quiere agendar o programar una cita, devuelve `{"type":"open_appointment","caption":"Abriendo asistente de cita"}`.
                7. Responde ÚNICAMENTE con JSON válido:
                {
                  "inScope": true,
                  "userTranscript": "transcripción exacta",
                  "reply": "respuesta hablada natural y breve en español (1 a 3 oraciones)",
                  "actions": [
                    { "type": "click", "targetId": "...", "caption": "..." }
                  ]
                }
                """.formatted(
                clinicName,
                firstName,
                principal.getRol(),
                LocalDate.now(LIMA_ZONE),
                Optional.ofNullable(req.currentRoute()).orElse("/app/dashboard"),
                Optional.ofNullable(req.activePatientName()).orElse("Ninguno"),
                req.screenHeadings() != null ? String.join(" | ", req.screenHeadings()) : "",
                req.screenFacts() != null ? String.join(" | ", req.screenFacts()) : "",
                controlsSummary,
                historySummary,
                hasText ? ("Mensaje del usuario: \"" + req.message() + "\"") : "Escucha el audio adjunto del usuario y respóndele.",
                principal.getRol()
        );

        List<Map<String, Object>> parts = new ArrayList<>();
        parts.add(Map.of("text", systemContext));
        if (hasAudio) {
            parts.add(Map.of("inlineData", Map.of(
                    "mimeType", "audio/wav",
                    "data", req.audioWavBase64()
            )));
        }

        List<String> candidateModels = new ArrayList<>();
        if (configuredReasonModel != null && !configuredReasonModel.isBlank()) {
            candidateModels.add(configuredReasonModel.replaceFirst("^models/", ""));
        }
        for (String fb : FALLBACK_REASON_MODELS) {
            if (!candidateModels.contains(fb)) candidateModels.add(fb);
        }

        for (String modelName : candidateModels) {
            try {
                Map<String, Object> body = Map.of(
                        "contents", List.of(Map.of("role", "user", "parts", parts)),
                        "generationConfig", Map.of(
                                "responseMimeType", "application/json",
                                "temperature", 0.25
                        )
                );
                HttpRequest httpReq = HttpRequest.newBuilder(URI.create(
                                "https://generativelanguage.googleapis.com/v1beta/models/"
                                        + URLEncoder.encode(modelName, StandardCharsets.UTF_8)
                                        + ":generateContent?key="
                                        + URLEncoder.encode(apiKey, StandardCharsets.UTF_8)))
                        .timeout(Duration.ofSeconds(12))
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body)))
                        .build();
                HttpResponse<String> res = http.send(httpReq, HttpResponse.BodyHandlers.ofString());
                if (res.statusCode() >= 200 && res.statusCode() < 300) {
                    JsonNode root = json.readTree(res.body());
                    String rawJson = root.path("candidates").path(0).path("content").path("parts").path(0).path("text").asText("");
                    if (!rawJson.isBlank()) {
                        JsonNode parsed = json.readTree(rawJson);
                        String transcript = parsed.path("userTranscript").asText(hasText ? req.message() : "").trim();
                        boolean inScope = parsed.path("inScope").asBoolean(true);
                        String reply = parsed.path("reply").asText("").trim();

                        if (hasAudio && transcript.isBlank() && reply.isBlank()) {
                            return new AutonomousReasonResponse(true, "", "", List.of(), "");
                        }

                        if (!inScope || isClearlyOffTopic(transcript)) {
                            String reject = offTopicRedirectReply();
                            String ttsWav = synthesizeGeminiWavBase64(apiKey, reject);
                            return new AutonomousReasonResponse(true, transcript, reject, List.of(), ttsWav);
                        }

                        List<PlannedUiAction> actions = new ArrayList<>();
                        if (parsed.path("actions").isArray()) {
                            for (JsonNode act : parsed.path("actions")) {
                                actions.add(new PlannedUiAction(
                                        act.path("type").asText("highlight"),
                                        act.path("targetId").asText(""),
                                        act.path("route").asText(""),
                                        act.path("value").asText(""),
                                        act.path("caption").asText("")
                                ));
                            }
                        }

                        if (!reply.isBlank()) {
                            String ttsWav = synthesizeGeminiWavBase64(apiKey, reply);
                            return new AutonomousReasonResponse(true, transcript, reply, actions, ttsWav);
                        }
                    }
                }
            } catch (Exception ignored) {
                // Probar siguiente modelo candidato
            }
        }
        return new AutonomousReasonResponse(false, "", "", List.of(), "");
    }

    @PostMapping("/appointment-options")
    public AppointmentOptionsResponse lookupAppointmentOptions(
            @Valid @RequestBody(required = false) AppointmentOptionsRequest body,
            @AuthenticationPrincipal UserPrincipal principal) {
        authorize(principal);
        AppointmentOptionsRequest req = body != null ? body : new AppointmentOptionsRequest(null, null, null, null);
        LocalDate today = LocalDate.now(LIMA_ZONE);

        String pTerm = normalize(req.patientQuery());
        List<PatientDto> allPatients = patientService.getAllPatients(principal);
        List<OptionItem> matchedPatients = allPatients.stream()
                .filter(p -> pTerm.isBlank() || matchesTerms(
                        (Optional.ofNullable(p.getNombres()).orElse("") + " "
                                + Optional.ofNullable(p.getApellidos()).orElse("") + " "
                                + Optional.ofNullable(p.getNumeroDocumento()).orElse("")),
                        pTerm))
                .limit(8)
                .map(p -> new OptionItem(
                        p.getId(),
                        (Optional.ofNullable(p.getNombres()).orElse("") + " " + Optional.ofNullable(p.getApellidos()).orElse("")).trim(),
                        maskDoc(p.getNumeroDocumento())
                ))
                .toList();

        String dTerm = normalize(req.doctorQuery());
        List<ClinicUser> memberships = clinicUserRepository.findByClinicaId(principal.getClinicaId());
        List<OptionItem> matchedDoctors = memberships.stream()
                .filter(cu -> "ACTIVO".equalsIgnoreCase(cu.getEstado()))
                .filter(cu -> cu.getRol() != null && "ODONTOLOGO".equalsIgnoreCase(cu.getRol().getCodigo()))
                .filter(cu -> cu.getUsuario() != null)
                .filter(cu -> dTerm.isBlank() || matchesTerms(
                        cu.getUsuario().getNombres() + " " + cu.getUsuario().getApellidos(), dTerm))
                .limit(8)
                .map(cu -> new OptionItem(
                        String.valueOf(cu.getId()),
                        ("Dr(a). " + Optional.ofNullable(cu.getUsuario().getNombres()).orElse("") + " "
                                + Optional.ofNullable(cu.getUsuario().getApellidos()).orElse("")).trim(),
                        cu.getUsuario().getCorreo()
                ))
                .toList();

        if (matchedDoctors.isEmpty() && "ODONTOLOGO".equals(principal.getRol()) && principal.getUsuarioClinicaId() != null) {
            String selfName = principal.getUser() != null
                    ? ("Dr(a). " + Optional.ofNullable(principal.getUser().getNombres()).orElse("") + " "
                    + Optional.ofNullable(principal.getUser().getApellidos()).orElse("")).trim()
                    : "Odontólogo";
            matchedDoctors = List.of(new OptionItem(String.valueOf(principal.getUsuarioClinicaId()), selfName, ""));
        }

        String resolvedDentistId = (req.dentistId() != null && !req.dentistId().isBlank())
                ? req.dentistId().trim()
                : (matchedDoctors.size() == 1 ? matchedDoctors.getFirst().id() : null);

        LocalDate targetDate = parseTargetDate(req.date(), today);
        List<SlotOption> slots = List.of();
        if (resolvedDentistId != null && resolvedDentistId.matches("\\d+") && targetDate != null && !targetDate.isBefore(today)) {
            try {
                List<SlotDto> rawSlots = availabilityService.getAvailableSlots(Long.parseLong(resolvedDentistId), targetDate, principal);
                slots = rawSlots.stream()
                        .filter(SlotDto::isDisponible)
                        .map(s -> new SlotOption(extractHm(s.getInicio()), extractHm(s.getFin())))
                        .filter(s -> !s.time().isBlank())
                        .limit(12)
                        .toList();
            } catch (Exception ignored) {
                slots = List.of();
            }
        }

        return new AppointmentOptionsResponse(
                matchedPatients,
                matchedDoctors,
                slots,
                targetDate != null ? targetDate.toString() : null,
                today.toString()
        );
    }

    public static boolean isClearlyOffTopic(String rawText) {
        if (rawText == null || rawText.isBlank()) return false;
        String norm = normalize(rawText);
        if (DOMAIN_RESCUE_PATTERN.matcher(norm).find()) return false;
        return OFF_TOPIC_PATTERN.matcher(norm).find();
    }

    private static String offTopicRedirectReply() {
        return "Solo estoy entrenada para asistirte dentro del sistema CORONYX Dental; dime qué pantalla revisamos o si deseas agendar una cita.";
    }

    /**
     * Garantiza una única voz femenina consistente ("Aoede"):
     * 1) Caché LRU en memoria para respuestas frecuentes (0 ms, 0 cuota).
     * 2) Rotación automática entre los 4 modelos TTS habilitados en la cuenta, saltando modelos en cooldown 429.
     * 3) Conversión automática de PCM L16 crudo a RIFF WAV estándar para reproducción uniforme en el navegador.
     */
    private String synthesizeGeminiWavBase64(String apiKey, String text) {
        String cacheKey = configuredVoiceName + ":" + normalize(text);
        String cached = ttsAudioCache.get(cacheKey);
        if (cached != null && !cached.isBlank()) {
            return cached;
        }

        List<String> pool = new ArrayList<>();
        if (configuredTtsModel != null && !configuredTtsModel.isBlank()) {
            pool.add(configuredTtsModel.replaceFirst("^models/", ""));
        }
        for (String m : TTS_MODEL_POOL) {
            if (!pool.contains(m)) pool.add(m);
        }

        int startIdx = Math.floorMod(ttsCursor.getAndIncrement(), pool.size());
        long now = System.currentTimeMillis();

        for (int i = 0; i < pool.size(); i++) {
            String modelName = pool.get((startIdx + i) % pool.size());
            long cooldownUntil = ttsCooldownUntilMs.getOrDefault(modelName, 0L);
            if (cooldownUntil > now) {
                continue;
            }
            String wav = callSingleTtsModel(apiKey, modelName, text);
            if (!wav.isBlank()) {
                ttsAudioCache.put(cacheKey, wav);
                return wav;
            }
        }
        return "";
    }

    private String callSingleTtsModel(String apiKey, String modelName, String text) {
        try {
            Map<String, Object> body = Map.of(
                    "contents", List.of(Map.of("parts", List.of(Map.of("text", text)))),
                    "generationConfig", Map.of(
                            "responseModalities", List.of("AUDIO"),
                            "speechConfig", Map.of(
                                    "voiceConfig", Map.of(
                                            "prebuiltVoiceConfig", Map.of("voiceName", configuredVoiceName)
                                    )
                            )
                    )
            );
            HttpRequest req = HttpRequest.newBuilder(URI.create(
                            "https://generativelanguage.googleapis.com/v1beta/models/"
                                    + URLEncoder.encode(modelName, StandardCharsets.UTF_8)
                                    + ":generateContent?key="
                                    + URLEncoder.encode(apiKey, StandardCharsets.UTF_8)))
                    .timeout(Duration.ofSeconds(10))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body)))
                    .build();
            HttpResponse<String> res = http.send(req, HttpResponse.BodyHandlers.ofString());
            if (res.statusCode() == 429 || res.statusCode() >= 500) {
                ttsCooldownUntilMs.put(modelName, System.currentTimeMillis() + 180_000L);
                return "";
            }
            if (res.statusCode() >= 200 && res.statusCode() < 300) {
                JsonNode inline = json.readTree(res.body())
                        .path("candidates").path(0).path("content").path("parts").path(0).path("inlineData");
                String b64 = inline.path("data").asText("");
                String mime = inline.path("mimeType").asText("audio/wav");
                if (!b64.isBlank()) {
                    byte[] raw = Base64.getDecoder().decode(b64);
                    byte[] wav = ensureRiffWav(raw, mime);
                    return Base64.getEncoder().encodeToString(wav);
                }
            }
        } catch (Exception ignored) {
            ttsCooldownUntilMs.put(modelName, System.currentTimeMillis() + 180_000L);
        }
        return "";
    }

    public static byte[] ensureRiffWav(byte[] audioBytes, String mimeType) {
        if (audioBytes == null || audioBytes.length == 0) return new byte[0];
        if (audioBytes.length >= 12
                && audioBytes[0] == 'R' && audioBytes[1] == 'I' && audioBytes[2] == 'F' && audioBytes[3] == 'F'
                && audioBytes[8] == 'W' && audioBytes[9] == 'A' && audioBytes[10] == 'V' && audioBytes[11] == 'E') {
            return audioBytes;
        }
        int sampleRate = 24000;
        if (mimeType != null) {
            Matcher m = RATE_PATTERN.matcher(mimeType);
            if (m.find()) {
                try {
                    sampleRate = Integer.parseInt(m.group(1));
                } catch (NumberFormatException ignored) {
                }
            }
        }
        int dataLen = audioBytes.length - (audioBytes.length % 2);
        int byteRate = sampleRate * 2;
        ByteBuffer header = ByteBuffer.allocate(44 + dataLen).order(ByteOrder.LITTLE_ENDIAN);
        header.put(new byte[]{'R', 'I', 'F', 'F'});
        header.putInt(36 + dataLen);
        header.put(new byte[]{'W', 'A', 'V', 'E'});
        header.put(new byte[]{'f', 'm', 't', ' '});
        header.putInt(16);
        header.putShort((short) 1); // PCM
        header.putShort((short) 1); // Mono
        header.putInt(sampleRate);
        header.putInt(byteRate);
        header.putShort((short) 2); // Block align
        header.putShort((short) 16); // Bits per sample
        header.put(new byte[]{'d', 'a', 't', 'a'});
        header.putInt(dataLen);
        header.put(audioBytes, 0, dataLen);
        return header.array();
    }

    private String resolveGeminiKey() {
        if (configuredGeminiKey != null && !configuredGeminiKey.isBlank()) {
            return configuredGeminiKey.trim();
        }
        String memo = cachedResolvedGeminiKey;
        if (memo != null) {
            return memo;
        }
        String env = System.getenv("GEMINI_API_KEY");
        if (env != null && !env.isBlank()) {
            cachedResolvedGeminiKey = env.trim();
            return cachedResolvedGeminiKey;
        }
        for (Path candidate : List.of(Path.of(".env"), Path.of("Backend_Dentista", ".env"))) {
            try {
                if (Files.isRegularFile(candidate)) {
                    for (String line : Files.readAllLines(candidate, StandardCharsets.UTF_8)) {
                        String trimmed = line.trim();
                        if (trimmed.startsWith("GEMINI_API_KEY=")) {
                            String val = trimmed.substring("GEMINI_API_KEY=".length()).trim()
                                    .replaceAll("^[\"']|[\"']$", "");
                            if (!val.isBlank()) {
                                cachedResolvedGeminiKey = val;
                                return val;
                            }
                        }
                    }
                }
            } catch (Exception ignored) {
            }
        }
        cachedResolvedGeminiKey = "";
        return "";
    }

    private LocalDate parseTargetDate(String raw, LocalDate today) {
        if (raw == null || raw.isBlank()) return null;
        String clean = normalize(raw);
        if ("hoy".equals(clean)) return today;
        if ("manana".equals(clean)) return today.plusDays(1);
        if ("pasado manana".equals(clean)) return today.plusDays(2);
        try {
            return LocalDate.parse(raw.trim());
        } catch (Exception ignored) {
            return null;
        }
    }

    private static String extractHm(String value) {
        if (value == null) return "";
        if (value.matches("\\d{2}:\\d{2}")) return value;
        int tIdx = value.indexOf('T');
        if (tIdx >= 0 && value.length() >= tIdx + 6) {
            return value.substring(tIdx + 1, tIdx + 6);
        }
        return value.length() >= 5 ? value.substring(0, 5) : value;
    }

    private static String maskDoc(String doc) {
        if (doc == null || doc.isBlank()) return "Sin doc.";
        if (doc.length() <= 4) return "Doc: " + doc;
        return "Doc: ***" + doc.substring(doc.length() - 4);
    }

    private static String normalize(String input) {
        if (input == null) return "";
        String decomposed = Normalizer.normalize(input.toLowerCase(Locale.ROOT), Normalizer.Form.NFD);
        return decomposed.replaceAll("\\p{M}+", "").replaceAll("[^a-z0-9 ]+", " ").trim().replaceAll("\\s+", " ");
    }

    private static boolean matchesTerms(String candidate, String query) {
        String normCandidate = normalize(candidate);
        for (String token : query.split(" ")) {
            if (!token.isBlank() && !normCandidate.contains(token)) return false;
        }
        return true;
    }

    private void authorize(UserPrincipal principal) {
        if (principal == null || !principal.hasOperativeClinic() || !ALLOWED_ROLES.contains(principal.getRol())) {
            throw new AccessDeniedException("Este modo de CoroVoz no está disponible para tu sesión.");
        }
    }
}
