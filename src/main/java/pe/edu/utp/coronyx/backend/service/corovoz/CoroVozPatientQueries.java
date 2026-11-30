package pe.edu.utp.coronyx.backend.service.corovoz;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import pe.edu.utp.coronyx.backend.dto.PatientDto;
import pe.edu.utp.coronyx.backend.model.Appointment;
import pe.edu.utp.coronyx.backend.model.ClinicUser;
import pe.edu.utp.coronyx.backend.repository.AppointmentRepository;
import pe.edu.utp.coronyx.backend.repository.ClinicUserRepository;
import pe.edu.utp.coronyx.backend.security.UserPrincipal;
import pe.edu.utp.coronyx.backend.service.PatientService;
import java.time.*;
import java.text.Normalizer;
import java.time.format.DateTimeFormatter;
import java.util.*;
import static pe.edu.utp.coronyx.backend.service.corovoz.CoroVozHelp.*;

/** Consultas de registros, sin mutaciones; permisos revalidados en cada consulta. */
@Service
public class CoroVozPatientQueries {
    private final PatientService patients;
    private final AppointmentRepository appointments;
    private final PythonCoroVozClient client;
    private final CoroVozClinicalQueries clinical;
    private CoroVozModuleQueries modules;
    private CoroVozAgendaQueries agenda;
    private CoroVozAnalytics analytics;
    private ClinicUserRepository professionals;
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("EEEE d 'de' MMMM 'de' uuuu 'a las' HH:mm", Locale.forLanguageTag("es-PE"));

    @Autowired public CoroVozPatientQueries(PatientService patients, AppointmentRepository appointments, PythonCoroVozClient client, CoroVozClinicalQueries clinical) {
        this.patients = patients; this.appointments = appointments; this.client = client; this.clinical = clinical;
    }
    public CoroVozPatientQueries(PatientService patients, AppointmentRepository appointments, PythonCoroVozClient client) { this(patients, appointments, client, null); }
    public CoroVozPatientQueries(PatientService patients, AppointmentRepository appointments) { this(patients, appointments, new PythonCoroVozClient(), null); }

    @Autowired public void configure(CoroVozModuleQueries modules, CoroVozAgendaQueries agenda, CoroVozAnalytics analytics,
                                     ClinicUserRepository professionals) {
        this.modules = modules; this.agenda = agenda; this.analytics = analytics; this.professionals = professionals;
    }

    private JsonNode plan(String text) { return client.post("/patient/analyze", Map.of("text", text)); }
    private JsonNode plan(String text, AppointmentDraft draft, AgendaContext context) {
        var request = new HashMap<String, Object>(); request.put("text", text);
        request.put("referenceDateTime", OffsetDateTime.now(ZoneId.of("America/Lima")).truncatedTo(java.time.temporal.ChronoUnit.SECONDS).toString());
        if (draft != null) request.put("appointmentDraft", draft);
        if (context != null) request.put("agendaContext", context);
        return client.post("/patient/analyze", request);
    }
    public boolean handles(String text, AppointmentDraft draft, AgendaContext context) {
        return plan(text, draft, context).path("handles").asBoolean();
    }

    public boolean handles(String text) {
        return plan(text).path("handles").asBoolean();
    }

    @Transactional(readOnly = true)
    public Answer suggestName(String text, UserPrincipal principal) {
        CoroVozAccess.requireSession(principal);
        String query = plain(text);
        if (!query.matches("[a-z ]{3,80}")) return null;
        List<String> terms = List.of(query.split(" "));
        if (terms.size() > 4) return null;
        List<PatientDto> found = patients.getAllPatients(principal).stream().filter(p -> matches(p, terms)).limit(7).toList();
        if (found.isEmpty() || found.size() > 6) return null;
        return new Answer("PACIENTE_ELEGIR", "¿Estás buscando a un paciente con ese nombre o apellido? Elige una opción y conservaré el paciente para tus siguientes preguntas.",
                "", "", true, found.stream().map(p -> new PatientChoice(p.getId(), name(p), hint(p.getNumeroDocumento()))).toList(), null);
    }

    @Transactional(readOnly = true)
    public Answer answer(String text, String selectedId, UserPrincipal principal) {
        return answer(text, selectedId, principal, false);
    }

    @Transactional(readOnly = true)
    public Answer answer(String text, String selectedId, UserPrincipal principal, boolean confirmed) {
        return answer(text, selectedId, principal, confirmed, null, null);
    }

