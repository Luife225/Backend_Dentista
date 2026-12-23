package pe.edu.utp.coronyx.backend.dto;

import java.util.List;

/**
 * DTOs para la carga masiva (previsualización, validación e importación) de pacientes en Excel (.xlsx).
 */
public final class PatientExcelDtos {

    private PatientExcelDtos() {
    }

    public record PatientImportRowDto(
            int rowNumber,
            String status, // VALIDA | ERROR | DUPLICADO
            boolean datosIncompletos,
            String tipoDocumento,
            String numeroDocumento,
            String nombres,
            String apellidos,
            String fechaNacimiento,
            String cumpleanosParcial,
            String telefono,
            String correo,
            String ciudad,
            String direccion,
            String tipoSangre,
            String seguro,
            String alergias,
            String antecedentesMedicos,
            String medicamentos,
            List<String> errors
    ) {
    }

    public record PatientImportPreviewResponse(
            String fileName,
            int totalRows,
            int validRows,
            int recoveredIncompleteRows,
            int errorRows,
            int duplicateRows,
            List<String> warnings,
            List<PatientImportRowDto> rows
    ) {
    }

    public record PatientImportConfirmResponse(
            String fileName,
            int totalRows,
            int importedCount,
            int recoveredIncompleteCount,
            int skippedErrorCount,
            int skippedDuplicateCount,
            List<PatientDto> importedPatients,
            List<PatientImportRowDto> rowResults
    ) {
    }
}
