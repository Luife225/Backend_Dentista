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
import pe.edu.utp.coronyx.backend.dto.PatientDto;
import pe.edu.utp.coronyx.backend.dto.PatientExcelDtos.PatientImportConfirmResponse;
import pe.edu.utp.coronyx.backend.dto.PatientExcelDtos.PatientImportPreviewResponse;
import pe.edu.utp.coronyx.backend.dto.PatientExcelDtos.PatientImportRowDto;
import pe.edu.utp.coronyx.backend.model.Clinic;
import pe.edu.utp.coronyx.backend.model.Patient;
import pe.edu.utp.coronyx.backend.repository.ClinicRepository;
import pe.edu.utp.coronyx.backend.repository.PatientRepository;
import pe.edu.utp.coronyx.backend.security.UserPrincipal;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.text.Normalizer;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.*;
import java.util.regex.Pattern;

/**
 * Servicio de importación y exportación masiva de pacientes en Excel (.xlsx) usando Apache POI.
 * Incluye generación de plantilla estandarizada, validación previa fila por fila (campos vacíos,
 * formatos de documento/fecha/correo/teléfono y duplicados) y exportación respetando roles clínicos.
 */
@Service
public class PatientExcelService {

    public static final String SHEET_PATIENTS = "Plantilla_Pacientes";
    public static final String SHEET_INSTRUCTIONS = "Instrucciones";
    public static final long MAX_FILE_SIZE_BYTES = 10L * 1024 * 1024; // 10 MB

    public static final List<String> TEMPLATE_HEADERS = List.of(
            "Tipo Documento *",
            "Número Documento *",
            "Nombres *",
            "Apellidos *",
            "Fecha Nacimiento (YYYY-MM-DD)",
            "Teléfono",
            "Correo Electrónico",
            "Ciudad",
            "Dirección",
            "Tipo de Sangre",
            "Seguro",
            "Alergias",
            "Antecedentes Médicos",
            "Medicamentos"
    );

    private static final String[] VALID_DOC_TYPES = {"DNI", "CE", "PASAPORTE", "CC", "RUC", "TEMP"};
    private static final Set<String> VALID_DOC_TYPE_SET = Set.of(VALID_DOC_TYPES);

    private static final String[] VALID_BLOOD_TYPES = {
            "POR DETERMINAR", "O+", "O-", "A+", "A-", "B+", "B-", "AB+", "AB-"
    };
    private static final Set<String> VALID_BLOOD_TYPE_SET = Set.of(VALID_BLOOD_TYPES);

    private static final String[] VALID_INSURANCES = {
            "PARTICULAR", "EsSalud", "SIS", "Rímac EPS", "Pacífico EPS", "Mapfre EPS", "Sanitas EPS", "Otro"
    };

    private static final Pattern EMAIL_PATTERN = Pattern.compile("^[A-Za-z0-9._%+\\-]+@[A-Za-z0-9.\\-]+\\.[A-Za-z]{2,}$");
    private static final Pattern PHONE_PATTERN = Pattern.compile("^[+]?[0-9\\s\\-()]{7,20}$");
    private static final Pattern FAKE_EXCEL_BIRTHDAY_CODE = Pattern.compile("^10\\d{6}$");
    private static final Pattern PARTIAL_DAY_MONTH = Pattern.compile("^(\\d{1,2})[-/\\s]([A-Za-zÁÉÍÓÚáéíóú]{3,10}|\\d{1,2})$");
    private static final Pattern PATIENT_PREFIX = Pattern.compile("^(?i)(?:posible\\s+pt\\.?|pt\\.?|pac\\.?|paciente)\\s+");
    private static final Map<String, Integer> MONTH_ALIASES = Map.ofEntries(
            Map.entry("ene", 1), Map.entry("enero", 1), Map.entry("jan", 1),
            Map.entry("feb", 2), Map.entry("febrero", 2),
            Map.entry("mar", 3), Map.entry("marzo", 3),
            Map.entry("abr", 4), Map.entry("abril", 4), Map.entry("apr", 4),
            Map.entry("may", 5), Map.entry("mayo", 5),
            Map.entry("jun", 6), Map.entry("junio", 6),
            Map.entry("jul", 7), Map.entry("julio", 7),
            Map.entry("ago", 8), Map.entry("agosto", 8), Map.entry("aug", 8),
            Map.entry("sep", 9), Map.entry("set", 9), Map.entry("sept", 9), Map.entry("septiembre", 9), Map.entry("setiembre", 9),
            Map.entry("oct", 10), Map.entry("octubre", 10),
            Map.entry("nov", 11), Map.entry("noviembre", 11),
            Map.entry("dic", 12), Map.entry("diciembre", 12), Map.entry("dec", 12)
    );
    private static final DateTimeFormatter ISO_DATE = DateTimeFormatter.ISO_LOCAL_DATE;
    private static final DateTimeFormatter DMY_SLASH = DateTimeFormatter.ofPattern("d/M/yyyy");
    private static final DateTimeFormatter DMY_DASH = DateTimeFormatter.ofPattern("d-M-yyyy");

    private final PatientRepository patientRepository;
    private final ClinicRepository clinicRepository;

    public PatientExcelService(PatientRepository patientRepository, ClinicRepository clinicRepository) {
        this.patientRepository = patientRepository;
        this.clinicRepository = clinicRepository;
    }

    private Long requireClinicStaff(UserPrincipal principal) {
        if (principal == null) {
            throw new AccessDeniedException("No se encontró una sesión activa.");
        }
        if (principal.isSuperAdmin() && principal.getClinicaId() == null) {
            throw new AccessDeniedException("Acceso denegado: SUPER_ADMIN no opera directamente sobre expedientes clínicos.");
        }
        if ("PACIENTE".equalsIgnoreCase(principal.getRol())) {
            throw new AccessDeniedException("Acceso denegado: el rol PACIENTE no tiene permisos para carga masiva o exportación.");
        }
        if (principal.getClinicaId() == null) {
            throw new AccessDeniedException("Acceso denegado: el usuario no tiene una clínica activa asignada.");
        }
        return principal.getClinicaId();
    }

