package pe.edu.utp.coronyx.backend.service.corovoz;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import pe.edu.utp.coronyx.backend.model.Appointment;
import pe.edu.utp.coronyx.backend.repository.AppointmentRepository;
import pe.edu.utp.coronyx.backend.security.UserPrincipal;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.stream.Collectors;
import java.text.Normalizer;
import static pe.edu.utp.coronyx.backend.service.corovoz.CoroVozHelp.*;

/** Only minimal administrative fields leave this adapter. Browser context is revalidated. */
@Service
public class CoroVozAgendaQueries {
    private static final ZoneId ZONE = ZoneId.of("America/Lima");
    private static final Set<String> ACTIVE = Set.of("PROGRAMADA", "CONFIRMADA", "REPROGRAMADA");
    private final AppointmentRepository appointments;
    public CoroVozAgendaQueries(AppointmentRepository appointments) { this.appointments = appointments; }

    static boolean isUpcoming(Appointment appointment, OffsetDateTime now) {
        return appointment.getInicioEn() != null && !appointment.getInicioEn().isBefore(now)
                && appointment.getEstado() != null && ACTIVE.contains(appointment.getEstado());
    }

    @Transactional(readOnly = true)
    public Answer answer(JsonNode plan, AgendaContext previous, UserPrincipal p) {
        CoroVozAccess.requireSession(p);
        var q = plan.path("query");
        if (!q.path("clarification").asText("").isBlank())
            return new Answer("AGENDA_ACLARAR", q.path("clarification").asText(), "", "", false);
        boolean next = "next".equals(q.path("mode").asText());
        String selection = q.path("selection").asText("");
        boolean upcoming = next || "upcoming".equals(q.path("mode").asText())
                || !selection.isBlank() && previous != null && Boolean.TRUE.equals(previous.upcomingOnly());
        boolean attendanceRate = "attendance_rate".equals(q.path("mode").asText());
        if (attendanceRate && !"ADMIN_CLINICA".equals(p.getRol())) {
            return new Answer("ACCESO_RESTRINGIDO", "La tasa global de inasistencias está reservada a la administración.", "", "", true);
        }
        boolean manage = selection.equals("manage");
        if (manage && (previous == null || previous.appointmentId() == null)) {
            return new Answer("AGENDA_ACLARAR", "Primero selecciona una cita en la agenda. Allí podrás reprogramarla o cancelarla.",
                    "/app/agenda", "Abrir Agenda", false);
        }
        LocalDate today = LocalDate.now(ZONE);
        LocalDate date = parseDate(q.path("date").asText(null), today);
        LocalDate end = parseDate(q.path("endDate").asText(null), upcoming ? date.plusYears(1) : date.plusDays(1));
        if (!end.isAfter(date) || end.isAfter(date.plusYears(1))) throw new IllegalArgumentException("El periodo de consulta debe estar entre uno y 366 días");
        String status = switch (q.path("status").asText("")) {
            case "NO_SHOW" -> "NO_ASISTIO";
            case "COMPLETADA" -> "FINALIZADA";
            default -> q.path("status").asText("");
        };
        if (!status.isBlank() && !Set.of("PROGRAMADA", "CONFIRMADA", "CANCELADA", "FINALIZADA", "NO_ASISTIO", "REPROGRAMADA").contains(status))
            throw new IllegalArgumentException("Estado de cita inválido");
        var start = date.atStartOfDay(ZONE).toOffsetDateTime();
        var until = end.atStartOfDay(ZONE).toOffsetDateTime();
        if ("ODONTOLOGO".equals(p.getRol()) && p.getUsuarioClinicaId() == null)
            throw new org.springframework.security.access.AccessDeniedException("Falta la membresía clínica del profesional");
        var records = "ODONTOLOGO".equals(p.getRol())
                ? appointments.findByOdontologoIdAndClinicaIdAndInicioEnBetweenOrderByInicioEnAsc(p.getUsuarioClinicaId(), p.getClinicaId(), start, until)
                : appointments.findByClinicaIdAndInicioEnBetweenOrderByInicioEnAsc(p.getClinicaId(), start, until);
        var now = OffsetDateTime.now(ZONE);
        var dentistSearch = search(q.path("dentistSearch"));
        var patientSearch = search(q.path("patientSearch"));
        var filtered = records.stream().filter(a -> a.getInicioEn() != null && !a.getInicioEn().isBefore(start) && a.getInicioEn().isBefore(until))
                .filter(a -> dentistSearch.isEmpty() || a.getOdontologo() != null && a.getOdontologo().getUsuario() != null
                        && matches(a.getOdontologo().getUsuario().getNombres() + " " + a.getOdontologo().getUsuario().getApellidos(), dentistSearch))
                .filter(a -> patientSearch.isEmpty() || a.getPaciente() != null
                        && matches(a.getPaciente().getNombres() + " " + a.getPaciente().getApellidos(), patientSearch))
                .filter(a -> status.isBlank() || status.equals(a.getEstado()) || status.equals(a.getEstadoAsistencia())
                        || status.equals("NO_ASISTIO") && "NO_SHOW".equals(a.getEstadoAsistencia()))
                .filter(a -> !upcoming || isUpcoming(a, now))
                .sorted(Comparator.comparing(Appointment::getInicioEn)).toList();
        if (!dentistSearch.isEmpty() && filtered.stream().map(a -> a.getOdontologo().getId()).distinct().count() > 1
                || !patientSearch.isEmpty() && filtered.stream().map(a -> a.getPaciente().getId()).distinct().count() > 1)
            return new Answer("AGENDA_ACLARAR", "Hay varias personas con ese nombre en la agenda autorizada. Indica nombre y apellidos para precisar la consulta.", "", "", false);
        if (attendanceRate) return attendanceRate(filtered, now);
        Appointment selected = null;
        if ((selection.equals("professional") || manage) && previous != null && previous.appointmentId() != null)
            selected = filtered.stream().filter(a -> previous.appointmentId().equals(a.getId().toString())).findFirst().orElse(null);
        else if (next || selection.equals("first")) selected = filtered.isEmpty() ? null : filtered.getFirst();
        String response;
        if (selected != null) response = describe(selected) + (manage ? " Abre la cita y usa la acción disponible en Agenda para revisar el cambio antes de confirmar." : "");
        else if (!selection.isBlank()) response = "No hay una cita seleccionada accesible en ese periodo. Consulta primero la agenda.";
        else if ("count".equals(q.path("mode").asText())) response = "Hay " + filtered.size() + " citas en el periodo " + date + " a " + end.minusDays(1) + ".";
        else if (filtered.isEmpty()) response = "No hay citas registradas que coincidan con esos filtros en tu agenda autorizada.";
        else response = "Hay " + filtered.size() + " citas en el periodo " + date + " a " + end.minusDays(1) + ".\n"
                + filtered.stream().limit(10).map(this::describe).collect(Collectors.joining("\n"))
                + (filtered.size() > 10 ? "\nMuestro las primeras 10; abre Agenda para ver el resto." : "");
        var context = new AgendaContext(date.toString(), end.toString(), status, selected == null ? null : selected.getId().toString(), dentistSearch, patientSearch,
                selected == null ? null : selected.getInicioEn().atZoneSameInstant(ZONE).toLocalDate().toString(), upcoming);
        return new Answer("AGENDA_CONSULTA", response + " Fuente: citas registradas; zona America/Lima.", "/app/agenda", selected == null ? "Ver agenda" : "Abrir cita", true,
                List.of(), null, null, List.of(), null, context);
    }
    private Answer attendanceRate(List<Appointment> records, OffsetDateTime now) {
        var evaluated = records.stream().filter(a -> a.getInicioEn().isBefore(now))
                .filter(a -> !Set.of("CANCELADA", "REPROGRAMADA").contains(a.getEstado()))
                .filter(a -> "ASISTIO".equals(a.getEstadoAsistencia()) || "NO_SHOW".equals(a.getEstadoAsistencia())
                        || "NO_ASISTIO".equals(a.getEstado())).toList();
        if (evaluated.isEmpty()) {
            return new Answer("INDICADOR_NO_DISPONIBLE", "No hay citas con asistencia registrada en ese periodo para calcular la tasa.", "", "", true);
        }
        long missed = evaluated.stream().filter(a -> "NO_SHOW".equals(a.getEstadoAsistencia()) || "NO_ASISTIO".equals(a.getEstado())).count();
        String percentage = String.format(Locale.forLanguageTag("es-PE"), "%.1f", 100d * missed / evaluated.size());
        return new Answer("INDICADOR_REAL", "Inasistencia: " + percentage + " % (" + missed + " de " + evaluated.size()
                + " citas con asistencia registrada). Fuente: agenda de la clínica. Se excluyen registros sin asistencia, cancelados y reprogramados.", "", "", true);
    }
    private List<String> search(JsonNode node) {
        if (node.isMissingNode() || node.isNull()) return List.of();
        if (!node.isArray() || node.size() > 8) throw new IllegalArgumentException("Filtro de nombre inválido");
        var terms = new ArrayList<String>();
        for (var term : node) {
            if (!term.isTextual() || term.asText().isBlank() || term.asText().length() > 80)
                throw new IllegalArgumentException("Filtro de nombre inválido");
            terms.add(plain(term.asText()));
        }
        return List.copyOf(terms);
    }
    private boolean matches(String name, List<String> terms) {
        String normalized = " " + plain(name) + " ";
        return terms.stream().allMatch(term -> normalized.contains(" " + term + " "));
    }
    private String plain(String text) {
        return Normalizer.normalize(text.toLowerCase(Locale.ROOT), Normalizer.Form.NFD)
                .replaceAll("\\p{M}+", "").replaceAll("[^a-z ]", " ").replaceAll("\\s+", " ").trim();
    }
    private LocalDate parseDate(String raw, LocalDate fallback) {
        if (raw == null || raw.isBlank()) return fallback;
        try { return LocalDate.parse(raw); } catch (java.time.DateTimeException e) { throw new IllegalArgumentException("Fecha de consulta inválida"); }
    }
    private String describe(Appointment a) {
        String patient = a.getPaciente() == null ? "Paciente no disponible" : a.getPaciente().getNombres() + " " + a.getPaciente().getApellidos();
        String dentist = a.getOdontologo() == null || a.getOdontologo().getUsuario() == null ? "no registrado"
                : a.getOdontologo().getUsuario().getNombres() + " " + a.getOdontologo().getUsuario().getApellidos();
        return a.getInicioEn().atZoneSameInstant(ZONE).format(DateTimeFormatter.ofPattern("dd/MM/uuuu HH:mm"))
                + ": " + patient + ", odontólogo " + dentist + ", estado " + a.getEstado() + ".";
    }
}
