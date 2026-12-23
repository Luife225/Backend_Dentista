package pe.edu.utp.coronyx.backend.dto;

import java.util.List;

/**
 * DTOs para la gestión, carga masiva y exportación de Proveedores en Excel (.xlsx).
 */
public final class SupplierExcelDtos {

    private SupplierExcelDtos() {
    }

    public record SupplierDto(
            String id,
            String ruc,
            String razonSocial,
            boolean agenteRetenedor,
            String direccion,
            String telefono,
            String contacto,
            String correo,
            String lugarEntrega,
            String plazoEntrega,
            String formaPago,
            String departamento,
            String rubro,
            boolean activo
    ) {
    }

    public record SupplierImportRowDto(
            int rowNumber,
            String status, // VALIDA | ERROR | DUPLICADO
            String ruc,
            String razonSocial,
            boolean agenteRetenedor,
            String direccion,
            String telefono,
            String contacto,
            String correo,
            String lugarEntrega,
            String plazoEntrega,
            String formaPago,
            String departamento,
            String rubro,
            List<String> errors
    ) {
    }

    public record SupplierImportPreviewResponse(
            String fileName,
            String sheetName,
            int totalRows,
            int validRows,
            int errorRows,
            int duplicateRows,
            List<String> warnings,
            List<SupplierImportRowDto> rows
    ) {
    }

    public record SupplierImportConfirmResponse(
            String fileName,
            String sheetName,
            int totalRows,
            int importedRows,
            int skippedErrorRows,
            int skippedDuplicateRows,
            List<SupplierDto> importedSuppliers,
            List<SupplierImportRowDto> rows
    ) {
    }
}