    /**
     * Genera la plantilla oficial .xlsx con validaciones nativas en Excel y hoja de instrucciones.
     */
    public byte[] generateTemplate(UserPrincipal principal) {
        requireClinicStaff(principal);
        try (XSSFWorkbook wb = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            XSSFSheet sheet = wb.createSheet(SHEET_PATIENTS);
            XSSFCellStyle headerStyle = createHeaderStyle(wb);
            XSSFCellStyle sampleStyle = createZebraStyle(wb, true);

            Row headerRow = sheet.createRow(0);
            headerRow.setHeightInPoints(26);
            for (int i = 0; i < TEMPLATE_HEADERS.size(); i++) {
                Cell cell = headerRow.createCell(i);
                cell.setCellValue(TEMPLATE_HEADERS.get(i));
                cell.setCellStyle(headerStyle);
            }

            // Fila de ejemplo orientativa (el usuario puede sobreescribirla o agregar debajo)
            String[] sample = {
                    "DNI",
                    "74581239",
                    "María Fernanda",
                    "Castillo Rojas",
                    "1996-05-14",
                    "948123456",
                    "maria.castillo@ejemplo.pe",
                    "Trujillo",
                    "Av. América Norte 238",
                    "O+",
                    "PARTICULAR",
                    "Ninguna",
                    "Sin antecedentes relevantes",
                    "Ninguno"
            };
            Row sampleRow = sheet.createRow(1);
            sampleRow.setHeightInPoints(20);
            for (int i = 0; i < sample.length; i++) {
                Cell cell = sampleRow.createCell(i);
                cell.setCellValue(sample[i]);
                cell.setCellStyle(sampleStyle);
            }

            // Validaciones desplegables nativas en Excel para filas 2 a 500
            DataValidationHelper dvHelper = sheet.getDataValidationHelper();
            addDropdownValidation(sheet, dvHelper, VALID_DOC_TYPES, 1, 500, 0);
            addDropdownValidation(sheet, dvHelper, VALID_BLOOD_TYPES, 1, 500, 9);
            addDropdownValidation(sheet, dvHelper, VALID_INSURANCES, 1, 500, 10);

            int[] widths = {20, 22, 22, 24, 28, 16, 28, 16, 28, 18, 18, 22, 28, 22};
            for (int i = 0; i < widths.length; i++) {
                sheet.setColumnWidth(i, widths[i] * 256);
            }
            sheet.createFreezePane(0, 1);

            // Hoja 2: Instrucciones claras
            XSSFSheet infoSheet = wb.createSheet(SHEET_INSTRUCTIONS);
            Row infoHeader = infoSheet.createRow(0);
            infoHeader.setHeightInPoints(24);
            Cell ih0 = infoHeader.createCell(0);
            ih0.setCellValue("Campo / Regla");
            ih0.setCellStyle(headerStyle);
            Cell ih1 = infoHeader.createCell(1);
            ih1.setCellValue("Descripción y formato aceptado");
            ih1.setCellStyle(headerStyle);

            String[][] rules = {
                    {"Tipo Documento *", "Obligatorio. Valores permitidos: DNI, CE, PASAPORTE, CC."},
                    {"Número Documento *", "Obligatorio y único por clínica. DNI: 8 dígitos; CE: 9-12 alfanuméricos; PASAPORTE: 6-12 alfanuméricos; CC: 6-10 dígitos."},
                    {"Nombres *", "Obligatorio. Máximo 100 caracteres."},
                    {"Apellidos *", "Obligatorio. Máximo 100 caracteres."},
                    {"Fecha Nacimiento", "Opcional. Formato YYYY-MM-DD (ej. 1996-05-14) o DD/MM/YYYY. No puede ser una fecha futura."},
                    {"Teléfono", "Opcional. Entre 7 y 20 caracteres numéricos (ej. 948123456 o +51 948123456)."},
                    {"Correo Electrónico", "Opcional. Debe ser un correo válido (ej. paciente@correo.com)."},
                    {"Ciudad / Dirección", "Opcional. Por defecto Ciudad = Trujillo si se deja vacío."},
                    {"Tipo de Sangre", "Opcional. Valores: POR DETERMINAR, O+, O-, A+, A-, B+, B-, AB+, AB-."},
                    {"Seguro", "Opcional. Por defecto PARTICULAR si se deja vacío."},
                    {"Campos Clínicos", "Alergias, Antecedentes Médicos y Medicamentos son opcionales (texto libre)."},
                    {"Validación previa", "El sistema validará todas las filas antes de guardar. Las filas con errores o duplicados no se guardarán."}
            };
            for (int r = 0; r < rules.length; r++) {
                Row row = infoSheet.createRow(r + 1);
                row.createCell(0).setCellValue(rules[r][0]);
                row.createCell(1).setCellValue(rules[r][1]);
            }
            infoSheet.setColumnWidth(0, 28 * 256);
            infoSheet.setColumnWidth(1, 88 * 256);

            wb.write(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new IllegalStateException("No se pudo generar la plantilla Excel de pacientes.", e);
        }
    }

    /**
     * Exporta todos los pacientes de la clínica activa a un archivo .xlsx con formato corporativo.
     * Respeta el alcance de privacidad por rol (solo ODONTOLOGO exporta campos clínicos).
     */
    @Transactional(readOnly = true)
    public byte[] exportPatients(UserPrincipal principal) {
        Long clinicaId = requireClinicStaff(principal);
        boolean isClinical = "ODONTOLOGO".equalsIgnoreCase(principal.getRol());
        List<Patient> patients = patientRepository.findByClinicaIdOrderByFechaCreacionDesc(clinicaId);

        try (XSSFWorkbook wb = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            XSSFSheet sheet = wb.createSheet("Pacientes_Coronyx");
            XSSFCellStyle headerStyle = createHeaderStyle(wb);
            XSSFCellStyle evenStyle = createZebraStyle(wb, false);
            XSSFCellStyle oddStyle = createZebraStyle(wb, true);

            List<String> headers = new ArrayList<>(TEMPLATE_HEADERS);
            headers.add("Estado");
            headers.add("Fecha Registro");

            Row headerRow = sheet.createRow(0);
            headerRow.setHeightInPoints(26);
            for (int i = 0; i < headers.size(); i++) {
                Cell cell = headerRow.createCell(i);
                cell.setCellValue(headers.get(i));
                cell.setCellStyle(headerStyle);
            }

            int rowIdx = 1;
            for (Patient p : patients) {
                Row row = sheet.createRow(rowIdx);
                row.setHeightInPoints(20);
                XSSFCellStyle st = (rowIdx % 2 == 1) ? evenStyle : oddStyle;
                String[] values = {
                        safeExcelText(p.getTipoDocumento()),
                        safeExcelText(p.getNumeroDocumento()),
                        safeExcelText(p.getNombres()),
                        safeExcelText(p.getApellidos()),
                        p.getFechaNacimiento() != null ? p.getFechaNacimiento().format(ISO_DATE) : "",
                        safeExcelText(p.getTelefono()),
                        safeExcelText(p.getCorreo()),
                        safeExcelText(p.getCiudad()),
                        safeExcelText(p.getDireccion()),
                        safeExcelText(p.getTipoSangre()),
                        safeExcelText(p.getSeguro()),
                        isClinical ? safeExcelText(p.getAlergias()) : "",
                        isClinical ? safeExcelText(p.getAntecedentesMedicos()) : "",
                        isClinical ? safeExcelText(p.getMedicamentos()) : "",
                        safeExcelText(p.getEstado()),
                        p.getFechaCreacion() != null ? p.getFechaCreacion().toLocalDate().format(ISO_DATE) : ""
                };
                for (int c = 0; c < values.length; c++) {
                    Cell cell = row.createCell(c);
                    cell.setCellValue(values[c]);
                    cell.setCellStyle(st);
                }
                rowIdx++;
            }

            int[] widths = {18, 20, 22, 24, 22, 16, 28, 16, 28, 18, 18, 22, 28, 22, 14, 16};
            for (int i = 0; i < widths.length; i++) {
                sheet.setColumnWidth(i, widths[i] * 256);
            }
            sheet.createFreezePane(0, 1);
            sheet.setAutoFilter(new CellRangeAddress(0, Math.max(0, rowIdx - 1), 0, headers.size() - 1));

            wb.write(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new IllegalStateException("No se pudo generar el archivo Excel de pacientes.", e);
        }
    }

    /**
     * Lee y valida el archivo Excel fila por fila SIN persistir cambios en la base de datos.
     */
    @Transactional(readOnly = true)
    public PatientImportPreviewResponse previewImport(MultipartFile file, UserPrincipal principal) {
        return previewImport(file, false, principal);
    }

    @Transactional(readOnly = true)
    public PatientImportPreviewResponse previewImport(MultipartFile file, boolean allowWithoutDni, UserPrincipal principal) {
        Long clinicaId = requireClinicStaff(principal);
        ParsedWorkbookResult parsed = parseAndValidate(file, clinicaId, allowWithoutDni);
        return new PatientImportPreviewResponse(
                parsed.fileName,
                parsed.rows.size(),
                parsed.validCount,
                parsed.recoveredIncompleteCount,
                parsed.errorCount,
                parsed.duplicateCount,
                parsed.warnings,
                parsed.rows
        );
    }

    /**
     * Genera un archivo Excel (.xlsx) descargable únicamente con las filas observadas
     * (errores, duplicados o contactos con datos incompletos) y el motivo exacto para que recepción las depure.
     */
    @Transactional(readOnly = true)
    public byte[] exportObservedRows(MultipartFile file, boolean allowWithoutDni, UserPrincipal principal) {
        Long clinicaId = requireClinicStaff(principal);
        ParsedWorkbookResult parsed = parseAndValidate(file, clinicaId, allowWithoutDni);

        try (XSSFWorkbook wb = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            XSSFSheet sheet = wb.createSheet("Observados_Incompletos");
            XSSFCellStyle headerStyle = createHeaderStyle(wb);
            XSSFCellStyle evenStyle = createZebraStyle(wb, false);
            XSSFCellStyle oddStyle = createZebraStyle(wb, true);

            List<String> headers = List.of(
                    "Fila Excel",
                    "Estado",
                    "Tipo Documento",
                    "Número Documento",
                    "Nombres",
                    "Apellidos",
                    "Fecha Nacimiento",
                    "Cumpleaños Parcial",
                    "Teléfono",
                    "Correo Electrónico",
                    "Ciudad",
                    "Motivo / Datos Faltantes"
            );

            Row headerRow = sheet.createRow(0);
            headerRow.setHeightInPoints(26);
            for (int i = 0; i < headers.size(); i++) {
                Cell cell = headerRow.createCell(i);
                cell.setCellValue(headers.get(i));
                cell.setCellStyle(headerStyle);
            }

            int rowIdx = 1;
            for (PatientImportRowDto r : parsed.rows) {
                boolean isObserved = !"VALIDA".equals(r.status()) || r.datosIncompletos();
                if (!isObserved) continue;

                Row row = sheet.createRow(rowIdx);
                row.setHeightInPoints(20);
                XSSFCellStyle st = (rowIdx % 2 == 1) ? evenStyle : oddStyle;
                String estadoLabel = "VALIDA".equals(r.status()) && r.datosIncompletos()
                        ? "RECUPERADO_INCOMPLETO"
                        : r.status();
                String motivo = !r.errors().isEmpty()
                        ? String.join(" | ", r.errors())
                        : buildIncompleteHint(r);

                String[] vals = {
                        String.valueOf(r.rowNumber()),
                        estadoLabel,
                        safeExcelText(r.tipoDocumento()),
                        safeExcelText(r.numeroDocumento()),
                        safeExcelText(r.nombres()),
                        safeExcelText(r.apellidos()),
                        safeExcelText(r.fechaNacimiento()),
                        safeExcelText(r.cumpleanosParcial()),
                        safeExcelText(r.telefono()),
                        safeExcelText(r.correo()),
                        safeExcelText(r.ciudad()),
                        safeExcelText(motivo)
                };
                for (int c = 0; c < vals.length; c++) {
                    Cell cell = row.createCell(c);
                    cell.setCellValue(vals[c]);
                    cell.setCellStyle(st);
                }
                rowIdx++;
            }

            int[] widths = {12, 22, 16, 20, 22, 24, 18, 18, 18, 26, 16, 56};
            for (int i = 0; i < widths.length; i++) {
                sheet.setColumnWidth(i, widths[i] * 256);
            }
            sheet.createFreezePane(0, 1);
            sheet.setAutoFilter(new CellRangeAddress(0, Math.max(0, rowIdx - 1), 0, headers.size() - 1));

            wb.write(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new IllegalStateException("No se pudo generar el Excel de filas observadas.", e);
        }
    }

    /**
     * Re-valida el archivo Excel en servidor e inserta únicamente las filas válidas en PostgreSQL.
     */
    @Transactional
    public PatientImportConfirmResponse confirmImport(MultipartFile file, UserPrincipal principal) {
        return confirmImport(file, false, principal);
    }

    @Transactional
    public PatientImportConfirmResponse confirmImport(MultipartFile file, boolean allowWithoutDni, UserPrincipal principal) {
        Long clinicaId = requireClinicStaff(principal);
        Clinic clinic = clinicRepository.findById(clinicaId)
                .orElseThrow(() -> new NoSuchElementException("Clínica no encontrada con ID: " + clinicaId));

        ParsedWorkbookResult parsed = parseAndValidate(file, clinicaId, allowWithoutDni);
        boolean isClinical = "ODONTOLOGO".equalsIgnoreCase(principal.getRol());

        List<Patient> toSave = new ArrayList<>();
        OffsetDateTime now = OffsetDateTime.now();

        for (PatientImportRowDto row : parsed.rows) {
            if (!"VALIDA".equals(row.status())) {
                continue;
            }
            Patient p = new Patient();
            p.setClinica(clinic);
            p.setTipoDocumento(row.tipoDocumento());
            p.setNumeroDocumento(row.numeroDocumento());
            p.setNombres(row.nombres());
            p.setApellidos(row.apellidos());
            if (row.fechaNacimiento() != null && !row.fechaNacimiento().isBlank()) {
                p.setFechaNacimiento(LocalDate.parse(row.fechaNacimiento(), ISO_DATE));
            } else if (row.cumpleanosParcial() != null && !row.cumpleanosParcial().isBlank()) {
                int[] dm = parsePartialMonthDay(row.cumpleanosParcial());
                if (dm != null) {
                    p.setCumpleanosDia((short) dm[0]);
                    p.setCumpleanosMes((short) dm[1]);
                }
            }
            p.setDatosIncompletos(row.datosIncompletos());
            p.setTelefono(blankToNull(row.telefono()));
            p.setCorreo(blankToNull(row.correo()));
            p.setCiudad(row.ciudad() != null && !row.ciudad().isBlank() ? row.ciudad() : "Trujillo");
            p.setDireccion(blankToNull(row.direccion()));
            p.setTipoSangre(row.tipoSangre() != null && !row.tipoSangre().isBlank() ? row.tipoSangre() : "POR DETERMINAR");
            p.setSeguro(row.seguro() != null && !row.seguro().isBlank() ? row.seguro() : "PARTICULAR");
            if (isClinical) {
                p.setAlergias(blankToNull(row.alergias()));
                p.setAntecedentesMedicos(blankToNull(row.antecedentesMedicos()));
                p.setMedicamentos(blankToNull(row.medicamentos()));
            }
            p.setEstado("ACTIVO");
            p.setFechaCreacion(now);
            p.setFechaActualizacion(now);
            toSave.add(p);
        }

        List<Patient> saved = toSave.isEmpty() ? List.of() : patientRepository.saveAll(toSave);
        List<PatientDto> importedDtos = saved.stream().map(p -> toSimpleDto(p, isClinical)).toList();

        return new PatientImportConfirmResponse(
                parsed.fileName,
                parsed.rows.size(),
                importedDtos.size(),
                parsed.recoveredIncompleteCount,
                parsed.errorCount,
                parsed.duplicateCount,
                importedDtos,
                parsed.rows
        );
    }

    // ── Parsing & Validation Engine ──────────────────────────────────────────

    private record ParsedWorkbookResult(
            String fileName,
            List<PatientImportRowDto> rows,
            int validCount,
            int recoveredIncompleteCount,
            int errorCount,
            int duplicateCount,
            List<String> warnings
    ) {
    }

    private ParsedWorkbookResult parseAndValidate(MultipartFile file, Long clinicaId, boolean allowWithoutDni) {
        if (file == null || file.isEmpty()) {
            throw new IllegalArgumentException("Debe seleccionar un archivo Excel (.xlsx) no vacío.");
        }
        String fileName = Optional.ofNullable(file.getOriginalFilename()).orElse("archivo.xlsx");
        if (!fileName.toLowerCase(Locale.ROOT).endsWith(".xlsx")) {
            throw new IllegalArgumentException("Formato no soportado. Por favor suba un archivo Excel con extensión .xlsx.");
        }
        if (file.getSize() > MAX_FILE_SIZE_BYTES) {
            throw new IllegalArgumentException("El archivo supera el tamaño máximo permitido de 10 MB.");
        }

        // Documentos y teléfonos ya existentes en la clínica para detectar duplicados
        Set<String> existingDocKeys = new HashSet<>();
        Set<String> existingPhones = new HashSet<>();
        for (Patient existing : patientRepository.findByClinicaIdOrderByFechaCreacionDesc(clinicaId)) {
            if (existing.getNumeroDocumento() != null && !existing.getNumeroDocumento().isBlank()) {
                String docType = existing.getTipoDocumento() != null ? existing.getTipoDocumento().trim().toUpperCase(Locale.ROOT) : "DNI";
                String docNum = existing.getNumeroDocumento().trim().toUpperCase(Locale.ROOT);
                existingDocKeys.add(docType + "|" + docNum);
            }
            String normPhone = normalizePhoneDigits(existing.getTelefono());
            if (normPhone.length() >= 7) {
                existingPhones.add(normPhone);
            }
        }

        List<String> warnings = new ArrayList<>();
        List<PatientImportRowDto> results = new ArrayList<>();
        Set<String> seenInFile = new HashSet<>();
        Set<String> seenPhonesInFile = new HashSet<>();
        int validCount = 0;
        int recoveredIncompleteCount = 0;
        int errorCount = 0;
        int duplicateCount = 0;

        try (InputStream is = file.getInputStream(); Workbook workbook = WorkbookFactory.create(is)) {
            Sheet sheet = selectPatientsSheet(workbook);
            if (sheet == null || sheet.getPhysicalNumberOfRows() == 0) {
                throw new IllegalArgumentException("El archivo Excel no contiene hojas o está vacío.");
            }

            HeaderMatch headerMatch = findHeaderRow(sheet);
            if (headerMatch == null) {
                throw new IllegalArgumentException(
                        "Las columnas del archivo no coinciden con la plantilla oficial ni con el formato 'Clientes' de CEMAFROSALUD. " +
                        "Asegúrese de conservar los encabezados (Número Documento / RUC-DNI, Nombres y Apellidos o CLIENTE)."
                );
            }

            Map<String, Integer> colIndex = headerMatch.colIndex();
            boolean combinedClientFormat = colIndex.containsKey("cliente") && !colIndex.containsKey("nombres");
            if (combinedClientFormat) {
                warnings.add("Formato CEMAFROSALUD detectado (hoja '" + sheet.getSheetName() + "'): nombres y apellidos se separan automáticamente desde la columna CLIENTE.");
            }
            if (allowWithoutDni) {
                warnings.add("Modo Recuperación CRM activo: los contactos sin DNI pero con Nombre + Teléfono/Correo válido se importarán como 'Datos incompletos' (TEMP) para recordatorios y campañas.");
            }

            DataFormatter formatter = new DataFormatter(Locale.ROOT);
            int firstDataRow = headerMatch.headerRowIndex() + 1;
            int lastRow = sheet.getLastRowNum();

            for (int r = firstDataRow; r <= lastRow; r++) {
                Row row = sheet.getRow(r);
                if (row == null || isRowCompletelyEmpty(row, formatter)) {
                    continue;
                }

                // Saltar encabezados repetidos o separadores en medio de la hoja (ej. "FALTA AGOSTO", "RUC / DNI | CLIENTE")
                if (isRepeatedHeaderOrSectionRow(row, colIndex, formatter)) {
                    continue;
                }

                int excelRowNumber = r + 1; // 1-based como se ve en Excel
                String rawNumDoc = getCellString(row, colIndex.get("numero_documento"), formatter)
                        .toUpperCase(Locale.ROOT)
                        .replaceAll("[\\s\\-.]", "");
                String tipoDoc = getCellString(row, colIndex.get("tipo_documento"), formatter).toUpperCase(Locale.ROOT);
                if (tipoDoc.isBlank()) {
                    tipoDoc = inferDocType(rawNumDoc);
                }
                String numDoc = rawNumDoc;

                String nombres;
                String apellidos;
                if (combinedClientFormat) {
                    String rawClient = getCellString(row, colIndex.get("cliente"), formatter);
                    String[] split = splitFullName(rawClient);
                    nombres = split[0];
                    apellidos = split[1];
                } else {
                    nombres = getCellString(row, colIndex.get("nombres"), formatter);
                    apellidos = getCellString(row, colIndex.get("apellidos"), formatter);
                }

                String rawDob = getCellDateOrString(row, colIndex.get("fecha_nacimiento"), formatter);
                String telefono = extractFirstPhone(
                        getCellString(row, colIndex.get("telefono"), formatter),
                        getCellString(row, colIndex.get("telefono_2"), formatter),
                        getCellString(row, colIndex.get("telefono_3"), formatter)
                );
                String correo = getCellString(row, colIndex.get("correo"), formatter).toLowerCase(Locale.ROOT);
                String ciudad = getCellString(row, colIndex.get("ciudad"), formatter);
                String direccion = getCellString(row, colIndex.get("direccion"), formatter);
                String tipoSangre = getCellString(row, colIndex.get("tipo_sangre"), formatter).toUpperCase(Locale.ROOT);
                String seguro = getCellString(row, colIndex.get("seguro"), formatter);
                String alergias = getCellString(row, colIndex.get("alergias"), formatter);
                String antecedentes = getCellString(row, colIndex.get("antecedentes"), formatter);
                String medicamentos = getCellString(row, colIndex.get("medicamentos"), formatter);

                // Ignorar códigos secuenciales falsos del Excel antiguo (10000001...)
                if (combinedClientFormat && FAKE_EXCEL_BIRTHDAY_CODE.matcher(rawDob.trim()).matches()) {
                    rawDob = "";
                }

                List<String> rowErrors = new ArrayList<>();
                boolean isDuplicate = false;
                boolean datosIncompletos = false;

                // 1. Campos obligatorios: nombre
                if (nombres.isBlank()) {
                    rowErrors.add("El campo 'Nombres' es obligatorio.");
                } else if (nombres.length() > 100) {
                    rowErrors.add("'Nombres' supera el máximo de 100 caracteres.");
                }

                if (apellidos.isBlank()) {
                    rowErrors.add("El campo 'Apellidos' es obligatorio.");
                } else if (apellidos.length() > 100) {
                    rowErrors.add("'Apellidos' supera el máximo de 100 caracteres.");
                }

                // 2. Validar teléfono y correo primero (para evaluar recuperación CRM sin DNI)
                boolean hasValidPhone = !telefono.isBlank() && PHONE_PATTERN.matcher(telefono).matches();
                boolean hasValidEmail = !correo.isBlank() && EMAIL_PATTERN.matcher(correo).matches();
                if (!telefono.isBlank() && !hasValidPhone) {
                    rowErrors.add("Teléfono con formato inválido ('" + telefono + "'). Use entre 7 y 20 dígitos.");
                }
                if (!correo.isBlank() && !hasValidEmail) {
                    rowErrors.add("Correo electrónico inválido ('" + correo + "').");
                }

                // 3. Tipo y número de documento (con modo recuperación CRM opcional)
                List<String> docErrors = new ArrayList<>();
                if (!VALID_DOC_TYPE_SET.contains(tipoDoc)) {
                    docErrors.add("Tipo de documento inválido ('" + tipoDoc + "'). Permitidos: DNI, CE, PASAPORTE, CC, RUC.");
                }
                if (numDoc.isBlank()) {
                    docErrors.add("El campo 'Número Documento' es obligatorio.");
                } else if (!"TEMP".equals(tipoDoc)) {
                    validateDocumentNumber(tipoDoc, numDoc, docErrors);
                }

                boolean recoveredAsTemp = false;
                if (!docErrors.isEmpty()) {
                    if (allowWithoutDni && (hasValidPhone || hasValidEmail)) {
                        String phoneDigits = normalizePhoneDigits(telefono);
                        tipoDoc = "TEMP";
                        numDoc = hasValidPhone && phoneDigits.length() >= 7
                                ? "TEMP-" + truncate(phoneDigits, 20)
                                : "TEMP-M" + Math.abs(correo.hashCode());
                        datosIncompletos = true;
                        recoveredAsTemp = true;
                    } else {
                        rowErrors.addAll(docErrors);
                    }
                }

                // 4. Fecha de nacimiento (soporta fecha completa o rescate día/mes sin año)
                String normalizedDob = "";
                String cumpleanosParcial = "";
                if (!rawDob.isBlank()) {
                    LocalDate parsedDate = tryParseDate(rawDob);
                    if (parsedDate != null) {
                        if (parsedDate.isAfter(LocalDate.now())) {
                            rowErrors.add("La fecha de nacimiento no puede ser futura.");
                        } else if (parsedDate.isBefore(LocalDate.of(1900, 1, 1))) {
                            rowErrors.add("La fecha de nacimiento es anterior a 1900.");
                        } else {
                            normalizedDob = parsedDate.format(ISO_DATE);
                        }
                    } else {
                        int[] dm = parsePartialMonthDay(rawDob);
                        if (dm != null) {
                            cumpleanosParcial = String.format("%02d/%02d", dm[0], dm[1]);
                            datosIncompletos = true;
                        } else {
                            rowErrors.add("Fecha de nacimiento inválida ('" + rawDob + "'). Use YYYY-MM-DD, DD/MM/YYYY o DD-Mes (ej. 21-Jul).");
                        }
                    }
                }

                // Marcar también como incompleto si le falta teléfono o cumpleaños
                if (telefono.isBlank() || (normalizedDob.isBlank() && cumpleanosParcial.isBlank())) {
                    datosIncompletos = true;
                }

                // 5. Tipo de sangre
                if (!tipoSangre.isBlank() && !VALID_BLOOD_TYPE_SET.contains(tipoSangre)) {
                    rowErrors.add("Tipo de sangre inválido ('" + tipoSangre + "'). Permitidos: O+, O-, A+, A-, B+, B-, AB+, AB-, POR DETERMINAR.");
                }

                // 6. Detección de duplicados (por documento y, en contactos TEMP, también por teléfono)
                if (!numDoc.isBlank() && VALID_DOC_TYPE_SET.contains(tipoDoc)) {
                    String docKey = tipoDoc + "|" + numDoc;
                    String phoneDigits = normalizePhoneDigits(telefono);
                    if (existingDocKeys.contains(docKey)) {
                        isDuplicate = true;
                        rowErrors.add("Ya existe un paciente registrado con " + tipoDoc + " " + numDoc + " en esta clínica.");
                    } else if (seenInFile.contains(docKey)) {
                        isDuplicate = true;
                        rowErrors.add("Documento duplicado dentro del mismo archivo Excel (" + tipoDoc + " " + numDoc + ").");
                    } else if (recoveredAsTemp && phoneDigits.length() >= 7 && (existingPhones.contains(phoneDigits) || seenPhonesInFile.contains(phoneDigits))) {
                        isDuplicate = true;
                        rowErrors.add("Teléfono ya registrado o repetido (" + telefono + "); contacto omitido para evitar duplicados.");
                    } else if (rowErrors.isEmpty()) {
                        seenInFile.add(docKey);
                        if (phoneDigits.length() >= 7) {
                            seenPhonesInFile.add(phoneDigits);
                        }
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
                    if (recoveredAsTemp) {
                        recoveredIncompleteCount++;
                    }
                }

                results.add(new PatientImportRowDto(
                        excelRowNumber,
                        status,
                        datosIncompletos,
                        tipoDoc,
                        numDoc,
                        nombres,
                        apellidos,
                        normalizedDob.isBlank() ? (cumpleanosParcial.isBlank() ? rawDob : "") : normalizedDob,
                        cumpleanosParcial,
                        telefono,
                        correo,
                        ciudad.isBlank() ? "Trujillo" : ciudad,
                        direccion,
                        tipoSangre.isBlank() ? "POR DETERMINAR" : tipoSangre,
                        seguro.isBlank() ? "PARTICULAR" : seguro,
                        alergias,
                        antecedentes,
                        medicamentos,
                        rowErrors
                ));
            }

            if (results.isEmpty()) {
                warnings.add("El archivo no contiene filas de pacientes debajo de los encabezados.");
            }
            if (recoveredIncompleteCount > 0) {
                warnings.add("Se recuperaron " + recoveredIncompleteCount + " contacto(s) sin DNI con teléfono/correo válido para CRM y recordatorios.");
            }
            if (errorCount > 0) {
                warnings.add(errorCount + " fila(s) presentan errores de formato o campos obligatorios vacíos y serán omitidas.");
            }
            if (duplicateCount > 0) {
                warnings.add(duplicateCount + " fila(s) corresponden a documentos o teléfonos ya registrados/repetidos y serán omitidas.");
            }

            return new ParsedWorkbookResult(fileName, results, validCount, recoveredIncompleteCount, errorCount, duplicateCount, warnings);
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalArgumentException("No se pudo leer el archivo Excel (.xlsx). Verifique que no esté dañado ni protegido con contraseña.");
        }
    }

    private void validateDocumentNumber(String tipoDoc, String numDoc, List<String> errors) {
        switch (tipoDoc) {
            case "DNI" -> {
                if (!numDoc.matches("^\\d{8}$")) {
                    errors.add("El DNI debe tener exactamente 8 dígitos numéricos.");
                }
            }
            case "CE" -> {
                if (!numDoc.matches("^[A-Z0-9]{9,12}$")) {
                    errors.add("El Carné de Extranjería (CE) debe tener entre 9 y 12 caracteres alfanuméricos.");
                }
            }
            case "PASAPORTE" -> {
                if (!numDoc.matches("^[A-Z0-9]{6,12}$")) {
                    errors.add("El Pasaporte debe tener entre 6 y 12 caracteres alfanuméricos.");
                }
            }
            case "CC" -> {
                if (!numDoc.matches("^\\d{6,10}$")) {
                    errors.add("La Cédula (CC) debe tener entre 6 y 10 dígitos numéricos.");
                }
            }
            case "RUC" -> {
                if (!numDoc.matches("^(10|20|15|17)\\d{9}$")) {
                    errors.add("El RUC debe tener 11 dígitos válidos (iniciando con 10, 15, 17 o 20).");
                }
            }
            default -> {
                // ya reportado en validación de tipo
            }
        }
    }

    private record HeaderMatch(int headerRowIndex, Map<String, Integer> colIndex) {
    }

    private Sheet selectPatientsSheet(Workbook workbook) {
        Sheet exact = workbook.getSheet(SHEET_PATIENTS);
        if (exact != null) return exact;
        for (int i = 0; i < workbook.getNumberOfSheets(); i++) {
            String name = workbook.getSheetName(i).toLowerCase(Locale.ROOT);
            if (name.contains("cliente") || name.contains("paciente")) {
                return workbook.getSheetAt(i);
            }
        }
        return workbook.getNumberOfSheets() > 0 ? workbook.getSheetAt(0) : null;
    }

    private HeaderMatch findHeaderRow(Sheet sheet) {
        int start = Math.max(0, sheet.getFirstRowNum());
        int maxScan = Math.min(sheet.getLastRowNum(), start + 12);
        for (int r = start; r <= maxScan; r++) {
            Row row = sheet.getRow(r);
            if (row == null) continue;
            Map<String, Integer> mapped = mapHeaderColumns(row);
            boolean hasStandard = mapped.containsKey("numero_documento")
                    && mapped.containsKey("nombres")
                    && mapped.containsKey("apellidos");
            boolean hasCemafrosalud = mapped.containsKey("numero_documento")
                    && mapped.containsKey("cliente");
            if (hasStandard || hasCemafrosalud) {
                return new HeaderMatch(r, mapped);
            }
        }
        return null;
    }

    private boolean isRepeatedHeaderOrSectionRow(Row row, Map<String, Integer> colIndex, DataFormatter formatter) {
        String docVal = normalizeHeader(getCellString(row, colIndex.get("numero_documento"), formatter));
        String clientVal = normalizeHeader(getCellString(row, colIndex.get("cliente"), formatter));
        String namesVal = normalizeHeader(getCellString(row, colIndex.get("nombres"), formatter));
        if (docVal.contains("ruc") || docVal.contains("dni") || docVal.contains("numero_documento")) {
            return true;
        }
        if (clientVal.equals("cliente") || namesVal.equals("nombres")) {
            return true;
        }
        if (docVal.isBlank() && (clientVal.contains("falta") || clientVal.contains("enero") || clientVal.contains("agosto") || clientVal.contains("setiembre"))) {
            return true;
        }
        return false;
    }

    private String inferDocType(String numDoc) {
        if (numDoc == null || numDoc.isBlank()) return "DNI";
        if (numDoc.matches("^(10|20|15|17)\\d{9}$")) return "RUC";
        if (numDoc.matches("^\\d{8}$")) return "DNI";
        if (numDoc.matches("^[A-Z0-9]{9,12}$") && numDoc.matches(".*[A-Z].*")) return "CE";
        return "DNI";
    }

    private String[] splitFullName(String rawClient) {
        if (rawClient == null || rawClient.isBlank()) {
            return new String[]{"", ""};
        }
        String cleaned = PATIENT_PREFIX.matcher(rawClient.trim()).replaceFirst("")
                .replaceAll("\\s+", " ")
                .trim();
        if (cleaned.isBlank()) {
            return new String[]{"", ""};
        }
        String[] parts = cleaned.split(" ");
        if (parts.length == 1) {
            return new String[]{parts[0], "-"};
        }
        if (parts.length == 2) {
            return new String[]{parts[0], parts[1]};
        }
        // 3 o más palabras: últimas 2 como apellidos, resto como nombres
        String apellidos = parts[parts.length - 2] + " " + parts[parts.length - 1];
        String nombres = String.join(" ", Arrays.copyOf(parts, parts.length - 2));
        return new String[]{nombres, apellidos};
    }

    private int[] parsePartialMonthDay(String raw) {
        if (raw == null || raw.isBlank()) return null;
        java.util.regex.Matcher m = PARTIAL_DAY_MONTH.matcher(raw.trim());
        if (!m.matches()) return null;
        try {
            int day = Integer.parseInt(m.group(1));
            String monthToken = Normalizer.normalize(m.group(2).toLowerCase(Locale.ROOT), Normalizer.Form.NFD)
                    .replaceAll("\\p{InCombiningDiacriticalMarks}+", "");
            Integer month;
            if (monthToken.matches("^\\d{1,2}$")) {
                month = Integer.parseInt(monthToken);
            } else {
                month = MONTH_ALIASES.get(monthToken);
            }
            if (month == null || month < 1 || month > 12 || day < 1 || day > 31) {
                return null;
            }
            return new int[]{day, month};
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private String normalizePhoneDigits(String phone) {
        if (phone == null) return "";
        return phone.replaceAll("\\D", "");
    }

    private String truncate(String s, int max) {
        if (s == null) return "";
        return s.length() <= max ? s : s.substring(0, max);
    }

    private String buildIncompleteHint(PatientImportRowDto r) {
        List<String> missing = new ArrayList<>();
        if ("TEMP".equalsIgnoreCase(r.tipoDocumento())) missing.add("Falta DNI/RUC real");
        if (r.fechaNacimiento() == null || r.fechaNacimiento().isBlank()) {
            if (r.cumpleanosParcial() != null && !r.cumpleanosParcial().isBlank()) {
                missing.add("Falta año de nacimiento (cumpleaños " + r.cumpleanosParcial() + ")");
            } else {
                missing.add("Falta fecha de cumpleaños");
            }
        }
        if (r.telefono() == null || r.telefono().isBlank()) missing.add("Falta teléfono");
        if (r.correo() == null || r.correo().isBlank()) missing.add("Falta correo");
        return missing.isEmpty() ? "Revisar datos" : String.join(" | ", missing);
    }

    private String extractFirstPhone(String... candidates) {
        for (String raw : candidates) {
            if (raw == null || raw.isBlank()) continue;
            String cleaned = raw.trim();
            // Si hay varios teléfonos separados por / o ;, tomar el primero
            if (cleaned.contains("/")) {
                cleaned = cleaned.split("/")[0].trim();
            } else if (cleaned.contains(";")) {
                cleaned = cleaned.split(";")[0].trim();
            }
            if (!cleaned.isBlank()) {
                return cleaned;
            }
        }
        return "";
    }

    private Map<String, Integer> mapHeaderColumns(Row headerRow) {
        Map<String, Integer> map = new HashMap<>();
        DataFormatter formatter = new DataFormatter(Locale.ROOT);
        for (int c = headerRow.getFirstCellNum(); c < headerRow.getLastCellNum(); c++) {
            if (c < 0) continue;
            Cell cell = headerRow.getCell(c);
            if (cell == null) continue;
            String norm = normalizeHeader(formatter.formatCellValue(cell));
            if (norm.isBlank()) continue;
            if (norm.contains("tipo") && norm.contains("doc")) map.put("tipo_documento", c);
            else if ((norm.contains("numero") || norm.contains("nro") || norm.equals("dni") || norm.contains("ruc"))
                    && (norm.contains("doc") || norm.contains("dni") || norm.contains("ruc"))) map.putIfAbsent("numero_documento", c);
            else if (norm.equals("nombres") || norm.equals("nombre")) map.put("nombres", c);
            else if (norm.equals("apellidos") || norm.equals("apellido")) map.put("apellidos", c);
            else if (norm.equals("cliente") || norm.equals("paciente") || norm.equals("razon_social")) map.putIfAbsent("cliente", c);
            else if ((norm.contains("fecha") && norm.contains("nac")) || norm.contains("cumplean")) map.putIfAbsent("fecha_nacimiento", c);
            else if (norm.equals("telefono_2") || norm.equals("celular_2")) map.putIfAbsent("telefono_2", c);
            else if (norm.equals("telefono_3") || norm.equals("celular_3")) map.putIfAbsent("telefono_3", c);
            else if (norm.contains("telefono") || norm.contains("celular")) map.putIfAbsent("telefono", c);
            else if (norm.contains("correo") || norm.contains("email")) map.putIfAbsent("correo", c);
            else if (norm.contains("ciudad")) map.putIfAbsent("ciudad", c);
            else if (norm.contains("direccion")) map.putIfAbsent("direccion", c);
            else if (norm.contains("sangre") || norm.contains("grupo")) map.putIfAbsent("tipo_sangre", c);
            else if (norm.contains("seguro")) map.putIfAbsent("seguro", c);
            else if (norm.contains("alergia")) map.putIfAbsent("alergias", c);
            else if (norm.contains("antecedente")) map.putIfAbsent("antecedentes", c);
            else if (norm.contains("medicamento")) map.putIfAbsent("medicamentos", c);
        }
        return map;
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

    private String getCellString(Row row, Integer col, DataFormatter formatter) {
        if (col == null) return "";
        Cell cell = row.getCell(col);
        if (cell == null) return "";
        if (cell.getCellType() == CellType.NUMERIC && !DateUtil.isCellDateFormatted(cell)) {
            double num = cell.getNumericCellValue();
            if (num == Math.floor(num) && !Double.isInfinite(num)) {
                return String.valueOf((long) num);
            }
        }
        return formatter.formatCellValue(cell).trim();
    }

    private String getCellDateOrString(Row row, Integer col, DataFormatter formatter) {
        if (col == null) return "";
        Cell cell = row.getCell(col);
        if (cell == null) return "";
        if (cell.getCellType() == CellType.NUMERIC && DateUtil.isCellDateFormatted(cell)) {
            Date date = cell.getDateCellValue();
            if (date != null) {
                return date.toInstant().atZone(ZoneId.systemDefault()).toLocalDate().format(ISO_DATE);
            }
        }
        return formatter.formatCellValue(cell).trim();
    }

    private LocalDate tryParseDate(String raw) {
        String s = raw.trim();
        for (DateTimeFormatter fmt : List.of(ISO_DATE, DMY_SLASH, DMY_DASH)) {
            try {
                return LocalDate.parse(s, fmt);
            } catch (DateTimeParseException ignored) {
            }
        }
        return null;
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

    private void addDropdownValidation(XSSFSheet sheet, DataValidationHelper helper, String[] values, int firstRow, int lastRow, int col) {
        DataValidationConstraint constraint = helper.createExplicitListConstraint(values);
        CellRangeAddressList addressList = new CellRangeAddressList(firstRow, lastRow, col, col);
        DataValidation validation = helper.createValidation(constraint, addressList);
        validation.setShowErrorBox(true);
        sheet.addValidationData(validation);
    }

    private XSSFCellStyle createHeaderStyle(XSSFWorkbook wb) {
        XSSFCellStyle style = wb.createCellStyle();
        style.setFillForegroundColor(new XSSFColor(new byte[]{(byte) 11, (byte) 61, (byte) 58}, null)); // #0B3D3A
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
            style.setFillForegroundColor(new XSSFColor(new byte[]{(byte) 241, (byte) 245, (byte) 249}, null)); // #F1F5F9
            style.setFillPattern(FillPatternType.SOLID_FOREGROUND);
        }
        style.setVerticalAlignment(VerticalAlignment.CENTER);
        style.setBorderBottom(BorderStyle.THIN);
        style.setBottomBorderColor(IndexedColors.GREY_25_PERCENT.getIndex());
        return style;
    }

    private PatientDto toSimpleDto(Patient p, boolean isClinical) {
        PatientDto dto = new PatientDto();
        dto.setId(p.getId() != null ? String.valueOf(p.getId()) : null);
        dto.setClinicaId(p.getClinica() != null && p.getClinica().getId() != null ? String.valueOf(p.getClinica().getId()) : null);
        dto.setUsuarioId(p.getUsuario() != null && p.getUsuario().getId() != null ? String.valueOf(p.getUsuario().getId()) : null);
        dto.setTipoDocumento(p.getTipoDocumento());
        dto.setNumeroDocumento(p.getNumeroDocumento());
        dto.setNombres(p.getNombres());
        dto.setApellidos(p.getApellidos());
        dto.setFechaNacimiento(p.getFechaNacimiento());
        dto.setTelefono(p.getTelefono());
        dto.setCorreo(p.getCorreo());
        dto.setEstado(p.getEstado());
        dto.setCiudad(p.getCiudad());
        dto.setDireccion(p.getDireccion());
        dto.setTipoSangre(p.getTipoSangre());
        dto.setSeguro(p.getSeguro());
        if (isClinical) {
            dto.setAlergias(p.getAlergias());
            dto.setAntecedentesMedicos(p.getAntecedentesMedicos());
            dto.setMedicamentos(p.getMedicamentos());
        }
        dto.setFechaCreacion(p.getFechaCreacion());
        dto.setFechaActualizacion(p.getFechaActualizacion());
        return dto;
    }
}
