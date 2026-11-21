package pe.edu.utp.coronyx.backend.service.corovoz;

import org.springframework.stereotype.Service;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.access.AccessDeniedException;
import pe.edu.utp.coronyx.backend.dto.*;
import pe.edu.utp.coronyx.backend.security.UserPrincipal;
import pe.edu.utp.coronyx.backend.service.AttachmentService;
import pe.edu.utp.coronyx.backend.service.ClinicalAttentionService;
import pe.edu.utp.coronyx.backend.service.OdontogramService;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

/** Read-only, authorized data adapters. No records or attachments are sent to an external model. */
@Service
public class CoroVozClinicalQueries {
    public static final Set<String> CLINICAL = Set.of("allergies", "background", "medications", "radiographs",
            "history", "last_attention", "diagnosis", "treatment", "prescriptions", "procedures", "evolution", "indications",
            "examination", "vitals", "odontogram", "odontogram_missing", "odontogram_piece", "blood_type");
    private final AttachmentService attachments;
    private final ClinicalAttentionService history;
    private final OdontogramService odontograms;

    @Autowired public CoroVozClinicalQueries(AttachmentService attachments, ClinicalAttentionService history, OdontogramService odontograms) {
        this.attachments = attachments;
        this.history = history;
        this.odontograms = odontograms;
    }

    public String answer(String field, PatientDto patient, UserPrincipal principal) {
        return answer(field, patient, principal, null);
    }

    public String answer(String field, PatientDto patient, UserPrincipal principal, Integer piece) {
        if (CLINICAL.contains(field) && !"ODONTOLOGO".equals(principal.getRol()))
            throw new AccessDeniedException("La consulta clínica requiere el rol odontólogo");
        return switch (field) {
            case "allergies" -> recorded("Alergias", patient.getAlergias());
            case "background" -> recorded("Antecedentes médicos", patient.getAntecedentesMedicos());
            case "medications" -> recorded("Medicamentos", patient.getMedicamentos());
            case "blood_type" -> recorded("Tipo de sangre", patient.getTipoSangre());
            case "insurance" -> recorded("Seguro", patient.getSeguro());
            case "address" -> recorded("Dirección", patient.getDireccion()) + " " + recorded("Ciudad", patient.getCiudad());
            case "birth_date" -> recorded("Fecha de nacimiento", patient.getFechaNacimiento() == null ? null : patient.getFechaNacimiento().toString());
            case "documents", "radiographs" -> files(field, patient, principal);
            case "odontogram", "odontogram_missing", "odontogram_piece" -> odontogram(field, piece, patient, principal);
            case "history", "last_attention", "diagnosis", "treatment", "prescriptions", "procedures", "evolution", "indications", "examination", "vitals" -> clinicalHistory(field, patient);
            default -> null;
        };
    }

    private String odontogram(String field, Integer piece, PatientDto patient, UserPrincipal principal) {
        if (field.equals("odontogram_piece") && (piece == null || piece / 10 < 1 || piece / 10 > 4 || piece % 10 < 1 || piece % 10 > 8))
            return "Indica una sola pieza dental válida (notación FDI).";
        var versions = odontograms.getHistory(Long.parseLong(patient.getId()), principal);
        var confirmed = versions.stream().filter(v -> "CONFIRMADO".equals(v.getEstado()))
                .max(Comparator.comparing(OdontogramaVersionDto::getNumeroVersion));
        if (confirmed.isEmpty()) return "No hay un odontograma confirmado. Hay " + versions.size() + " versiones registradas; los borradores requieren revisión.";
        var version = confirmed.get();
        var selected = version.getHallazgos().stream()
                .filter(f -> !field.equals("odontogram_missing") || "EXTRAIDO".equals(f.getCodigoCondicion()))
                .filter(f -> !field.equals("odontogram_piece") || Objects.equals(piece, f.getCodigoPiezaDental())).toList();
        String findings = selected.stream().limit(20)
                .map(f -> "Pieza " + f.getCodigoPiezaDental() + ", " + f.getCodigoCondicion() + ", cara " + f.getCodigoSuperficieCara()
                        + (f.getNotaObservacion() == null || f.getNotaObservacion().isBlank() ? "" : ": " + clean(f.getNotaObservacion())))
                .collect(Collectors.joining("; "));
        return "Fuente: odontograma confirmado, versión " + version.getNumeroVersion() + ", fecha " + version.getFechaConfirmacion() + ". "
                + (findings.isEmpty() ? "No hay hallazgos registrados que coincidan con la consulta en esta versión." : findings)
                + (field.equals("odontogram_missing") ? " Se muestran piezas registradas como EXTRAIDO; no se infiere ausencia a partir de piezas sin datos." : "")
                + (selected.size() > 20 ? ". Muestro los primeros 20 hallazgos." : "");
    }