    @Transactional(readOnly = true)
    public Answer answer(String text, String selectedId, UserPrincipal principal, boolean confirmed, AppointmentDraft previous, AgendaContext context) {
        CoroVozAccess.requireSession(principal);
        JsonNode plan = plan(text, previous, context);
        String field = plan.path("field").asText();
        if (field.equals("module") && modules != null) return modules.answer(plan.path("query"), principal);
        if (field.equals("analytics") && analytics != null) return analytics.answer(plan, principal);
        if (field.equals("agenda") && agenda != null) return agenda.answer(plan, context, principal);
        if (field.equals("agenda")) field = "upcoming_appointments";
        Set<String> fields = new LinkedHashSet<>();
        fields.add(field);
        plan.path("fields").forEach(item -> fields.add(item.asText()));
        if (!"ODONTOLOGO".equals(principal.getRol()) && (plan.path("restricted").asBoolean()
                || !Collections.disjoint(CoroVozClinicalQueries.CLINICAL, fields)))
            return new Answer("PACIENTE_CONSULTA", "Los datos clínicos requieren el rol odontólogo. Con tu sesión puedo consultar datos administrativos y documentos autorizados.", "", "", true);
        if (!plan.path("clarification").asText("").isBlank())
            return new Answer("CONSULTA_ACLARAR", plan.path("clarification").asText(), "", "", false);
        List<String> search = new ArrayList<>();
        plan.path("search").forEach(term -> search.add(term.asText()));
        if (search.isEmpty()) plan.path("query").path("patientSearch").forEach(term -> search.add(term.asText()));
        boolean draft = field.equals("appointment_draft");
        PatientDto patient = null;
        if (selectedId != null && (!draft || confirmed || search.isEmpty())) {
            try {
                var candidate = patients.getPatientById(Long.parseLong(selectedId), principal);
                if (confirmed || search.isEmpty() || matches(candidate, search)) patient = candidate;
            } catch (NoSuchElementException ignored) {
                return draft ? promptForDraftPatient(plan, principal, previous, missing().answer(), List.of()) : missing();
            }
        }
        if (patient == null) {
            if (draft && search.isEmpty() && selectedId == null && previous != null && previous.patientId() != null) {
                patient = patients.getPatientById(Long.parseLong(previous.patientId()), principal);
                return appointmentDraft(plan, patient, principal, previous);
            }
            if (draft && search.isEmpty() && selectedId == null) return appointmentDraft(plan, null, principal, previous);
            if (search.isEmpty()) return new Answer("PACIENTE_ELEGIR", "Indica el nombre o documento del paciente, por ejemplo «Próxima cita del paciente Ana Pérez». No seleccionaré a una persona por suposición.", "", "", true);
            var available = patients.getAllPatients(principal);
            List<PatientDto> found = available.stream().filter(p -> matches(p, search)).limit(7).toList();
            boolean approximate = false;
            if (found.isEmpty()) {
                // Speech may lose a name or add filler. Partial matches only offer choices.
                found = available.stream().filter(p -> partialMatch(p, search)).limit(7).toList();
                approximate = true;
            }
            if (found.isEmpty()) return draft ? promptForDraftPatient(plan, principal, previous, missing().answer(), List.of()) : missing();
            if (found.size() > 6) {
                String question = "Hay demasiadas coincidencias. Incluye ambos apellidos o escribe el documento para precisar el paciente.";
                return draft ? promptForDraftPatient(plan, principal, previous, question, List.of())
                        : new Answer("PACIENTE_ELEGIR", question, "", "", true);
            }
            if (found.size() > 1 || approximate || search.size() == 1 && !search.getFirst().matches(".*\\d.*")) {
                String question = "¿Buscas a alguna de estas personas? Elige por nombre o número" + (found.size() == 1 ? ", o di «sí»" : "")
                        + ". Conservaré tu pregunta para responderla al elegir.";
                List<PatientChoice> choices = found.stream().map(p -> new PatientChoice(p.getId(), name(p), hint(p.getNumeroDocumento()))).toList();
                return draft ? promptForDraftPatient(plan, principal, previous, question, choices)
                        : new Answer("PACIENTE_ELEGIR", question, "", "", true, choices, null);
            }
            patient = found.getFirst();
        }
        // Se revalida el ID incluso cuando proviene de una coincidencia o del navegador.
        patient = patients.getPatientById(Long.parseLong(patient.getId()), principal);
        if (draft) return appointmentDraft(plan, patient, principal, previous);
        List<String> responses = new ArrayList<>();
        Integer piece = plan.path("piece").isInt() ? plan.path("piece").asInt() : null;
        for (String requested : fields) {
            String response = switch (requested) {
                case "phone" -> "Teléfono registrado: " + value(patient.getTelefono()) + ".";
                case "email" -> "Correo registrado: " + value(patient.getCorreo()) + ".";
                case "status" -> "Estado de la ficha: " + value(patient.getEstado()) + ".";
                case "contact" -> "Teléfono: " + value(patient.getTelefono()) + ". Correo: " + value(patient.getCorreo()) + ".";
                case "next_appointment", "upcoming_appointments", "last_appointment", "summary" -> patientAppointments(requested, patient, principal);
                default -> clinical == null ? null : clinical.answer(requested, patient, principal, piece);
            };
            responses.add(response == null ? "No pude consultar esa fuente." : response);
        }
        String intent = switch (field) {
            case "odontogram", "odontogram_missing", "odontogram_piece" -> "ODONTOGRAMA";
            case "radiographs" -> "RADIOGRAFIAS";
            case "documents" -> "DOCUMENTOS";
            case "history", "last_attention", "diagnosis", "treatment", "prescriptions", "procedures",
                 "evolution", "indications", "examination", "vitals" -> "HISTORIA";
            default -> "PACIENTE_DATOS";
        };
        boolean agendaLink = plan.path("agenda").asBoolean() && "PACIENTE_DATOS".equals(intent) && !"ODONTOLOGO".equals(principal.getRol());
        String label = switch (intent) {
            case "ODONTOGRAMA" -> "Abrir odontograma";
            case "RADIOGRAFIAS" -> "Ver radiografías";
            case "DOCUMENTOS" -> "Ver documentos";
            case "HISTORIA" -> "Abrir historia clínica";
            default -> agendaLink ? "Ir a Agenda" : "Abrir ficha del paciente";
        };
        return new Answer(intent, name(patient) + ". " + String.join("\n", responses), agendaLink ? "/app/agenda" : "/app/pacientes", label,
                true, List.of(), patient.getId(), name(patient));
    }

