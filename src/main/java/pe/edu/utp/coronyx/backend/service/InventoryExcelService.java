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
import pe.edu.utp.coronyx.backend.dto.InventoryExcelDtos.InventoryImportConfirmResponse;
import pe.edu.utp.coronyx.backend.dto.InventoryExcelDtos.InventoryImportPreviewResponse;
import pe.edu.utp.coronyx.backend.dto.InventoryExcelDtos.InventoryImportRowDto;
import pe.edu.utp.coronyx.backend.model.CatalogImportBatch;
import pe.edu.utp.coronyx.backend.model.Clinic;
import pe.edu.utp.coronyx.backend.model.InventoryItem;
import pe.edu.utp.coronyx.backend.repository.CatalogImportBatchRepository;
import pe.edu.utp.coronyx.backend.repository.ClinicRepository;
import pe.edu.utp.coronyx.backend.repository.InventoryItemRepository;
import pe.edu.utp.coronyx.backend.security.UserPrincipal;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.text.Normalizer;
import java.time.OffsetDateTime;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Servicio de importación y exportación masiva de Inventario (BIEN&SERVICIOS) en Excel (.xlsx).
 * Soporta tanto la plantilla estandarizada de Coronyx como la hoja real 'BIEN&SERVICIOS' de CEMAFROSALUD.
 */
@Service
public class InventoryExcelService {

    public static final String SHEET_TEMPLATE = "BIEN&SERVICIOS";
    public static final String SHEET_INSTRUCTIONS = "Instrucciones";
    public static final long MAX_FILE_SIZE_BYTES = 10L * 1024 * 1024; // 10 MB

    public static final List<String> TEMPLATE_HEADERS = List.of(
            "CODIGO *",
            "U.M.",
            "DESCRIPCION *",
            "Precios Unitario",
            "CATEGORIA",
            "PRESENTACION",
            "CLASIFICACION",
            "STOCK INICIAL",
            "PROVEEDOR"
    );

    private static final String[] VALID_PRESENTATIONS = {"UNIDAD", "CAJA", "ENVASE"};
    private static final String[] VALID_CLASSIFICATIONS = {"CONSUMIBLE", "REUTILIZABLE"};

    private static final Set<String> CLINICAL_SERVICE_KEYWORDS = Set.of(
            "CURACION", "TRATAMIENTO", "ENDODONCIA", "EXTRACCION", "CONSULTA",
            "BLANQUEAMIENTO", "PROFILAXIS", "IMPLANTE", "RADIOGRAFIA", "CIRUGIA",
            "SESION", "RESTAURACION", "ORTODONCIA", "CORONA", "DIAGNOSTICO",
            "PULPECTOMIA", "PULPOTOMIA", "DESTARTRAJE", "EXODONCIA", "OBTURACION",
            "SELLANTE", "FLUORIZACION", "PROTESIS", "CARILLA", "INCRUSTACION"
    );

    private static final Set<String> REUSABLE_KEYWORDS = Set.of(
            "PINZA", "ESPEJO", "EXPLORADOR", "TURBINA", "MICROMOTOR", "FORCEPS",
            "INSTRUMENTAL", "ALICATE", "PORTA", "TIJERA", "BANDEJA", "CURETA",
            "ESPONJERO", "ELEVADOR", "SINDESMOTOMO", "LIMA", "PIEZA DE MANO", "AUTOCLAVE"
    );

    private static final Pattern CONTENT_PATTERN = Pattern.compile(
            "(?i)(?:x|de)?\\s*(\\d+\\s*(?:ml|mg|gr|piezas|guantes|unidades|und|hojas|tabletas|tubos|ampollas|carpules|pares))"
    );

    private final InventoryItemRepository itemRepository;
    private final CatalogImportBatchRepository batchRepository;
    private final ClinicRepository clinicRepository;