    private String files(String field, PatientDto patient, UserPrincipal principal) {
        boolean xray = field.equals("radiographs");
        // AttachmentService filters clinical/admin scope and rechecks clinic membership.
        var records = attachments.listByPatient(Long.parseLong(patient.getId()), principal).stream()
                .filter(a -> !xray || "RADIOGRAFIA".equals(a.getTipoArchivo())).toList();
        String label = xray ? "radiografías" : "archivos";
        if (records.isEmpty()) return "No hay " + label + " registrados accesibles para tu sesión en esta clínica.";
        return "Sí, tiene " + records.size() + " " + label + " registrados accesibles para tu sesión. "
                + records.stream().limit(5).map(a -> clean(a.getNombreOriginal()) + " (" + clean(a.getTipoArchivo())
                        + ", registrado: " + clean(a.getFechaCreacion()) + ")").collect(Collectors.joining("; "))
                + (records.size() > 5 ? ". Muestro los primeros 5." : ".")
                + " Fuente: adjuntos del expediente. Se consulta el registro del archivo, no su contenido.";
    }

    private String clinicalHistory(String field, PatientDto patient) {
        var encounters = history.getEncountersByPatient(Long.parseLong(patient.getId()));
        // A newer draft must never be presented as a signed clinical fact.
        var confirmed = encounters.stream().flatMap(e -> e.getVersiones().stream())
                .filter(v -> Boolean.TRUE.equals(v.getEstaConfirmado()))
                .sorted(Comparator.comparing(ClinicalVersionResponseDto::getFechaConfirmacion,
                        Comparator.nullsFirst(Comparator.naturalOrder())).reversed()).toList();
        if (confirmed.isEmpty()) return "No hay versiones clínicas confirmadas disponibles. Hay " + encounters.size()
                + " atenciones registradas; los borradores requieren revisión del odontólogo.";
        var version = confirmed.getFirst();
        if (field.equals("last_attention")) return "Última confirmación clínica registrada: " + version.getFechaConfirmacion()
                + ", atención " + version.getAtencionClinicaId() + ". Fuente: versiones confirmadas; la fecha de firma puede diferir de la fecha de atención.";
        Map<String, Function<ClinicalVersionResponseDto, String>> fields = Map.of(
                "diagnosis", ClinicalVersionResponseDto::getDiagnostico, "treatment", ClinicalVersionResponseDto::getPlanTratamiento,
                "prescriptions", ClinicalVersionResponseDto::getRecetasPrescripciones, "procedures", ClinicalVersionResponseDto::getProcedimientos,
                "evolution", ClinicalVersionResponseDto::getEvolucion, "indications", ClinicalVersionResponseDto::getIndicaciones,
                "examination", ClinicalVersionResponseDto::getExamenClinico, "vitals", ClinicalVersionResponseDto::getSignosVitales);
        String value = field.equals("history")
                ? recorded("Motivo", version.getMotivoConsulta()) + " " + recorded("Diagnóstico", version.getDiagnostico())
                    + " " + recorded("Plan de tratamiento", version.getPlanTratamiento())
                : recorded("Dato solicitado", fields.get(field).apply(version));
        return "Fuente: última versión clínica confirmada, atención " + version.getAtencionClinicaId() + ", versión "
                + version.getNumeroVersion() + ", fecha " + version.getFechaConfirmacion() + ". " + value
                + (field.equals("treatment") ? " El plan describe lo registrado; no hay un estado estructurado que permita confirmar qué tratamientos siguen pendientes." : "");
    }

    private static String recorded(String label, String value) {
        return value == null || value.isBlank() ? label + ": no hay información registrada en esta fuente."
                : label + " (registrado): " + clean(value) + ".";
    }
    private static String clean(String text) {
        if (text == null || text.isBlank()) return "sin especificar";
        String value = text.strip().replaceAll("[\\p{Cntrl}&&[^\\n]]", " ");
        return value.length() > 1800 ? value.substring(0, 1800) + "… (registro abreviado)" : value;
    }
}