    private String patientAppointments(String field, PatientDto patient, UserPrincipal principal) {
        // The patient profile includes appointments with every dentist in the patient's clinic.
        var records = appointments.findByPacienteIdAndClinicaIdOrderByInicioEnDesc(Long.parseLong(patient.getId()), principal.getClinicaId());
        var now = OffsetDateTime.now();
        if (field.equals("last_appointment")) {
            return records.stream().filter(a -> a.getInicioEn() != null && a.getInicioEn().isBefore(now) && !"CANCELADA".equals(a.getEstado()))
                    .max(Comparator.comparing(Appointment::getInicioEn))
                    .map(a -> "Última cita registrada: " + describe(a) + ". Esto no confirma que haya asistido.")
                    .orElse("No hay una cita pasada registrada.");
        }
        var upcoming = records.stream().filter(a -> CoroVozAgendaQueries.isUpcoming(a, now))
                .sorted(Comparator.comparing(Appointment::getInicioEn)).toList();
        if (field.equals("upcoming_appointments") && !upcoming.isEmpty()) {
            List<String> details = upcoming.stream().limit(10).map(this::describe).toList();
            return "Próximas citas (" + upcoming.size() + "):\n" + String.join("\n", details)
                    + (upcoming.size() > details.size() ? "\nMuestro las primeras 10." : "");
        }
        String next = upcoming.isEmpty() ? "No tiene una próxima cita activa registrada."
                : "Próxima cita: " + describe(upcoming.getFirst()) + ".";
        if (!field.equals("summary")) return next;
        return "Estado: " + value(patient.getEstado()) + ". Teléfono: " + value(patient.getTelefono())
                + ". Correo: " + value(patient.getCorreo()) + ". " + next;
    }

    private boolean matches(PatientDto p, List<String> terms) {
        String name = " " + plain(name(p)) + " ";
        String document = plain(value(p.getNumeroDocumento()));
        return terms.stream().allMatch(t -> t.matches(".*\\d.*") ? document.equals(t) : name.contains(" " + t + " "));
    }
    private boolean activeDentist(ClinicUser professional) {
        return "ACTIVO".equals(professional.getEstado()) && professional.getRol() != null
                && Boolean.TRUE.equals(professional.getRol().getActivo()) && "ODONTOLOGO".equals(professional.getRol().getCodigo())
                && professional.getUsuario() != null && "ACTIVO".equals(professional.getUsuario().getEstado());
    }
    private Answer promptForDraftPatient(JsonNode plan, UserPrincipal principal, AppointmentDraft previous,
                                         String question, List<PatientChoice> choices) {
        var prepared = appointmentDraft(plan, null, principal, previous);
        return new Answer("PACIENTE_ELEGIR", question, "", "", true, choices, null, null, List.of(), prepared.appointmentDraft());
    }

