package pe.edu.utp.coronyx.backend.service;

import org.apache.poi.ss.usermodel.*;
import org.apache.poi.ss.util.CellRangeAddress;
import org.apache.poi.ss.util.CellRangeAddressList;
import org.apache.poi.xssf.usermodel.XSSFCellStyle;
import org.apache.poi.xssf.usermodel.XSSFColor;
import org.apache.poi.xssf.usermodel.XSSFSheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;
import pe.edu.utp.coronyx.backend.dto.SupplierExcelDtos.SupplierDto;
import pe.edu.utp.coronyx.backend.dto.SupplierExcelDtos.SupplierImportConfirmResponse;
import pe.edu.utp.coronyx.backend.dto.SupplierExcelDtos.SupplierImportPreviewResponse;
import pe.edu.utp.coronyx.backend.dto.SupplierExcelDtos.SupplierImportRowDto;
import pe.edu.utp.coronyx.backend.model.Clinic;
import pe.edu.utp.coronyx.backend.model.Supplier;
import pe.edu.utp.coronyx.backend.repository.ClinicRepository;
import pe.edu.utp.coronyx.backend.repository.SupplierRepository;
import pe.edu.utp.coronyx.backend.security.UserPrincipal;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.text.Normalizer;
import java.time.OffsetDateTime;
import java.util.*;
import java.util.regex.Pattern;

/**
 * Servicio de importación y exportación masiva de Proveedores en Excel (.xlsx).
 * Soporta tanto la plantilla estandarizada como la hoja 'Proveedores' real de CEMAFROSALUD
 * (incluyendo resolución automática de celdas combinadas en DEPARTAMENTO y RUBRO).
 */
@Service
public class SupplierExcelService {

    public static final String SHEET_SUPPLIERS = "Proveedores";
    public static final String SHEET_INSTRUCTIONS = "Instrucciones";
    public static final long MAX_FILE_SIZE_BYTES = 10L * 1024 * 1024; // 10 MB

    public static final List<String> TEMPLATE_HEADERS = List.of(
            "RUC *",
            "RAZON SOCIAL *",
            "AGENTE RETENEDOR",
            "DIRECCION",
            "TELEFONO",
            "CONTACTO",
            "CORREO",
            "LUGAR DE ENTREGA",
            "PLAZO DE ENTREGA",
            "FORMA DE PAGO",
            "DEPARTAMENTO",
            "RUBRO"
    );

    private static final Pattern RUC_PATTERN = Pattern.compile("^(10|15|17|20)\\d{9}$");
    private static final Pattern EMAIL_PATTERN = Pattern.compile("^[A-Za-z0-9._%+\\-]+@[A-Za-z0-9.\\-]+\\.[A-Za-z]{2,}$");

    private final SupplierRepository supplierRepository;
    private final ClinicRepository clinicRepository;

    public SupplierExcelService(SupplierRepository supplierRepository, ClinicRepository clinicRepository) {
        this.supplierRepository = supplierRepository;
        this.clinicRepository = clinicRepository;
    }

    private Long requireAdminOrReception(UserPrincipal principal, boolean writeAccess) {
        if (principal == null) {
            throw new AccessDeniedException("No se encontró una sesión activa.");
        }
        if (principal.getClinicaId() == null) {
            throw new AccessDeniedException("Acceso denegado: el usuario no tiene una clínica activa asignada.");
        }
        String rol = principal.getRol();
        if (writeAccess) {
            if (!"ADMIN_CLINICA".equalsIgnoreCase(rol)) {
                throw new AccessDeniedException("Acceso denegado: la carga masiva de proveedores está reservada al Administrador de Clínica.");
            }
        } else {
            if (!"ADMIN_CLINICA".equalsIgnoreCase(rol) && !"RECEPCIONISTA".equalsIgnoreCase(rol)) {
                throw new AccessDeniedException("Acceso denegado: no tiene permisos para consultar o exportar proveedores.");
            }
        }
        return principal.getClinicaId();
    }

    @Transactional(readOnly = true)
    public List<SupplierDto> listSuppliers(UserPrincipal principal) {
        Long clinicaId = requireAdminOrReception(principal, false);
        return supplierRepository.findByClinicaIdOrderByRazonSocialAsc(clinicaId)
                .stream()
                .map(this::toDto)
                .toList();
    }

