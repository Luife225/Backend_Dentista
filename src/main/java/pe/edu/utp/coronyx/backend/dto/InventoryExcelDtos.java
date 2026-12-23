package pe.edu.utp.coronyx.backend.dto;

import java.math.BigDecimal;
import java.util.List;

/**
 * DTOs para la carga masiva y exportación de Inventario / Bienes y Servicios en Excel (.xlsx).
 */
public final class InventoryExcelDtos {

    private InventoryExcelDtos() {
    }

    public record InventoryImportRowDto(
            int rowNumber,
            String status, // VALIDA | ERROR | DUPLICADO | OMITIDA_SERVICIO
            String codigo,
            String unidadMedida,
            String descripcion,
            BigDecimal precioUnitario,
            String categoria,
            String presentacion,
            String clasificacion,
            String tipoItem, // INSUMO_FISICO | SERVICIO_PROCEDIMIENTO
            int stockInicial,
            String proveedor,
            List<String> errors
    ) {
    }

    public record InventoryImportPreviewResponse(
            String fileName,
            String sheetName,
            int totalRows,
            int validRows,
            int errorRows,
            int duplicateRows,
            int omittedServices,
            List<String> warnings,
            List<InventoryImportRowDto> rows
    ) {
    }

    public record InventoryImportConfirmResponse(
            String fileName,
            String sheetName,
            String loteId,
            int totalRows,
            int importedRows,
            int skippedErrorRows,
            int skippedDuplicateRows,
            int skippedServiceRows,
            List<InventoryImportRowDto> rows
    ) {
    }
}