    private Answer appointmentDraft(JsonNode plan, PatientDto patient, UserPrincipal principal, AppointmentDraft previous) {
        var data = plan.path("appointment");
        String dentistSearch = data.path("dentistSearch").asText("");
        String dentistId = null;
        String detail = "";
        var updated = new ArrayList<String>(); data.path("updatedFields").forEach(v -> updated.add(v.asText()));
        var missing = new ArrayList<String>(); data.path("missingFields").forEach(v -> missing.add(v.asText()));
        if (patient != null || !plan.path("search").isEmpty()) updated.add("patientId");
        if (previous != null && previous.dentistId() != null && professionals != null) {
            var professional = professionals.findById(Long.parseLong(previous.dentistId()))
                    .orElseThrow(() -> new AccessDeniedException("Profesional no autorizado"));
            if (professional.getClinica() == null || !Objects.equals(professional.getClinica().getId(), principal.getClinicaId())
                    || !activeDentist(professional))
                throw new AccessDeniedException("Profesional no autorizado");
            dentistId = professional.getId().toString();
        }
        if (!dentistSearch.isBlank() && professionals != null && (previous == null || updated.contains("dentistSearch"))) {
            dentistId = null;
            // A new ambiguous professional must clear the old selection, not silently reuse it.
            updated.add("dentistId");
            var terms = Arrays.asList(plain(dentistSearch).split(" "));
            var matches = professionals.findByClinicaId(principal.getClinicaId()).stream()
                    .filter(this::activeDentist)
                    .filter(u -> terms.stream().allMatch(t -> (" " + plain(u.getUsuario().getNombres() + " " + u.getUsuario().getApellidos()) + " ").contains(" " + t + " "))).toList();
            if (matches.size() == 1) { dentistId = matches.getFirst().getId().toString(); updated.add("dentistId"); }
            else detail = matches.isEmpty() ? " No encontré ese profesional disponible en tu ámbito autorizado." : " Hay varios profesionales con ese nombre. Selecciona uno en el formulario.";
        }
        missing.removeAll(List.of("dentistId", "patientId"));
        if (dentistId == null) missing.add("dentistId");
        if (patient == null) missing.add("patientId");
        String service = data.path("serviceSearch").asText(null);
        if (service != null && !service.isBlank()) detail += " El servicio se conserva como motivo editable; no existe un catálogo de servicios conectado.";
        var draft = new AppointmentDraft(data.path("date").asText(null), data.path("time").asText(null), patient == null ? null : patient.getId(),
                data.path("reason").asText(null), data.path("modality").asText(null), dentistId, dentistSearch, service, updated.stream().distinct().toList(), missing.stream().distinct().toList());
        String clarification = data.path("clarification").asText("");
        return new Answer("CITA_BORRADOR", "Preparé un borrador editable" + (patient == null ? "" : " para " + name(patient))
                + ". Revisa el formulario y selecciona un horario disponible antes de guardar. " + clarification + detail,
                "/app/agenda", "Revisar borrador", true, List.of(), patient == null ? null : patient.getId(),
                patient == null ? null : name(patient), List.of(), draft);
    }
    private boolean partialMatch(PatientDto p, List<String> terms) {
        if (terms.stream().anyMatch(t -> t.matches(".*\\d.*"))) return false;
        var names = Arrays.asList(plain(name(p)).split(" "));
        return terms.stream().anyMatch(t -> t.length() >= 3 && names.stream().anyMatch(n -> n.equals(t)
                || t.length() >= 5 && oneEdit(n, t)));
    }
    private boolean oneEdit(String a, String b) {
        if (Math.abs(a.length() - b.length()) > 1) return false;
        int i = 0, j = 0, edits = 0;
        while (i < a.length() && j < b.length()) {
            if (a.charAt(i) == b.charAt(j)) { i++; j++; }
            else { if (++edits > 1) return false; if (a.length() >= b.length()) i++; if (b.length() >= a.length()) j++; }
        }
        return edits + a.length() - i + b.length() - j <= 1;
    }
    private String describe(Appointment a) {
        return a.getInicioEn().atZoneSameInstant(ZoneId.of("America/Lima")).format(DATE)
                + " (hora de Perú), modalidad " + value(a.getModalidad()) + ", estado " + value(a.getEstado())
                + (a.getConsultorio() == null || a.getConsultorio().isBlank() ? "" : ", consultorio " + a.getConsultorio());
    }
    private static String plain(String text) { return Normalizer.normalize(text.toLowerCase(Locale.ROOT), Normalizer.Form.NFD)
            .replaceAll("\\p{M}+", "").replaceAll("[^a-z0-9 ]", " ").replaceAll("\\s+", " ").trim(); }
    private static String name(PatientDto p) { return (value(p.getNombres()) + " " + value(p.getApellidos())).trim(); }
    private static String hint(String document) { return document == null || document.length() < 4 ? "Sin documento" : "Documento termina en " + document.substring(document.length() - 4); }
    private static String value(String text) { return text == null || text.isBlank() ? "no registrado" : text; }
    private Answer missing() { return new Answer("PACIENTE_ELEGIR", "No encontré ese paciente en tu clínica. Revisa nombre y apellidos o escribe el documento exacto. No se consultan otras clínicas.", "", "", true); }
}