    public byte[] generateTemplate(UserPrincipal principal) {
        requireAdminOrReception(principal, false);
        try (XSSFWorkbook wb = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            XSSFSheet sheet = wb.createSheet(SHEET_SUPPLIERS);
            XSSFCellStyle headerStyle = createHeaderStyle(wb);
            XSSFCellStyle sampleStyle = createZebraStyle(wb, true);

            Row headerRow = sheet.createRow(0);
            headerRow.setHeightInPoints(26);
            for (int i = 0; i < TEMPLATE_HEADERS.size(); i++) {
                Cell cell = headerRow.createCell(i);
                cell.setCellValue(TEMPLATE_HEADERS.get(i));
                cell.setCellStyle(headerStyle);
            }

            String[] sample = {
                    "20601234567",
                    "DENTAL IMPORT PERU S.A.C.",
                    "NO",
                    "Av. Larco 450, Trujillo",
                    "944123456",
                    "Carlos Mendoza",
                    "ventas@dentalimport.pe",
                    "Av. América Norte 238, Trujillo",
                    "24 horas",
                    "CONTADO / TRANSFERENCIA",
                    "LA LIBERTAD",
                    "ESTOMATOLOGIA"
            };
            Row sampleRow = sheet.createRow(1);
            sampleRow.setHeightInPoints(20);
            for (int i = 0; i < sample.length; i++) {
                Cell cell = sampleRow.createCell(i);
                cell.setCellValue(sample[i]);
                cell.setCellStyle(sampleStyle);
            }

            DataValidationHelper dvHelper = sheet.getDataValidationHelper();
            addDropdownValidation(sheet, dvHelper, new String[]{"SI", "NO"}, 1, 500, 2);

            int[] widths = {16, 36, 18, 32, 18, 22, 28, 28, 18, 24, 18, 22};
            for (int i = 0; i < widths.length; i++) {
                sheet.setColumnWidth(i, widths[i] * 256);
            }
            sheet.createFreezePane(0, 1);

            XSSFSheet info = wb.createSheet(SHEET_INSTRUCTIONS);
            Row ih = info.createRow(0);
            ih.setHeightInPoints(24);
            Cell c0 = ih.createCell(0);
            c0.setCellValue("Campo / Regla");
            c0.setCellStyle(headerStyle);
            Cell c1 = ih.createCell(1);
            c1.setCellValue("Descripción");
            c1.setCellStyle(headerStyle);

            String[][] rules = {
                    {"RUC *", "Obligatorio y único por clínica. Exactamente 11 dígitos iniciando con 10, 15, 17 o 20."},
                    {"RAZON SOCIAL *", "Obligatorio (máx. 200 caracteres). Nombre o razón social del proveedor."},
                    {"AGENTE RETENEDOR", "Opcional. Valores aceptados: SI o NO (por defecto NO)."},
                    {"DIRECCION / TELEFONO / CONTACTO / CORREO", "Opcionales. Si se ingresa correo, debe tener formato válido."},
                    {"DEPARTAMENTO / RUBRO", "Opcionales. Compatible con celdas combinadas del archivo original de CEMAFROSALUD."}
            };
            for (int i = 0; i < rules.length; i++) {
                Row row = info.createRow(i + 1);
                row.createCell(0).setCellValue(rules[i][0]);
                row.createCell(1).setCellValue(rules[i][1]);
            }
            info.setColumnWidth(0, 32 * 256);
            info.setColumnWidth(1, 86 * 256);

            wb.write(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new IllegalStateException("No se pudo generar la plantilla Excel de proveedores.", e);
        }
    }

    @Transactional(readOnly = true)
    public byte[] exportSuppliers(UserPrincipal principal) {
        Long clinicaId = requireAdminOrReception(principal, false);
        List<Supplier> suppliers = supplierRepository.findByClinicaIdOrderByRazonSocialAsc(clinicaId);

        try (XSSFWorkbook wb = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            XSSFSheet sheet = wb.createSheet(SHEET_SUPPLIERS);
            XSSFCellStyle headerStyle = createHeaderStyle(wb);
            XSSFCellStyle evenStyle = createZebraStyle(wb, false);
            XSSFCellStyle oddStyle = createZebraStyle(wb, true);

            List<String> headers = List.of(
                    "RUC",
                    "RAZON SOCIAL",
                    "AGENTE RETENEDOR",
                    "DIRECCION",
                    "TELEFONO",
                    "CONTACTO",
                    "CORREO",
                    "LUGAR DE ENTREGA",
                    "PLAZO DE ENTREGA",
                    "FORMA DE PAGO",
                    "DEPARTAMENTO",
                    "RUBRO",
                    "ESTADO"
            );

            Row headerRow = sheet.createRow(0);
            headerRow.setHeightInPoints(26);
            for (int i = 0; i < headers.size(); i++) {
                Cell cell = headerRow.createCell(i);
                cell.setCellValue(headers.get(i));
                cell.setCellStyle(headerStyle);
            }

            int rowIdx = 1;
            for (Supplier s : suppliers) {
                Row row = sheet.createRow(rowIdx);
                row.setHeightInPoints(20);
                XSSFCellStyle st = (rowIdx % 2 == 1) ? evenStyle : oddStyle;
                String[] vals = {
                        safeExcelText(s.ruc),
                        safeExcelText(s.razonSocial),
                        s.agenteRetenedor ? "SI" : "NO",
                        safeExcelText(s.direccion),
                        safeExcelText(s.telefono),
                        safeExcelText(s.contacto),
                        safeExcelText(s.correo),
                        safeExcelText(s.lugarEntrega),
                        safeExcelText(s.plazoEntrega),
                        safeExcelText(s.formaPago),
                        safeExcelText(s.departamento),
                        safeExcelText(s.rubro),
                        s.activo ? "ACTIVO" : "INACTIVO"
                };
                for (int c = 0; c < vals.length; c++) {
                    Cell cell = row.createCell(c);
                    cell.setCellValue(vals[c]);
                    cell.setCellStyle(st);
                }
                rowIdx++;
            }

            int[] widths = {16, 36, 18, 32, 18, 22, 28, 28, 18, 24, 18, 22, 12};
            for (int i = 0; i < widths.length; i++) {
                sheet.setColumnWidth(i, widths[i] * 256);
            }
            sheet.createFreezePane(0, 1);
            sheet.setAutoFilter(new CellRangeAddress(0, Math.max(0, rowIdx - 1), 0, headers.size() - 1));

            wb.write(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new IllegalStateException("No se pudo exportar el archivo Excel de proveedores.", e);
        }
    }

    @Transactional(readOnly = true)
    public SupplierImportPreviewResponse previewImport(MultipartFile file, UserPrincipal principal) {
        Long clinicaId = requireAdminOrReception(principal, true);
        ParsedSuppliersResult parsed = parseAndValidate(file, clinicaId);
        return new SupplierImportPreviewResponse(
                parsed.fileName,
                parsed.sheetName,
                parsed.rows.size(),
                parsed.validCount,
                parsed.errorCount,
                parsed.duplicateCount,
                parsed.warnings,
                parsed.rows
        );
    }

    @Transactional
    public SupplierImportConfirmResponse confirmImport(MultipartFile file, UserPrincipal principal) {
        Long clinicaId = requireAdminOrReception(principal, true);
        Clinic clinic = clinicRepository.findById(clinicaId)
                .orElseThrow(() -> new NoSuchElementException("Clínica no encontrada con ID: " + clinicaId));

        ParsedSuppliersResult parsed = parseAndValidate(file, clinicaId);
        OffsetDateTime now = OffsetDateTime.now();
        List<Supplier> toSave = new ArrayList<>();

        for (SupplierImportRowDto r : parsed.rows) {
            if (!"VALIDA".equals(r.status())) {
                continue;
            }
            Supplier s = new Supplier();
            s.clinica = clinic;
            s.ruc = r.ruc();
            s.razonSocial = r.razonSocial();
            s.agenteRetenedor = r.agenteRetenedor();
            s.direccion = blankToNull(truncate(r.direccion(), 255));
            s.telefono = blankToNull(truncate(r.telefono(), 80));
            s.contacto = blankToNull(truncate(r.contacto(), 150));
            s.correo = blankToNull(truncate(r.correo(), 150));
            s.lugarEntrega = blankToNull(truncate(r.lugarEntrega(), 200));
            s.plazoEntrega = blankToNull(truncate(r.plazoEntrega(), 120));
            s.formaPago = blankToNull(truncate(r.formaPago(), 120));
            s.departamento = blankToNull(truncate(r.departamento(), 80));
            s.rubro = blankToNull(truncate(r.rubro(), 120));
            s.activo = true;
            s.fechaCreacion = now;
            s.fechaActualizacion = now;
            toSave.add(s);
        }

        List<Supplier> saved = toSave.isEmpty() ? List.of() : supplierRepository.saveAll(toSave);
        List<SupplierDto> dtos = saved.stream().map(this::toDto).toList();

        return new SupplierImportConfirmResponse(
                parsed.fileName,
                parsed.sheetName,
                parsed.rows.size(),
                dtos.size(),
                parsed.errorCount,
                parsed.duplicateCount,
                dtos,
                parsed.rows
        );
    }

    // ── Parsing & Validation Engine ──────────────────────────────────────────

    private record ParsedSuppliersResult(
            String fileName,
            String sheetName,
            List<SupplierImportRowDto> rows,
            int validCount,
            int errorCount,
            int duplicateCount,
            List<String> warnings
    ) {
    }

    private record HeaderMatch(int rowIndex, Map<String, Integer> cols) {
    }

    private ParsedSuppliersResult parseAndValidate(MultipartFile file, Long clinicaId) {
        if (file == null || file.isEmpty()) {
            throw new IllegalArgumentException("Debe seleccionar un archivo Excel (.xlsx) no vacío.");
        }
        String fileName = Optional.ofNullable(file.getOriginalFilename()).orElse("proveedores.xlsx");
        if (!fileName.toLowerCase(Locale.ROOT).endsWith(".xlsx")) {
            throw new IllegalArgumentException("Formato no soportado. Por favor suba un archivo Excel con extensión .xlsx.");
        }
        if (file.getSize() > MAX_FILE_SIZE_BYTES) {
            throw new IllegalArgumentException("El archivo supera el tamaño máximo permitido de 10 MB.");
        }

        Set<String> existingRucs = new HashSet<>();
        for (Supplier s : supplierRepository.findByClinicaIdOrderByRazonSocialAsc(clinicaId)) {
            if (s.ruc != null && !s.ruc.isBlank()) {
                existingRucs.add(s.ruc.trim());
            }
        }

        List<String> warnings = new ArrayList<>();
        List<SupplierImportRowDto> results = new ArrayList<>();
        Set<String> seenInFile = new HashSet<>();
        int validCount = 0;
        int errorCount = 0;
        int duplicateCount = 0;

        try (InputStream is = file.getInputStream(); Workbook workbook = WorkbookFactory.create(is)) {
            Sheet sheet = selectSuppliersSheet(workbook);
            if (sheet == null || sheet.getPhysicalNumberOfRows() == 0) {
                throw new IllegalArgumentException("El archivo Excel no contiene hojas o está vacío.");
            }

            HeaderMatch header = findHeaderRow(sheet);
            if (header == null) {
                throw new IllegalArgumentException(
                        "No se encontraron las columnas requeridas ('RUC' y 'RAZON SOCIAL') en la hoja '" + sheet.getSheetName() + "'."
                );
            }

            Map<String, Integer> cols = header.cols();
            // En el Excel real de CEMAFROSALUD la columna O (índice 14) guarda el RUBRO en celdas combinadas aunque el encabezado esté vacío
            if (!cols.containsKey("rubro") && cols.containsKey("departamento")) {
                cols.put("rubro", cols.get("departamento") + 1);
            }

            DataFormatter formatter = new DataFormatter(Locale.ROOT);
            FormulaEvaluator evaluator = workbook.getCreationHelper().createFormulaEvaluator();
            List<CellRangeAddress> mergedRegions = sheet.getMergedRegions();

            int firstDataRow = header.rowIndex() + 1;
            int lastRow = sheet.getLastRowNum();

            for (int r = firstDataRow; r <= lastRow; r++) {
                Row row = sheet.getRow(r);
                if (row == null) continue;

                String ruc = getMergedOrCellString(sheet, row, r, cols.get("ruc"), mergedRegions, formatter, evaluator)
                        .replaceAll("[\\s\\-.]", "");
                String razonSocial = getMergedOrCellString(sheet, row, r, cols.get("razon_social"), mergedRegions, formatter, evaluator);

                // Ignorar filas vacías o separadoras donde tanto RUC como Razón Social están vacíos
                if (ruc.isBlank() && razonSocial.isBlank()) {
                    continue;
                }
                // Ignorar encabezados repetidos
                if (normalizeHeader(ruc).equals("ruc") && normalizeHeader(razonSocial).contains("razon")) {
                    continue;
                }

                String rawRetenedor = getMergedOrCellString(sheet, row, r, cols.get("agente_retenedor"), mergedRegions, formatter, evaluator).toUpperCase(Locale.ROOT);
                boolean agenteRetenedor = rawRetenedor.equals("SI") || rawRetenedor.equals("SÍ") || rawRetenedor.equals("TRUE") || rawRetenedor.equals("1");
                String direccion = getMergedOrCellString(sheet, row, r, cols.get("direccion"), mergedRegions, formatter, evaluator);
                String telefono = getMergedOrCellString(sheet, row, r, cols.get("telefono"), mergedRegions, formatter, evaluator);
                String contacto = getMergedOrCellString(sheet, row, r, cols.get("contacto"), mergedRegions, formatter, evaluator);
                String correo = extractFirstEmail(getMergedOrCellString(sheet, row, r, cols.get("correo"), mergedRegions, formatter, evaluator));
                String lugarEntrega = getMergedOrCellString(sheet, row, r, cols.get("lugar_entrega"), mergedRegions, formatter, evaluator);
                String plazoEntrega = getMergedOrCellString(sheet, row, r, cols.get("plazo_entrega"), mergedRegions, formatter, evaluator);
                String formaPago = getMergedOrCellString(sheet, row, r, cols.get("forma_pago"), mergedRegions, formatter, evaluator);
                String departamento = getMergedOrCellString(sheet, row, r, cols.get("departamento"), mergedRegions, formatter, evaluator);
                String rubro = getMergedOrCellString(sheet, row, r, cols.get("rubro"), mergedRegions, formatter, evaluator);

                int excelRowNumber = r + 1;
                List<String> rowErrors = new ArrayList<>();
                boolean isDuplicate = false;

                // 1. RUC obligatorio y válido
                if (ruc.isBlank()) {
                    rowErrors.add("El campo 'RUC' es obligatorio.");
                } else if (!RUC_PATTERN.matcher(ruc).matches()) {
                    rowErrors.add("RUC inválido ('" + ruc + "'). Debe tener 11 dígitos iniciando en 10, 15, 17 o 20.");
                }

                // 2. Razón social obligatoria
                if (razonSocial.isBlank()) {
                    rowErrors.add("El campo 'RAZON SOCIAL' es obligatorio.");
                } else if (razonSocial.length() > 200) {
                    rowErrors.add("'RAZON SOCIAL' supera el máximo de 200 caracteres.");
                }

                // 3. Correo opcional pero válido si se ingresa
                if (!correo.isBlank() && !EMAIL_PATTERN.matcher(correo).matches()) {
                    rowErrors.add("Correo electrónico inválido ('" + correo + "').");
                }

                // 4. Duplicados por RUC
                if (!ruc.isBlank() && RUC_PATTERN.matcher(ruc).matches()) {
                    if (existingRucs.contains(ruc)) {
                        isDuplicate = true;
                        rowErrors.add("Ya existe un proveedor registrado con RUC " + ruc + " en esta clínica.");
                    } else if (seenInFile.contains(ruc)) {
                        isDuplicate = true;
                        rowErrors.add("RUC " + ruc + " duplicado dentro del mismo archivo Excel.");
                    }
                }

                String status;
                if (isDuplicate) {
                    status = "DUPLICADO";
                    duplicateCount++;
                } else if (!rowErrors.isEmpty()) {
                    status = "ERROR";
                    errorCount++;
                } else {
                    status = "VALIDA";
                    validCount++;
                    seenInFile.add(ruc);
                }

                results.add(new SupplierImportRowDto(
                        excelRowNumber,
                        status,
                        ruc,
                        razonSocial,
                        agenteRetenedor,
                        direccion,
                        telefono,
                        contacto,
                        correo,
                        lugarEntrega,
                        plazoEntrega,
                        formaPago,
                        departamento,
                        rubro,
                        rowErrors
                ));
            }

            if (results.isEmpty()) {
                warnings.add("No se encontraron filas de proveedores debajo de los encabezados.");
            }
            if (errorCount > 0) {
                warnings.add(errorCount + " fila(s) tienen RUC incompleto/inválido o errores de formato y serán omitidas.");
            }
            if (duplicateCount > 0) {
                warnings.add(duplicateCount + " fila(s) tienen RUC ya registrado o repetido y serán omitidas.");
            }

            return new ParsedSuppliersResult(fileName, sheet.getSheetName(), results, validCount, errorCount, duplicateCount, warnings);
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalArgumentException("No se pudo leer el archivo Excel (.xlsx) de proveedores. Verifique que no esté dañado.");
        }
    }

    private Sheet selectSuppliersSheet(Workbook workbook) {
        for (int i = 0; i < workbook.getNumberOfSheets(); i++) {
            String name = workbook.getSheetName(i).toLowerCase(Locale.ROOT);
            if (name.contains("proveedor")) {
                return workbook.getSheetAt(i);
            }
        }
        return workbook.getNumberOfSheets() > 0 ? workbook.getSheetAt(0) : null;
    }

    private HeaderMatch findHeaderRow(Sheet sheet) {
        int start = Math.max(0, sheet.getFirstRowNum());
        int maxScan = Math.min(sheet.getLastRowNum(), start + 10);
        DataFormatter formatter = new DataFormatter(Locale.ROOT);
        for (int r = start; r <= maxScan; r++) {
            Row row = sheet.getRow(r);
            if (row == null) continue;
            Map<String, Integer> map = new HashMap<>();
            for (int c = row.getFirstCellNum(); c < row.getLastCellNum(); c++) {
                if (c < 0) continue;
                Cell cell = row.getCell(c);
                if (cell == null) continue;
                String norm = normalizeHeader(formatter.formatCellValue(cell));
                if (norm.isBlank()) continue;
                if (norm.equals("ruc")) map.putIfAbsent("ruc", c);
                else if (norm.contains("razon") && norm.contains("social")) map.putIfAbsent("razon_social", c);
                else if (norm.contains("retenedor")) map.putIfAbsent("agente_retenedor", c);
                else if (norm.contains("direccion")) map.putIfAbsent("direccion", c);
                else if (norm.contains("telefono") || norm.contains("celular")) map.putIfAbsent("telefono", c);
                else if (norm.contains("contacto")) map.putIfAbsent("contacto", c);
                else if (norm.contains("correo") || norm.contains("email")) map.putIfAbsent("correo", c);
                else if (norm.contains("lugar") && norm.contains("entrega")) map.putIfAbsent("lugar_entrega", c);
                else if (norm.contains("plazo") && norm.contains("entrega")) map.putIfAbsent("plazo_entrega", c);
                else if (norm.contains("forma") && norm.contains("pago")) map.putIfAbsent("forma_pago", c);
                else if (norm.contains("departamento")) map.putIfAbsent("departamento", c);
                else if (norm.contains("rubro") || norm.contains("categoria")) map.putIfAbsent("rubro", c);
            }
            if (map.containsKey("ruc") && map.containsKey("razon_social")) {
                return new HeaderMatch(r, map);
            }
        }
        return null;
    }

    private String getMergedOrCellString(
            Sheet sheet,
            Row row,
            int rowIdx,
            Integer col,
            List<CellRangeAddress> mergedRegions,
            DataFormatter formatter,
            FormulaEvaluator evaluator) {
        if (col == null) return "";
        String direct = getCellString(row, col, formatter, evaluator);
        if (!direct.isBlank()) return direct;
        for (CellRangeAddress region : mergedRegions) {
            if (region.isInRange(rowIdx, col)) {
                Row firstRow = sheet.getRow(region.getFirstRow());
                if (firstRow != null) {
                    return getCellString(firstRow, region.getFirstColumn(), formatter, evaluator);
                }
            }
        }
        return "";
    }

    private String getCellString(Row row, Integer col, DataFormatter formatter, FormulaEvaluator evaluator) {
        if (col == null) return "";
        Cell cell = row.getCell(col);
        if (cell == null) return "";
        try {
            if (cell.getCellType() == CellType.NUMERIC && !DateUtil.isCellDateFormatted(cell)) {
                double num = cell.getNumericCellValue();
                if (num == Math.floor(num) && !Double.isInfinite(num)) {
                    return String.valueOf((long) num);
                }
            }
            if (cell.getCellType() == CellType.FORMULA) {
                return formatter.formatCellValue(cell, evaluator).trim();
            }
            return formatter.formatCellValue(cell).trim();
        } catch (Exception e) {
            return "";
        }
    }

    private String extractFirstEmail(String raw) {
        if (raw == null || raw.isBlank()) return "";
        String cleaned = raw.trim().toLowerCase(Locale.ROOT);
        if (cleaned.equals("-") || cleaned.equals("n/a") || cleaned.equals("no tiene")) return "";
        if (cleaned.contains("/")) cleaned = cleaned.split("/")[0].trim();
        else if (cleaned.contains(";")) cleaned = cleaned.split(";")[0].trim();
        else if (cleaned.contains(",")) cleaned = cleaned.split(",")[0].trim();
        return cleaned;
    }

    private String normalizeHeader(String raw) {
        if (raw == null) return "";
        String noAccents = Normalizer.normalize(raw, Normalizer.Form.NFD)
                .replaceAll("\\p{InCombiningDiacriticalMarks}+", "");
        return noAccents.toLowerCase(Locale.ROOT)
                .replace("*", "")
                .replaceAll("\\(.*?\\)", "")
                .replaceAll("[^a-z0-9]+", "_")
                .replaceAll("^_|_$", "");
    }

    private String safeExcelText(String value) {
        if (value == null) return "";
        String trimmed = value.trim();
        if (!trimmed.isEmpty() && "=+-@".indexOf(trimmed.charAt(0)) >= 0) {
            return "'" + trimmed;
        }
        return trimmed;
    }

    private String blankToNull(String value) {
        return (value == null || value.isBlank()) ? null : value.trim();
    }

    private String truncate(String s, int max) {
        if (s == null) return "";
        return s.length() <= max ? s : s.substring(0, max);
    }

    private void addDropdownValidation(XSSFSheet sheet, DataValidationHelper helper, String[] values, int firstRow, int lastRow, int col) {
        DataValidationConstraint constraint = helper.createExplicitListConstraint(values);
        CellRangeAddressList addressList = new CellRangeAddressList(firstRow, lastRow, col, col);
        DataValidation validation = helper.createValidation(constraint, addressList);
        validation.setShowErrorBox(true);
        sheet.addValidationData(validation);
    }

    private XSSFCellStyle createHeaderStyle(XSSFWorkbook wb) {
        XSSFCellStyle style = wb.createCellStyle();
        style.setFillForegroundColor(new XSSFColor(new byte[]{(byte) 11, (byte) 61, (byte) 58}, null));
        style.setFillPattern(FillPatternType.SOLID_FOREGROUND);
        style.setAlignment(HorizontalAlignment.CENTER);
        style.setVerticalAlignment(VerticalAlignment.CENTER);
        style.setWrapText(true);
        Font font = wb.createFont();
        font.setBold(true);
        font.setColor(IndexedColors.WHITE.getIndex());
        font.setFontHeightInPoints((short) 10);
        style.setFont(font);
        return style;
    }

    private XSSFCellStyle createZebraStyle(XSSFWorkbook wb, boolean shaded) {
        XSSFCellStyle style = wb.createCellStyle();
        if (shaded) {
            style.setFillForegroundColor(new XSSFColor(new byte[]{(byte) 241, (byte) 245, (byte) 249}, null));
            style.setFillPattern(FillPatternType.SOLID_FOREGROUND);
        }
        style.setVerticalAlignment(VerticalAlignment.CENTER);
        style.setBorderBottom(BorderStyle.THIN);
        style.setBottomBorderColor(IndexedColors.GREY_25_PERCENT.getIndex());
        return style;
    }

    private SupplierDto toDto(Supplier s) {
        return new SupplierDto(
                s.id != null ? String.valueOf(s.id) : null,
                s.ruc,
                s.razonSocial,
                s.agenteRetenedor,
                s.direccion,
                s.telefono,
                s.contacto,
                s.correo,
                s.lugarEntrega,
                s.plazoEntrega,
                s.formaPago,
                s.departamento,
                s.rubro,
                s.activo
        );
    }
}
