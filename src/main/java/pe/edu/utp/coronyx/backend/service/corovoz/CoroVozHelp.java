package pe.edu.utp.coronyx.backend.service.corovoz;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.http.HttpStatus;

import java.util.List;
import java.util.Map;
import java.util.HashMap;

/** Typed bridge for the Python knowledge model. */
@Service
public class CoroVozHelp {
    public record PatientChoice(String id, String name, String documentHint) {}
    public record Suggestion(String intent, String label) {}
    public record AppointmentDraft(@jakarta.validation.constraints.Pattern(regexp="[0-9]{4}-[0-9]{2}-[0-9]{2}") String date,
                                   @jakarta.validation.constraints.Pattern(regexp="(?:[01][0-9]|2[0-3]):[0-5][0-9]") String time,
                                   @jakarta.validation.constraints.Pattern(regexp="[1-9][0-9]{0,17}") String patientId,
                                   @jakarta.validation.constraints.Size(max=500) String reason,
                                   @jakarta.validation.constraints.Pattern(regexp="PRESENCIAL|VIRTUAL") String modality,
                                   @jakarta.validation.constraints.Pattern(regexp="[1-9][0-9]{0,17}") String dentistId,
                                   @jakarta.validation.constraints.Size(max=120) String dentistSearch,
                                   @jakarta.validation.constraints.Size(max=120) String serviceSearch,
                                   @jakarta.validation.constraints.Size(max=20) List<@jakarta.validation.constraints.Size(max=30) String> updatedFields,
                                   @jakarta.validation.constraints.Size(max=20) List<@jakarta.validation.constraints.Size(max=30) String> missingFields) {
        public AppointmentDraft(String date, String time, String patientId, String reason, String modality) {
            this(date, time, patientId, reason, modality, null, null, null, List.of(), List.of());
        }
    }
    public record AgendaContext(@jakarta.validation.constraints.Pattern(regexp="[0-9]{4}-[0-9]{2}-[0-9]{2}") String date,
                                @jakarta.validation.constraints.Pattern(regexp="[0-9]{4}-[0-9]{2}-[0-9]{2}") String endDate,
                                @jakarta.validation.constraints.Pattern(regexp="|PROGRAMADA|CONFIRMADA|CANCELADA|FINALIZADA|NO_ASISTIO|NO_SHOW|REPROGRAMADA") String status,
                                @jakarta.validation.constraints.Pattern(regexp="[1-9][0-9]{0,17}") String appointmentId,
                                @jakarta.validation.constraints.Size(max=8) List<@jakarta.validation.constraints.Size(max=80) String> dentistSearch,
                                @jakarta.validation.constraints.Size(max=8) List<@jakarta.validation.constraints.Size(max=80) String> patientSearch,
                                @jakarta.validation.constraints.Pattern(regexp="[0-9]{4}-[0-9]{2}-[0-9]{2}") String selectedDate) {
        public AgendaContext(String date, String endDate, String status, String appointmentId) {
            this(date, endDate, status, appointmentId, List.of(), List.of(), null);
        }
    }
    public record Answer(String intent, String answer, String route, String targetLabel, boolean understood,
                         List<PatientChoice> patients, String patientId, String patientName, List<Suggestion> suggestions, AppointmentDraft appointmentDraft,
                         AgendaContext agendaContext) {
        public Answer(String intent, String answer, String route, String label, boolean understood, List<PatientChoice> patients, String patientId, String patientName, List<Suggestion> suggestions, AppointmentDraft draft) {
            this(intent, answer, route, label, understood, patients, patientId, patientName, suggestions, draft, null);
        }
        public Answer(String intent, String answer, String route, String label, boolean understood, List<PatientChoice> patients, String patientId, String patientName, List<Suggestion> suggestions) {
            this(intent, answer, route, label, understood, patients, patientId, patientName, suggestions, null);
        }
        public Answer(String intent, String answer, String route, String label, boolean understood) {
            this(intent, answer, route, label, understood, List.of(), null, null, List.of());
        }
        public Answer(String intent, String answer, String route, String label, boolean understood, List<PatientChoice> patients, String patientId) {
            this(intent, answer, route, label, understood, patients, patientId, null, List.of());
        }
        public Answer(String intent, String answer, String route, String label, boolean understood, List<PatientChoice> patients, String patientId, String patientName) {
            this(intent, answer, route, label, understood, patients, patientId, patientName, List.of());
        }
    }
    private final PythonCoroVozClient client;
    public CoroVozHelp() { this(new PythonCoroVozClient()); }
    @Autowired public CoroVozHelp(PythonCoroVozClient client) { this.client = client; }

    public Answer answer(String text, String role) {
        return answer(text, role, null, null, null);
    }

    public Answer answer(String text, String role, String selectedIntent) {
        return answer(text, role, selectedIntent, null, null);
    }

    public Answer answer(String text, String role, String selectedIntent, Long userId, Long clinicId) {
        try {
            var request = new HashMap<String, Object>(Map.of("text", text, "role", role));
            if (selectedIntent != null) request.put("selectedIntent", selectedIntent);
            if (userId != null) request.put("userId", userId);
            if (clinicId != null) request.put("clinicId", clinicId);
            var node = client.post("/general", request);
            Answer answer = new com.fasterxml.jackson.databind.ObjectMapper().treeToValue(node, Answer.class);
            // Navigation is a capability too: never trust a model's route or claimed role.
            boolean clinical = java.util.Set.of("ODONTOGRAMA", "HISTORIA", "RADIOGRAFIAS").contains(answer.intent())
                    || answer.route() != null && (answer.route().contains("odontograma") || answer.route().contains("historia-clinica"));
            boolean financial = "CAJA".equals(answer.intent()) || "/app/caja".equals(answer.route());
            if (clinical && !"ODONTOLOGO".equals(role) || financial && !"ADMIN_CLINICA".equals(role))
                return new Answer(answer.intent(), "Esta información está reservada a un rol autorizado. Puedo ayudarte con la agenda y los datos administrativos permitidos.", "", "", true);
            return answer;
        } catch (ResponseStatusException e) { throw e; }
        catch (Exception e) { throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Respuesta inválida de CoroVoz", e); }
    }
}