    public InventoryExcelService(
            InventoryItemRepository itemRepository,
            CatalogImportBatchRepository batchRepository,
            ClinicRepository clinicRepository) {
        this.itemRepository = itemRepository;
        this.batchRepository = batchRepository;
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
                throw new AccessDeniedException("Acceso denegado: la carga masiva de inventario está reservada al Administrador de Clínica.");
            }
        } else {
            if (!"ADMIN_CLINICA".equalsIgnoreCase(rol) && !"RECEPCIONISTA".equalsIgnoreCase(rol)) {
                throw new AccessDeniedException("Acceso denegado: no tiene permisos para exportar el inventario.");
            }
        }
        return principal.getClinicaId();
    }

    /**
     * Genera la plantilla oficial .xlsx compatible con BIEN&SERVICIOS de CEMAFROSALUD.
     */
    public byte[] generateTemplate(UserPrincipal principal) {
        requireAdminOrReception(principal, false);
        try (XSSFWorkbook wb = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            XSSFSheet sheet = wb.createSheet(SHEET_TEMPLATE);
            XSSFCellStyle headerStyle = createHeaderStyle(wb);
            XSSFCellStyle sampleStyle = createZebraStyle(wb, true);

            Row headerRow = sheet.createRow(0);
            headerRow.setHeightInPoints(26);
            for (int i = 0; i < TEMPLATE_HEADERS.size(); i++) {
                Cell cell = headerRow.createCell(i);
                cell.setCellValue(TEMPLATE_HEADERS.get(i));
                cell.setCellStyle(headerStyle);
            }

            String[][] samples = {
                    {"GUANDESC", "CAJA", "Guantes de Nitrilo Descartables x 100 unidades (Talla M)", "28.50", "BIOSEGURIDAD", "CAJA", "CONSUMIBLE", "10", "DENTAL PERU SAC"},
                    {"ANESTLID", "CAJA", "Anestesia Lidocaína 2% con Epinefrina x 50 carpules", "95.00", "ANESTESIA", "CAJA", "CONSUMIBLE", "5", "FARMADENT EIRL"},
                    {"INSTESP1", "UND", "Espejo Bucal N° 5 Acero Inoxidable con Mango", "18.00", "INSTRUMENTAL", "UNIDAD", "REUTILIZABLE", "12", "DENTAL PERU SAC"}
            };

            for (int r = 0; r < samples.length; r++) {
                Row row = sheet.createRow(r + 1);
                row.setHeightInPoints(20);
                for (int c = 0; c < samples[r].length; c++) {
                    Cell cell = row.createCell(c);
                    cell.setCellValue(samples[r][c]);
                    cell.setCellStyle(sampleStyle);
                }
            }

            DataValidationHelper dvHelper = sheet.getDataValidationHelper();
            addDropdownValidation(sheet, dvHelper, VALID_PRESENTATIONS, 1, 1000, 5);
            addDropdownValidation(sheet, dvHelper, VALID_CLASSIFICATIONS, 1, 1000, 6);

            int[] widths = {18, 12, 48, 18, 22, 16, 18, 15, 26};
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
                    {"CODIGO *", "Obligatorio y único por clínica (máx. 80 caracteres). Ej.: GUANDESC, 99000001."},
                    {"DESCRIPCION *", "Obligatorio y único por clínica (máx. 200 caracteres). Nombre del insumo o equipo."},
                    {"U.M.", "Opcional. Unidad de medida (UND, CAJA, FCO, PZA, SER). Si se deja vacío se asigna UND."},
                    {"Precios Unitario", "Opcional. Número decimal positivo (ej. 28.50). Si se deja vacío se guarda en 0.00."},
                    {"PRESENTACION", "Opcional. UNIDAD, CAJA o ENVASE. Si no se indica, se infiere automáticamente desde U.M."},
                    {"CLASIFICACION", "Opcional. CONSUMIBLE o REUTILIZABLE. Se infiere automáticamente para instrumental."},
                    {"Compatibilidad CEMAFROSALUD", "También puede subir directamente su archivo original con la hoja 'BIEN&SERVICIOS'. Los títulos de sección se detectan como categorías y los códigos CPMS (Dxxxx) se filtran automáticamente salvo que active 'Incluir servicios clínicos'."}
            };
            for (int i = 0; i < rules.length; i++) {
                Row row = info.createRow(i + 1);
                row.createCell(0).setCellValue(rules[i][0]);
                row.createCell(1).setCellValue(rules[i][1]);
            }
            info.setColumnWidth(0, 28 * 256);
            info.setColumnWidth(1, 90 * 256);

            wb.write(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new IllegalStateException("No se pudo generar la plantilla Excel de inventario.", e);
        }
    }

    /**
     * Exporta todo el inventario de la clínica en formato Excel (.xlsx) alineado a BIEN&SERVICIOS.
     */
    @Transactional(readOnly = true)
    public byte[] exportInventory(UserPrincipal principal) {
        Long clinicaId = requireAdminOrReception(principal, false);
        List<InventoryItem> items = itemRepository.findByClinicaIdOrderByNombreAsc(clinicaId);

        try (XSSFWorkbook wb = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            XSSFSheet sheet = wb.createSheet(SHEET_TEMPLATE);
            XSSFCellStyle headerStyle = createHeaderStyle(wb);
            XSSFCellStyle evenStyle = createZebraStyle(wb, false);
            XSSFCellStyle oddStyle = createZebraStyle(wb, true);

            List<String> headers = List.of(
                    "CODIGO",
                    "U.M.",
                    "DESCRIPCION",
                    "PRECIO UNITARIO",
                    "CATEGORIA",
                    "PRESENTACION",
                    "CLASIFICACION",
                    "STOCK CERRADO",
                    "STOCK EN USO",
                    "STOCK TOTAL",
                    "STOCK MINIMO",
                    "PROVEEDOR",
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
            for (InventoryItem item : items) {
                Row row = sheet.createRow(rowIdx);
                row.setHeightInPoints(20);
                XSSFCellStyle st = (rowIdx % 2 == 1) ? evenStyle : oddStyle;
                String[] vals = {
                        safeExcelText(item.codigo),
                        safeExcelText(item.unidad != null ? item.unidad.toUpperCase(Locale.ROOT) : "UND"),
                        safeExcelText(item.nombre),
                        item.costoUnitario != null ? item.costoUnitario.setScale(2, RoundingMode.HALF_UP).toPlainString() : "0.00",
                        safeExcelText(item.categoria),
                        safeExcelText(item.presentacion),
                        safeExcelText(item.clasificacion),
                        String.valueOf(item.stockCerrado),
                        String.valueOf(item.stockEnUso),
                        String.valueOf(item.stock),
                        String.valueOf(item.stockMinimo),
                        safeExcelText(item.proveedor),
                        item.activo ? "ACTIVO" : "INACTIVO"
                };
                for (int c = 0; c < vals.length; c++) {
                    Cell cell = row.createCell(c);
                    cell.setCellValue(vals[c]);
                    cell.setCellStyle(st);
                }
                rowIdx++;
            }

            int[] widths = {18, 12, 48, 16, 22, 16, 16, 15, 14, 14, 14, 24, 12};
            for (int i = 0; i < widths.length; i++) {
                sheet.setColumnWidth(i, widths[i] * 256);
            }
            sheet.createFreezePane(0, 1);
            sheet.setAutoFilter(new CellRangeAddress(0, Math.max(0, rowIdx - 1), 0, headers.size() - 1));

            wb.write(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new IllegalStateException("No se pudo exportar el archivo Excel de inventario.", e);
        }
    }

    /**
     * Lee y valida la hoja BIEN&SERVICIOS sin modificar la base de datos.
     */
    @Transactional(readOnly = true)
    public InventoryImportPreviewResponse previewImport(MultipartFile file, boolean includeServices, UserPrincipal principal) {
        Long clinicaId = requireAdminOrReception(principal, true);
        ParsedInventoryResult parsed = parseAndValidate(file, clinicaId, includeServices);
        return new InventoryImportPreviewResponse(
                parsed.fileName,
                parsed.sheetName,
                parsed.rows.size(),
                parsed.validCount,
                parsed.errorCount,
                parsed.duplicateCount,
                parsed.omittedServices,
                parsed.warnings,
                parsed.rows
        );
    }

    /**
     * Re-valida e importa únicamente las filas válidas a inventario_insumo, registrando el lote auditable.
     */
    @Transactional
    public InventoryImportConfirmResponse confirmImport(MultipartFile file, boolean includeServices, UserPrincipal principal) {
        Long clinicaId = requireAdminOrReception(principal, true);
        Clinic clinic = clinicRepository.findById(clinicaId)
                .orElseThrow(() -> new NoSuchElementException("Clínica no encontrada con ID: " + clinicaId));

        ParsedInventoryResult parsed = parseAndValidate(file, clinicaId, includeServices);
        OffsetDateTime now = OffsetDateTime.now();
        List<InventoryItem> toSave = new ArrayList<>();

        for (InventoryImportRowDto r : parsed.rows) {
            if (!"VALIDA".equals(r.status())) {
                continue;
            }
            InventoryItem item = new InventoryItem();
            item.clinica = clinic;
            item.codigo = truncate(r.codigo(), 80);
            item.nombre = truncate(r.descripcion(), 160);
            item.categoria = truncate(r.categoria() != null && !r.categoria().isBlank() ? r.categoria() : "Material dental", 80);
            item.unidad = truncate(r.unidadMedida() != null && !r.unidadMedida().isBlank() ? r.unidadMedida().toLowerCase(Locale.ROOT) : "unidad", 40);
            item.presentacion = r.presentacion();
            item.clasificacion = r.clasificacion();
            item.contenidoDescriptivo = extractContentDescription(r.descripcion());
            item.costoUnitario = r.precioUnitario() != null ? r.precioUnitario() : BigDecimal.ZERO;
            int stockInit = Math.max(0, r.stockInicial());
            item.stockCerrado = stockInit;
            item.stockEnUso = 0;
            item.stock = stockInit;
            item.stockMinimo = 0;
            item.proveedor = (r.proveedor() != null && !r.proveedor().isBlank()) ? truncate(r.proveedor(), 160) : null;
            item.activo = true;
            item.fechaCreacion = now;
            toSave.add(item);
        }

        List<InventoryItem> saved = toSave.isEmpty() ? List.of() : itemRepository.saveAll(toSave);

        String loteId = "excel-inv-" + UUID.randomUUID().toString().substring(0, 8);
        if (principal.getMembership() != null) {
            CatalogImportBatch batch = new CatalogImportBatch();
            batch.clinica = clinic;
            batch.loteId = loteId;
            batch.nombreArchivo = truncate(parsed.fileName, 200);
            batch.hoja = truncate(parsed.sheetName, 80);
            batch.totalFilas = parsed.rows.size();
            batch.filasImportadas = saved.size();
            batch.creadoPor = principal.getMembership();
            batch.fechaCreacion = now;
            batchRepository.save(batch);
        }

        return new InventoryImportConfirmResponse(
                parsed.fileName,
                parsed.sheetName,
                loteId,
                parsed.rows.size(),
                saved.size(),
                parsed.errorCount,
                parsed.duplicateCount,
                parsed.omittedServices,
                parsed.rows
        );
    }

    // ── Parsing & Validation Engine ──────────────────────────────────────────

    private record ParsedInventoryResult(
            String fileName,
            String sheetName,
            List<InventoryImportRowDto> rows,
            int validCount,
            int errorCount,
            int duplicateCount,
            int omittedServices,
            List<String> warnings
    ) {
    }

    private record HeaderMatch(int rowIndex, Map<String, Integer> cols) {
    }

    private ParsedInventoryResult parseAndValidate(MultipartFile file, Long clinicaId, boolean includeServices) {
        if (file == null || file.isEmpty()) {
            throw new IllegalArgumentException("Debe seleccionar un archivo Excel (.xlsx) no vacío.");
        }
        String fileName = Optional.ofNullable(file.getOriginalFilename()).orElse("inventario.xlsx");
        if (!fileName.toLowerCase(Locale.ROOT).endsWith(".xlsx")) {
            throw new IllegalArgumentException("Formato no soportado. Por favor suba un archivo Excel con extensión .xlsx.");
        }
        if (file.getSize() > MAX_FILE_SIZE_BYTES) {
            throw new IllegalArgumentException("El archivo supera el tamaño máximo permitido de 10 MB.");
        }

        List<InventoryItem> existingItems = itemRepository.findByClinicaIdOrderByNombreAsc(clinicaId);
        Set<String> existingCodes = new HashSet<>();
        Set<String> existingNames = new HashSet<>();
        for (InventoryItem it : existingItems) {
            if (it.codigo != null && !it.codigo.isBlank()) existingCodes.add(it.codigo.trim().toUpperCase(Locale.ROOT));
            if (it.nombre != null && !it.nombre.isBlank()) existingNames.add(it.nombre.trim().toUpperCase(Locale.ROOT));
        }

        List<String> warnings = new ArrayList<>();
        List<InventoryImportRowDto> results = new ArrayList<>();
        Set<String> seenCodes = new HashSet<>();
        Set<String> seenNames = new HashSet<>();
        int validCount = 0;
        int errorCount = 0;
        int duplicateCount = 0;
        int omittedServices = 0;

        try (InputStream is = file.getInputStream(); Workbook workbook = WorkbookFactory.create(is)) {
            Sheet sheet = selectInventorySheet(workbook);
            if (sheet == null || sheet.getPhysicalNumberOfRows() == 0) {
                throw new IllegalArgumentException("El archivo Excel no contiene hojas o está vacío.");
            }

            HeaderMatch header = findHeaderRow(sheet);
            if (header == null) {
                throw new IllegalArgumentException(
                        "No se encontraron las columnas requeridas ('CODIGO' y 'DESCRIPCION') en la hoja '" + sheet.getSheetName() + "'. " +
                        "Suba el archivo de CEMAFROSALUD (hoja BIEN&SERVICIOS) o la plantilla oficial."
                );
            }

            Map<String, Integer> cols = header.cols();
            DataFormatter formatter = new DataFormatter(Locale.ROOT);
            FormulaEvaluator evaluator = workbook.getCreationHelper().createFormulaEvaluator();

            String currentSectionCategory = "Material dental";
            int firstDataRow = header.rowIndex() + 1;
            int lastRow = sheet.getLastRowNum();

            for (int r = firstDataRow; r <= lastRow; r++) {
                Row row = sheet.getRow(r);
                if (row == null || isRowCompletelyEmpty(row, formatter)) {
                    continue;
                }

                String codigo = getCellString(row, cols.get("codigo"), formatter, evaluator);
                String um = getCellString(row, cols.get("um"), formatter, evaluator).toUpperCase(Locale.ROOT);
                String descripcion = getCellString(row, cols.get("descripcion"), formatter, evaluator);
                String rawPrecio = getCellString(row, cols.get("precio"), formatter, evaluator);
                String rawCategoria = getCellString(row, cols.get("categoria"), formatter, evaluator);
                String rawPres = getCellString(row, cols.get("presentacion"), formatter, evaluator).toUpperCase(Locale.ROOT);
                String rawClasif = getCellString(row, cols.get("clasificacion"), formatter, evaluator).toUpperCase(Locale.ROOT);
                String rawStock = getCellString(row, cols.get("stock"), formatter, evaluator);
                String proveedor = getCellString(row, cols.get("proveedor"), formatter, evaluator);

                // Detectar encabezados repetidos
                String normCod = normalizeHeader(codigo);
                String normDesc = normalizeHeader(descripcion);
                if (normCod.equals("codigo") && normDesc.contains("descripcion")) {
                    continue;
                }

                // Detectar filas separadoras/banner de categoría (ej. "LIMPIEZA", "ENDODONCIA", "TRATAMIENTOS")
                if (codigo.isBlank() && !descripcion.isBlank() && rawPrecio.isBlank() && um.isBlank()) {
                    currentSectionCategory = truncate(descripcion.trim(), 80);
                    continue;
                }

                int excelRowNumber = r + 1;
                List<String> rowErrors = new ArrayList<>();
                boolean isDuplicate = false;

                // 1. Campos obligatorios
                if (codigo.isBlank()) {
                    rowErrors.add("El campo 'CODIGO' es obligatorio.");
                } else if (codigo.length() > 80) {
                    rowErrors.add("'CODIGO' supera el máximo de 80 caracteres.");
                }

                if (descripcion.isBlank()) {
                    rowErrors.add("El campo 'DESCRIPCION' es obligatorio.");
                } else if (descripcion.length() > 160) {
                    descripcion = truncate(descripcion, 160);
                }

                // 2. Precio unitario (opcional)
                BigDecimal precio = BigDecimal.ZERO;
                if (!rawPrecio.isBlank()) {
                    BigDecimal parsedPrice = parseDecimal(rawPrecio);
                    if (parsedPrice == null || parsedPrice.compareTo(BigDecimal.ZERO) < 0) {
                        rowErrors.add("Precio unitario inválido ('" + rawPrecio + "'). Debe ser un número positivo.");
                    } else {
                        precio = parsedPrice.setScale(2, RoundingMode.HALF_UP);
                    }
                }

                // 3. Stock inicial (opcional)
                int stockInicial = 0;
                if (!rawStock.isBlank()) {
                    try {
                        stockInicial = Integer.parseInt(rawStock.replaceAll("[^0-9\\-]", ""));
                        if (stockInicial < 0) {
                            rowErrors.add("El stock inicial no puede ser negativo.");
                        }
                    } catch (NumberFormatException ex) {
                        rowErrors.add("Stock inicial inválido ('" + rawStock + "').");
                    }
                }

                // 4. Clasificar servicio clínico vs insumo físico
                String descUpper = descripcion.toUpperCase(Locale.ROOT);
                String catFinal = !rawCategoria.isBlank() ? truncate(rawCategoria, 80) : currentSectionCategory;
                String catUpper = catFinal.toUpperCase(Locale.ROOT);
                boolean isService = codigo.matches("^[dD]\\d{4}.*$")
                        || um.equals("SER") || um.equals("SERV") || um.equals("SERVICIO")
                        || catUpper.contains("TRATAMIENTO") || catUpper.contains("PROCED") || catUpper.contains("SERVICIO")
                        || CLINICAL_SERVICE_KEYWORDS.stream().anyMatch(descUpper::contains);

                String tipoItem = isService ? "SERVICIO_PROCEDIMIENTO" : "INSUMO_FISICO";
                String presentacion = resolvePresentation(rawPres, um);
                String clasificacion = resolveClassification(rawClasif, descUpper);
                String umFinal = um.isBlank() ? "UND" : truncate(um, 30);

                // 5. Duplicados (código o nombre en BD o dentro del mismo archivo)
                String codeKey = codigo.trim().toUpperCase(Locale.ROOT);
                String nameKey = descripcion.trim().toUpperCase(Locale.ROOT);
                if (!codeKey.isBlank()) {
                    if (existingCodes.contains(codeKey)) {
                        isDuplicate = true;
                        rowErrors.add("El código '" + codigo + "' ya existe en el inventario.");
                    } else if (seenCodes.contains(codeKey)) {
                        isDuplicate = true;
                        rowErrors.add("Código '" + codigo + "' duplicado dentro del mismo archivo.");
                    }
                }
                if (!nameKey.isBlank() && !isDuplicate) {
                    if (existingNames.contains(nameKey)) {
                        isDuplicate = true;
                        rowErrors.add("Ya existe un insumo con el mismo nombre en el inventario.");
                    } else if (seenNames.contains(nameKey)) {
                        isDuplicate = true;
                        rowErrors.add("Descripción duplicada dentro del mismo archivo.");
                    }
                }

                String status;
                if (isService && !includeServices) {
                    status = "OMITIDA_SERVICIO";
                    omittedServices++;
                    rowErrors.add("Procedimiento/servicio clínico omitido del stock físico (active 'Incluir servicios clínicos' si desea importarlo).");
                } else if (isDuplicate) {
                    status = "DUPLICADO";
                    duplicateCount++;
                } else if (!rowErrors.isEmpty()) {
                    status = "ERROR";
                    errorCount++;
                } else {
                    status = "VALIDA";
                    validCount++;
                    seenCodes.add(codeKey);
                    seenNames.add(nameKey);
                }

                results.add(new InventoryImportRowDto(
                        excelRowNumber,
                        status,
                        codigo,
                        umFinal,
                        descripcion,
                        precio,
                        catFinal,
                        presentacion,
                        clasificacion,
                        tipoItem,
                        stockInicial,
                        proveedor,
                        rowErrors
                ));
            }

            if (results.isEmpty()) {
                warnings.add("No se encontraron registros de bienes o servicios debajo de los encabezados.");
            }
            if (omittedServices > 0) {
                warnings.add(omittedServices + " fila(s) corresponden a procedimientos/servicios clínicos (ej. códigos CPMS Dxxxx) y fueron excluidas del inventario físico.");
            }
            if (duplicateCount > 0) {
                warnings.add(duplicateCount + " fila(s) tienen códigos o descripciones duplicadas y serán omitidas.");
            }
            if (errorCount > 0) {
                warnings.add(errorCount + " fila(s) tienen errores de validación y serán omitidas.");
            }

            return new ParsedInventoryResult(fileName, sheet.getSheetName(), results, validCount, errorCount, duplicateCount, omittedServices, warnings);
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalArgumentException("No se pudo leer el archivo Excel (.xlsx) de inventario. Verifique que no esté dañado.");
        }
    }

    private Sheet selectInventorySheet(Workbook workbook) {
        for (int i = 0; i < workbook.getNumberOfSheets(); i++) {
            String name = workbook.getSheetName(i).toLowerCase(Locale.ROOT);
            if (name.contains("bien") || name.contains("servicio") || name.contains("inventario") || name.contains("insumo")) {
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
                if (norm.equals("codigo") || norm.equals("cod")) map.putIfAbsent("codigo", c);
                else if (norm.equals("u_m") || norm.equals("um") || norm.contains("unidad")) map.putIfAbsent("um", c);
                else if (norm.contains("descripcion") || norm.equals("nombre") || norm.equals("producto")) map.putIfAbsent("descripcion", c);
                else if (norm.contains("precio") || norm.contains("costo")) map.putIfAbsent("precio", c);
                else if (norm.contains("categoria") || norm.contains("familia")) map.putIfAbsent("categoria", c);
                else if (norm.contains("presentacion")) map.putIfAbsent("presentacion", c);
                else if (norm.contains("clasificacion")) map.putIfAbsent("clasificacion", c);
                else if (norm.contains("stock")) map.putIfAbsent("stock", c);
                else if (norm.contains("proveedor")) map.putIfAbsent("proveedor", c);
            }
            if (map.containsKey("codigo") && map.containsKey("descripcion")) {
                return new HeaderMatch(r, map);
            }
        }
        return null;
    }

    private String resolvePresentation(String rawPres, String um) {
        if ("UNIDAD".equals(rawPres) || "CAJA".equals(rawPres) || "ENVASE".equals(rawPres)) {
            return rawPres;
        }
        if (um.contains("CAJA") || um.equals("CJ") || um.equals("CJA") || um.equals("PAQ") || um.equals("BLIS")) {
            return "CAJA";
        }
        if (um.contains("FCO") || um.contains("FRASCO") || um.contains("BOT") || um.contains("ENV") || um.contains("GAL") || um.contains("TUB")) {
            return "ENVASE";
        }
        return "UNIDAD";
    }

    private String resolveClassification(String rawClasif, String descUpper) {
        if ("CONSUMIBLE".equals(rawClasif) || "REUTILIZABLE".equals(rawClasif)) {
            return rawClasif;
        }
        boolean reusable = REUSABLE_KEYWORDS.stream().anyMatch(descUpper::contains);
        return reusable ? "REUTILIZABLE" : "CONSUMIBLE";
    }

    private String extractContentDescription(String desc) {
        if (desc == null) return null;
        Matcher m = CONTENT_PATTERN.matcher(desc);
        return m.find() ? truncate(m.group(1).trim(), 200) : null;
    }

    private BigDecimal parseDecimal(String raw) {
        String cleaned = raw.replace("S/", "").replace("$", "").replace(" ", "").trim();
        if (cleaned.isBlank() || cleaned.equals("-")) return BigDecimal.ZERO;
        // Manejar coma decimal europea/latinoamericana si no hay punto
        if (cleaned.contains(",") && !cleaned.contains(".")) {
            cleaned = cleaned.replace(",", ".");
        } else if (cleaned.contains(",") && cleaned.contains(".")) {
            cleaned = cleaned.replace(",", "");
        }
        try {
            return new BigDecimal(cleaned);
        } catch (NumberFormatException e) {
            return null;
        }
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

    private boolean isRowCompletelyEmpty(Row row, DataFormatter formatter) {
        for (int c = row.getFirstCellNum(); c < row.getLastCellNum(); c++) {
            if (c < 0) continue;
            Cell cell = row.getCell(c);
            if (cell != null && !formatter.formatCellValue(cell).trim().isEmpty()) {
                return false;
            }
        }
        return true;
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

    private String safeExcelText(String value) {
        if (value == null) return "";
        String trimmed = value.trim();
        if (!trimmed.isEmpty() && "=+-@".indexOf(trimmed.charAt(0)) >= 0) {
            return "'" + trimmed;
        }
        return trimmed;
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
}
