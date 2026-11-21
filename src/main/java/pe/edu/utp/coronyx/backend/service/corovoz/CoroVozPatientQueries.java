package pe.edu.utp.coronyx.backend.service.corovoz;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import pe.edu.utp.coronyx.backend.dto.PatientDto;
import pe.edu.utp.coronyx.backend.model.Appointment;
import pe.edu.utp.coronyx.backend.repository.AppointmentRepository;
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
    private CoroVozAccess access;
    private CoroVozAgendaQueries agenda;
    private CoroVozAnalytics analytics;
    private pe.edu.utp.coronyx.backend.repository.ClinicUserRepository professionals;
    private static final Set<String> ACTIVE_APPOINTMENTS = Set.of("PROGRAMADA", "CONFIRMADA", "EN_CURSO");
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("EEEE d 'de' MMMM 'de' uuuu 'a las' HH:mm", Locale.forLanguageTag("es-PE"));

    @Autowired public CoroVozPatientQueries(PatientService patients, AppointmentRepository appointments, PythonCoroVozClient client, CoroVozClinicalQueries clinical) {
        this.patients = patients; this.appointments = appointments; this.client = client; this.clinical = clinical;
    }
    public CoroVozPatientQueries(PatientService patients, AppointmentRepository appointments, PythonCoroVozClient client) { this(patients, appointments, client, null); }
    public CoroVozPatientQueries(PatientService patients, AppointmentRepository appointments) { this(patients, appointments, new PythonCoroVozClient(), null); }

    @Autowired public void configure(CoroVozAccess access, CoroVozAgendaQueries agenda, CoroVozAnalytics analytics,
                                     pe.edu.utp.coronyx.backend.repository.ClinicUserRepository professionals) {
        this.access = access; this.agenda = agenda; this.analytics = analytics; this.professionals = professionals;
    }

    private JsonNode plan(String text) { return client.post("/patient/analyze", Map.of("text", text)); }
    private JsonNode plan(String text, AppointmentDraft draft, AgendaContext context) {
        var request = new HashMap<String, Object>(); request.put("text", text);
        request.put("referenceDateTime", OffsetDateTime.now(ZoneId.of("America/Lima")).toString());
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
        List<PatientDto> found = patients.getAllPatients(principal).stream().filter(p -> allowed(p, principal)).filter(p -> matches(p, terms)).limit(7).toList();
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
        if (plan.path("field").asText().equals("analytics") && analytics != null) return analytics.answer(plan, principal);
        if (plan.path("field").asText().equals("agenda") && agenda != null) {
            if (selectedId != null) {
                var patient = patients.getPatientById(Long.parseLong(selectedId), principal);
                if (access != null) access.requirePatient(Long.parseLong(patient.getId()), principal);
            }
            return agenda.answer(plan, context, selectedId, principal);
        }
        if (plan.path("restricted").asBoolean() && !"ODONTOLOGO".equals(principal.getRol()))
            return new Answer("PACIENTE_CONSULTA", "Los datos clínicos requieren el rol odontólogo. Con tu sesión puedo consultar datos administrativos y documentos autorizados.", "", "", true);
        if (!plan.path("clarification").asText("").isBlank())
            return new Answer("CONSULTA_ACLARAR", plan.path("clarification").asText(), "", "", false);
        List<String> search = new ArrayList<>();
        plan.path("search").forEach(term -> search.add(term.asText()));
        boolean draft = plan.path("field").asText().equals("appointment_draft");
        PatientDto patient = null;
        if (selectedId != null && (!draft || confirmed || search.isEmpty())) {
            try {
                var candidate = patients.getPatientById(Long.parseLong(selectedId), principal);
                if (access != null) access.requirePatient(Long.parseLong(candidate.getId()), principal);
                if (confirmed || search.isEmpty() || matches(candidate, search)) patient = candidate;
            } catch (NoSuchElementException ignored) {
                return draft ? promptForDraftPatient(plan, principal, previous, missing().answer(), List.of()) : missing();
            }
        }
        if (patient == null) {
            if (draft && search.isEmpty() && selectedId == null && previous != null && previous.patientId() != null) {
                patient = patients.getPatientById(Long.parseLong(previous.patientId()), principal);
                if (access != null) access.requirePatient(Long.parseLong(patient.getId()), principal);
                return appointmentDraft(plan, patient, principal, previous);
            }
            if (draft && search.isEmpty() && selectedId == null) return appointmentDraft(plan, null, principal, previous);
            if (search.isEmpty()) return new Answer("PACIENTE_ELEGIR", "Indica el nombre o documento del paciente, por ejemplo «Próxima cita del paciente Ana Pérez». No seleccionaré a una persona por suposición.", "", "", true);
            var available = patients.getAllPatients(principal).stream().filter(p -> allowed(p, principal)).toList();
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
        if (access != null) access.requirePatient(Long.parseLong(patient.getId()), principal);
        if (draft) return appointmentDraft(plan, patient, principal, previous);
        String prefix = name(patient) + ". ";
        String info;
        String field = plan.path("field").asText();
        List<String> responses = new ArrayList<>();
        if (clinical != null) {
            var fields = plan.path("fields");
            if (fields.isArray()) for (var requested : fields) {
                String response = clinical.answer(requested.asText(), patient, principal, plan.path("piece").isInt() ? plan.path("piece").asInt() : null);
                if (response != null) responses.add(response);
            }
        }
        String clinicalAnswer = responses.isEmpty() ? null : String.join("\n", responses);
        if (clinicalAnswer != null) info = clinicalAnswer;
        else if (CoroVozClinicalQueries.CLINICAL.contains(field) || Set.of("documents", "insurance", "address", "birth_date").contains(field))
            return new Answer("PACIENTE_DATOS", prefix + "No pude consultar esa fuente. No puedo confirmar si hay información registrada.", "", "", false, List.of(), patient.getId(), name(patient));
        else if (field.equals("phone")) info = "Teléfono registrado: " + value(patient.getTelefono()) + ".";
        else if (field.equals("email")) info = "Correo registrado: " + value(patient.getCorreo()) + ".";
        else if (field.equals("status")) info = "Estado de la ficha: " + value(patient.getEstado()) + ". El estado de su cuenta de acceso es independiente.";
        else if (field.equals("contact")) info = "Teléfono: " + value(patient.getTelefono()) + ". Correo: " + value(patient.getCorreo()) + ".";
        else {
            List<Appointment> records = appointments.findByPacienteIdAndClinicaIdOrderByInicioEnDesc(Long.parseLong(patient.getId()), principal.getClinicaId());
            if (access != null && "ODONTOLOGO".equals(principal.getRol())) records = records.stream()
                    .filter(a -> a.getOdontologo() != null && Objects.equals(a.getOdontologo().getId(), principal.getUsuarioClinicaId())).toList();
            OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
            if (field.equals("last_appointment")) {
                var last = records.stream().filter(a -> a.getInicioEn() != null && a.getInicioEn().isBefore(now)
                        && !Set.of("CANCELADA", "REPROGRAMADA").contains(a.getEstado())).max(Comparator.comparing(Appointment::getInicioEn));
                info = last.map(a -> "Última cita registrada: " + describe(a) + ". Esto no confirma que haya asistido.").orElse("No hay una cita pasada registrada.");
            } else {
                var next = records.stream().filter(a -> a.getInicioEn() != null && a.getInicioEn().isAfter(now) && ACTIVE_APPOINTMENTS.contains(a.getEstado()))
                        .min(Comparator.comparing(Appointment::getInicioEn));
                String nextText = next.map(a -> "Próxima cita: " + describe(a) + ".").orElse("No tiene una próxima cita activa registrada.");
                info = field.equals("next_appointment") ? nextText :
                        "Estado: " + value(patient.getEstado()) + ". Teléfono: " + value(patient.getTelefono()) + ". Correo: " + value(patient.getCorreo()) + ". " + nextText;
            }
        }
        boolean agenda = plan.path("agenda").asBoolean();
        return new Answer("PACIENTE_DATOS", prefix + info, agenda ? "/app/agenda" : "/app/pacientes", agenda ? "Ir a Agenda" : "Ir a Pacientes", true, List.of(), patient.getId(), name(patient));
    }

    private boolean matches(PatientDto p, List<String> terms) {
        String name = " " + plain(name(p)) + " ";
        String document = plain(value(p.getNumeroDocumento()));
        return terms.stream().allMatch(t -> t.matches(".*\\d.*") ? document.equals(t) : name.contains(" " + t + " "));
    }
    private boolean allowed(PatientDto patient, UserPrincipal principal) {
        return access == null || access.canReadPatient(Long.parseLong(patient.getId()), principal);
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
                    || !"ACTIVO".equals(professional.getEstado()) || professional.getRol() == null
                    || !"ODONTOLOGO".equals(professional.getRol().getCodigo()) || professional.getUsuario() == null
                    || !"ACTIVO".equals(professional.getUsuario().getEstado())
                    || "ODONTOLOGO".equals(principal.getRol()) && !Objects.equals(professional.getId(), principal.getUsuarioClinicaId()))
                throw new AccessDeniedException("Profesional no autorizado");
            dentistId = professional.getId().toString();
        }
        if (!dentistSearch.isBlank() && professionals != null && (previous == null || updated.contains("dentistSearch"))) {
            dentistId = null;
            // A new ambiguous professional must clear the old selection, not silently reuse it.
            updated.add("dentistId");
            var terms = Arrays.asList(plain(dentistSearch).split(" "));
            var matches = professionals.findByClinicaId(principal.getClinicaId()).stream()
                    .filter(u -> "ACTIVO".equals(u.getEstado()) && u.getRol() != null && "ODONTOLOGO".equals(u.getRol().getCodigo())
                            && u.getUsuario() != null && "ACTIVO".equals(u.getUsuario().getEstado()))
                    .filter(u -> !"ODONTOLOGO".equals(principal.getRol()) || Objects.equals(u.getId(), principal.getUsuarioClinicaId()))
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
