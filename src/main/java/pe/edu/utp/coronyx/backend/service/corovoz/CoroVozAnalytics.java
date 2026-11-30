package pe.edu.utp.coronyx.backend.service.corovoz;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.stereotype.Service;
import org.springframework.security.access.AccessDeniedException;
import pe.edu.utp.coronyx.backend.repository.PatientRepository;
import pe.edu.utp.coronyx.backend.security.UserPrincipal;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import static pe.edu.utp.coronyx.backend.service.corovoz.CoroVozHelp.*;

/** Explicit integration catalogue: unavailable values are null, never invented zeroes. */
@Service
public class CoroVozAnalytics {
    private final PatientRepository patients;

    public CoroVozAnalytics(PatientRepository patients) { this.patients = patients; }

    public enum Availability { REAL, DEMO, NOT_IMPLEMENTED, INSUFFICIENT_DATA }
    public record Metric(String id, String source, String formula, String dateFilter, Long clinicId,
                         String permission, Availability availability, String limitations) {}
    public List<Metric> catalogue(UserPrincipal p) {
        CoroVozAccess.requireSession(p);
        if (!"ADMIN_CLINICA".equals(p.getRol())) throw new AccessDeniedException("Los indicadores globales requieren el rol administrador");
        return List.of(
            metric(p, "appointments", "cita", "COUNT(cita), agrupado por estado; inasistencia separada de cancelación", "inicio_en [desde,hasta), America/Lima", Availability.REAL, "Consulta de agenda disponible; los estados describen registros, no resultados clínicos."),
            metric(p, "attendance_rate", "cita y estado_asistencia", "100 × inasistencias / citas con asistencia registrada", "inicio_en [desde,hasta), America/Lima", Availability.REAL, "Excluye citas futuras, canceladas, reprogramadas y sin dato de asistencia. Si el denominador es cero se informa que faltan datos."),
            metric(p, "patients", "paciente", "COUNT(paciente) por clínica", "Total actual", Availability.REAL, "Incluye todas las fichas registradas según el mismo conteo del dashboard."),
            metric(p, "new_patients", "paciente", "COUNT(paciente) creado en el periodo", "fecha_creacion [desde,hasta), America/Lima", Availability.REAL, "Mide altas de fichas, no primeras atenciones ni recurrencia."),
            metric(p, "collections", "caja_pago", "SUM(importe) de pagos no anulados", "fecha_creacion [desde,hasta), America/Lima", Availability.NOT_IMPLEMENTED, "Existe Caja real; falta validar el adaptador analítico, cobertura y tratamiento temporal de anulaciones."),
            metric(p, "sales", "caja_cargo", "SUM(importe) de cargos activos; no equivale a cobros ni a facturación fiscal", "fecha_creacion [desde,hasta), America/Lima", Availability.NOT_IMPLEMENTED, "Los cargos administrativos no son comprobantes tributarios."),
            metric(p, "receivables", "caja_cargo + caja_pago", "SUM(cargo activo - pagos vigentes) al corte", "Corte temporal; requiere reconstruir anulaciones posteriores", Availability.NOT_IMPLEMENTED, "No sumar cargos como dinero cobrado."),
            metric(p, "profit", "Ingresos reconocidos, costos y gastos", "Ingresos reconocidos - costos - gastos", "Mismo periodo y criterio contable", Availability.INSUFFICIENT_DATA, "No existe un registro completo de costos y gastos; no calcular ganancias con cobros."),
            metric(p, "profitability", "Resultado y base de inversión/ventas acordada", "Utilidad / base acordada, con denominador distinto de cero", "Mismo periodo", Availability.INSUFFICIENT_DATA, "Faltan costos, gastos y definición del indicador."),
            metric(p, "services", "Catálogo de servicios y cargos vinculados", "Cobros netos agrupados por servicio registrado", "Periodo de cobro", Availability.NOT_IMPLEMENTED, "No inferir servicios desde textos libres."),
            metric(p, "occupancy", "Disponibilidad, ausencias y citas", "Minutos reservados / minutos disponibles efectivos", "Intervalos America/Lima sin duplicar solapamientos", Availability.NOT_IMPLEMENTED, "Requiere adaptar disponibilidad por profesional y consultorio."),
            metric(p, "monthly_trend", "Serie mensual del indicador elegido", "(Periodo actual - anterior) / anterior", "Meses comparables y cobertura equivalente", Availability.NOT_IMPLEMENTED, "Indeterminado si el periodo previo es cero o incompleto.")
        );
    }
    private Metric metric(UserPrincipal p, String id, String source, String formula, String date, Availability availability, String notes) {
        return new Metric(id, source, formula, date, p.getClinicaId(), "ADMIN_CLINICA", availability, notes);
    }
    public Answer answer(JsonNode plan, UserPrincipal p) {
        CoroVozAccess.requireSession(p);
        if (!"ADMIN_CLINICA".equals(p.getRol()))
            return new Answer("ACCESO_RESTRINGIDO", "No tienes permisos para consultar información financiera o indicadores globales. Puedo ayudarte con tu agenda y pacientes autorizados.", "", "", true);
        String id = plan.path("metric").asText(plan.path("query").path("metric").asText("profit"));
        var query = plan.path("query");
        String clarification = query.path("clarification").asText("");
        if (!clarification.isBlank()) return new Answer("CONSULTA_ACLARAR", clarification, "", "", false);
        if (id.equals("patients")) {
            long count = patients.countByClinicaId(p.getClinicaId());
            return new Answer("INDICADOR_REAL", "Hay " + count + " fichas registradas en la clínica. Fuente: registro de pacientes.", "", "", true);
        }
        if (id.equals("new_patients")) {
            ZoneId zone = ZoneId.of("America/Lima");
            LocalDate start = LocalDate.parse(query.path("date").asText());
            LocalDate end = LocalDate.parse(query.path("endDate").asText());
            if (!end.isAfter(start) || end.isAfter(start.plusYears(1))) throw new IllegalArgumentException("Periodo de altas inválido");
            long count = patients.countByClinicaIdAndFechaCreacionGreaterThanEqualAndFechaCreacionLessThan(p.getClinicaId(),
                    start.atStartOfDay(zone).toOffsetDateTime(), end.atStartOfDay(zone).toOffsetDateTime());
            return new Answer("INDICADOR_REAL", "Se registraron " + count + " fichas del " + start + " al " + end.minusDays(1)
                    + ". Fuente: fecha de registro de pacientes, hora de Perú.", "", "", true);
        }
        var metric = catalogue(p).stream().filter(m -> m.id().equals(id)).findFirst();
        String explanation = metric.map(Metric::limitations).orElse("Ese indicador todavía no dispone de un adaptador validado.");
        return new Answer("INDICADOR_NO_DISPONIBLE", "Todavía no cuento con información analítica real conectada y validada para calcular ese indicador. " + explanation, "", "", true);
    }
}
