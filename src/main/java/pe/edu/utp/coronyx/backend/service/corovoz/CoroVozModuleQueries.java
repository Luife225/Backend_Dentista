package pe.edu.utp.coronyx.backend.service.corovoz;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import pe.edu.utp.coronyx.backend.model.Notification;
import pe.edu.utp.coronyx.backend.repository.AppointmentRepository;
import pe.edu.utp.coronyx.backend.repository.NotificationRepository;
import pe.edu.utp.coronyx.backend.security.UserPrincipal;
import pe.edu.utp.coronyx.backend.service.CashService;
import pe.edu.utp.coronyx.backend.service.InventoryService;
import pe.edu.utp.coronyx.backend.service.corovoz.CoroVozHelp.Answer;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.text.Normalizer;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;

@Service
@Transactional(readOnly = true)
public class CoroVozModuleQueries {
    private static final ZoneId ZONE = ZoneId.of("America/Lima");
    private static final DateTimeFormatter DATE_TIME = DateTimeFormatter.ofPattern("dd/MM/uuuu HH:mm");
    private static final Set<String> OPEN = Set.of("PROGRAMADA", "CONFIRMADA", "REPROGRAMADA", "EN_ATENCION");
    private final NotificationRepository notifications;
    private final AppointmentRepository appointments;
    private final InventoryService inventory;
    private final CashService cash;

    public CoroVozModuleQueries(NotificationRepository notifications, AppointmentRepository appointments,
                                InventoryService inventory, CashService cash) {
        this.notifications = notifications;
        this.appointments = appointments;
        this.inventory = inventory;
        this.cash = cash;
    }

    public Answer answer(JsonNode query, UserPrincipal principal) {
        CoroVozAccess.requireSession(principal);
        String module = query.path("module").asText();
        if (!CoroVozAccess.canUseIntent(module, principal.getRol())) {
            return new Answer("ACCESO_RESTRINGIDO", "Tu rol no tiene acceso a este apartado.", "", "", true);
        }
        String clarification = query.path("clarification").asText("");
        if (!clarification.isBlank()) return new Answer("CONSULTA_ACLARAR", clarification, "", "", false);
        String mode = query.path("mode").asText();
        return switch (module) {
            case "NOTIFICACIONES" -> inbox(mode, principal);
            case "TELEODONTOLOGIA" -> teleconsultations(query, principal);
            case "INVENTARIO" -> stock(mode, query.path("itemSearch").asText(""));
            case "CAJA" -> charges();
            default -> throw new IllegalArgumentException("Consulta de apartado desconocida");
        };
    }

    private Answer inbox(String mode, UserPrincipal principal) {
        Long user = principal.getUserId();
        Long clinic = principal.getClinicaId();
        String state = switch (mode) {
            case "unread" -> "ENVIADO";
            case "read" -> "LEIDO";
            default -> null;
        };
        String label = state == null ? "" : mode.equals("unread") ? " sin leer" : " leídas";
        List<Notification> rows = state == null
                ? notifications.findTop5ByDestinatarioIdAndClinicaIdOrderByFechaCreacionDesc(user, clinic)
                : notifications.findTop5ByDestinatarioIdAndClinicaIdAndEstadoOrderByFechaCreacionDesc(user, clinic, state);
        String message = rows.isEmpty() ? "No tienes notificaciones" + label + " en esta clínica."
                : (state == null ? "" : "Tienes " + notifications.countByDestinatarioIdAndClinicaIdAndEstado(user, clinic, state)
                        + label + ". ") + "Tus avisos más recientes en esta clínica incluyen\n"
                        + rows.stream().map(Notification::getTitulo).collect(Collectors.joining("\n"));
        return new Answer("NOTIFICACIONES", message, "/app/notificaciones", "Abrir Notificaciones", true);
    }

    private Answer teleconsultations(JsonNode query, UserPrincipal p) {
        LocalDate start = LocalDate.parse(query.path("date").asText());
        LocalDate end = LocalDate.parse(query.path("endDate").asText());
        if (!end.isAfter(start) || end.isAfter(start.plusDays(91)) || p.getUsuarioClinicaId() == null)
            throw new IllegalArgumentException("Periodo o profesional de la teleconsulta inválido");
        var until = end.atStartOfDay(ZONE).toOffsetDateTime();
        var now = OffsetDateTime.now(ZONE);
        boolean next = "next".equals(query.path("mode").asText());
        boolean upcoming = query.path("upcoming").asBoolean();
        var rows = appointments.findByOdontologoIdAndClinicaIdAndInicioEnBetweenOrderByInicioEnAsc(
                        p.getUsuarioClinicaId(), p.getClinicaId(), start.atStartOfDay(ZONE).toOffsetDateTime(), until)
                .stream().filter(a -> "VIRTUAL".equals(a.getModalidad()) && a.getInicioEn().isBefore(until))
                .filter(a -> !upcoming || OPEN.contains(a.getEstado()) && !a.getInicioEn().isBefore(now)).toList();
        String period = start + " a " + end.minusDays(1);
        String message = rows.isEmpty() ? "No hay teleconsultas que coincidan en tu agenda del " + period + "."
                : (next ? "Tu próxima teleconsulta" : "Tienes " + rows.size() + " teleconsultas del " + period)
                        + " (hora de Lima)\n" + rows.stream().limit(next ? 1 : 5)
                        .map(a -> a.getInicioEn().atZoneSameInstant(ZONE).format(DATE_TIME) + " · "
                                + a.getPaciente().getNombres() + " " + a.getPaciente().getApellidos() + " · " + a.getEstado())
                        .collect(Collectors.joining("\n"));
        return new Answer("TELEODONTOLOGIA", message, "/app/teleodontologia", "Abrir Teleodontología", true);
    }

    private Answer stock(String mode, String itemSearch) {
        boolean low = mode.equals("low");
        String name = mode.equals("item") ? normalize(itemSearch) : "";
        var items = inventory.list().stream().filter(i -> i.activo() && (!low || i.stockBajo()))
                .filter(i -> name.isEmpty() || normalize(i.nombre()).contains(name)
                        || i.codigo() != null && normalize(i.codigo()).equals(name)).toList();
        String message = "Hay " + items.size() + " insumos activos" + (low ? " con stock bajo" : "")
                + (name.isBlank() ? "" : " que coinciden con «" + itemSearch + "»") + " en la clínica.";
        if (!items.isEmpty()) message += "\n" + items.stream().limit(5)
                .map(i -> i.nombre() + " · cerrados: " + i.stockCerrado() + ", en uso: " + i.stockEnUso())
                .collect(Collectors.joining("\n"));
        return new Answer("INVENTARIO", message, "/app/inventario", "Abrir Inventario", true);
    }

    private static String normalize(String value) {
        return Normalizer.normalize(value.toLowerCase(Locale.ROOT), Normalizer.Form.NFD)
                .replaceAll("\\p{M}+", "").replaceAll("[^a-z0-9]+", " ").trim();
    }

    private Answer charges() {
        var rows = cash.recentCharges();
        String message = rows.isEmpty() ? "No hay cargos registrados en la clínica."
                : "Últimos cargos de la clínica\n" + rows.stream()
                        .map(c -> c.pacienteNombre() + " · " + c.concepto() + " · " + c.importe() + " "
                                + c.moneda() + " · " + c.estado())
                        .collect(Collectors.joining("\n"));
        return new Answer("CAJA", message, "/app/caja", "Abrir Caja", true);
    }
}
