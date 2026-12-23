package pe.edu.utp.coronyx.backend.service;

import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.access.AccessDeniedException;
import pe.edu.utp.coronyx.backend.dto.PatientExcelDtos.PatientImportConfirmResponse;
import pe.edu.utp.coronyx.backend.dto.PatientExcelDtos.PatientImportPreviewResponse;
import pe.edu.utp.coronyx.backend.model.Clinic;
import pe.edu.utp.coronyx.backend.model.Patient;
import pe.edu.utp.coronyx.backend.repository.ClinicRepository;
import pe.edu.utp.coronyx.backend.repository.PatientRepository;
import pe.edu.utp.coronyx.backend.security.UserPrincipal;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.*;

class PatientExcelServiceUnitTest {

    private PatientRepository patientRepository;
    private ClinicRepository clinicRepository;
    private PatientExcelService service;
    private UserPrincipal dentistPrincipal;
    private UserPrincipal patientPrincipal;
    private Clinic clinic;

    @BeforeEach
    void setUp() {
        patientRepository = mock(PatientRepository.class);
        clinicRepository = mock(ClinicRepository.class);
        service = new PatientExcelService(patientRepository, clinicRepository);

        clinic = new Clinic();
        clinic.setId(1L);

        dentistPrincipal = mock(UserPrincipal.class);
        when(dentistPrincipal.getClinicaId()).thenReturn(1L);
        when(dentistPrincipal.getRol()).thenReturn("ODONTOLOGO");
        when(dentistPrincipal.isSuperAdmin()).thenReturn(false);

        patientPrincipal = mock(UserPrincipal.class);
        when(patientPrincipal.getClinicaId()).thenReturn(1L);
        when(patientPrincipal.getRol()).thenReturn("PACIENTE");
        when(patientPrincipal.isSuperAdmin()).thenReturn(false);
    }

    @Test
    void generateTemplate_createsValidWorkbookWithHeadersAndInstructions() throws Exception {
        byte[] bytes = service.generateTemplate(dentistPrincipal);
        assertNotNull(bytes);
        assertTrue(bytes.length > 2000);

        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(bytes))) {
            assertNotNull(wb.getSheet(PatientExcelService.SHEET_PATIENTS));
            assertNotNull(wb.getSheet(PatientExcelService.SHEET_INSTRUCTIONS));
            Row header = wb.getSheet(PatientExcelService.SHEET_PATIENTS).getRow(0);
            assertEquals("Tipo Documento *", header.getCell(0).getStringCellValue());
            assertEquals("Número Documento *", header.getCell(1).getStringCellValue());
            assertEquals("Nombres *", header.getCell(2).getStringCellValue());
            assertEquals("Apellidos *", header.getCell(3).getStringCellValue());
        }
    }

    @Test
    void previewAndConfirm_detectsValidRowsErrorsAndDuplicates() throws Exception {
        Patient existing = new Patient();
        existing.setId(99L);
        existing.setClinica(clinic);
        existing.setTipoDocumento("DNI");
        existing.setNumeroDocumento("71234501");
        existing.setNombres("Marina");
        existing.setApellidos("Ríos");
        when(patientRepository.findByClinicaIdOrderByFechaCreacionDesc(1L)).thenReturn(List.of(existing));
        when(clinicRepository.findById(1L)).thenReturn(Optional.of(clinic));
        when(patientRepository.saveAll(anyList())).thenAnswer(inv -> {
            List<Patient> list = inv.getArgument(0);
            long seq = 200L;
            for (Patient p : list) {
                p.setId(seq++);
            }
            return list;
        });

        byte[] xlsx = buildSampleWorkbook(new String[][]{
                // Válida
                {"DNI", "76543210", "Carlos", "Mendoza Silva", "1994-03-20", "948112233", "carlos@test.pe", "Trujillo", "Av. España 120", "O+", "PARTICULAR", "Ninguna", "", ""},
                // Duplicado en BD
                {"DNI", "71234501", "Marina", "Ríos", "2002-01-15", "999888777", "marina@test.pe", "Trujillo", "", "A+", "PARTICULAR", "", "", ""},
                // Duplicado en mismo archivo
                {"DNI", "76543210", "Carlos Repetido", "Mendoza", "1994-03-20", "948112233", "carlos2@test.pe", "Trujillo", "", "O+", "PARTICULAR", "", "", ""},
                // Errores múltiples: DNI corto, apellidos vacío, correo inválido, fecha futura
                {"DNI", "1234", "Ana", "", "2099-01-01", "abc", "correo-malo", "Trujillo", "", "Z+", "PARTICULAR", "", "", ""}
        });

        MockMultipartFile file = new MockMultipartFile(
                "file",
                "pacientes_prueba.xlsx",
                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                xlsx
        );

        PatientImportPreviewResponse preview = service.previewImport(file, dentistPrincipal);
        assertEquals(4, preview.totalRows());
        assertEquals(1, preview.validRows());
        assertEquals(1, preview.errorRows());
        assertEquals(2, preview.duplicateRows());
        assertEquals("VALIDA", preview.rows().get(0).status());
        assertEquals("DUPLICADO", preview.rows().get(1).status());
        assertEquals("DUPLICADO", preview.rows().get(2).status());
        assertEquals("ERROR", preview.rows().get(3).status());
        assertTrue(preview.rows().get(3).errors().size() >= 4);

        PatientImportConfirmResponse confirm = service.confirmImport(file, dentistPrincipal);
        assertEquals(1, confirm.importedCount());
        assertEquals(1, confirm.skippedErrorCount());
        assertEquals(2, confirm.skippedDuplicateCount());
        assertEquals("Carlos", confirm.importedPatients().get(0).getNombres());
        verify(patientRepository, times(1)).saveAll(anyList());
    }

    @Test
    void exportPatients_respectsRoleAndCreatesXlsx() throws Exception {
        Patient p = new Patient();
        p.setId(10L);
        p.setClinica(clinic);
        p.setTipoDocumento("DNI");
        p.setNumeroDocumento("70001122");
        p.setNombres("Lucía");
        p.setApellidos("Paredes");
        p.setFechaNacimiento(LocalDate.of(1992, 8, 10));
        p.setAlergias("Penicilina");
        p.setEstado("ACTIVO");
        p.setFechaCreacion(OffsetDateTime.now());
        when(patientRepository.findByClinicaIdOrderByFechaCreacionDesc(1L)).thenReturn(List.of(p));

        byte[] xlsx = service.exportPatients(dentistPrincipal);
        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(xlsx))) {
            Sheet sheet = wb.getSheetAt(0);
            assertEquals("Lucía", sheet.getRow(1).getCell(2).getStringCellValue());
            assertEquals("Penicilina", sheet.getRow(1).getCell(11).getStringCellValue());
        }
    }

    @Test
    void patientRole_isDeniedAccessToExcelOperations() {
        assertThrows(AccessDeniedException.class, () -> service.generateTemplate(patientPrincipal));
        assertThrows(AccessDeniedException.class, () -> service.exportPatients(patientPrincipal));
    }

    private byte[] buildSampleWorkbook(String[][] rows) throws Exception {
        try (XSSFWorkbook wb = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Sheet sheet = wb.createSheet(PatientExcelService.SHEET_PATIENTS);
            Row header = sheet.createRow(0);
            for (int i = 0; i < PatientExcelService.TEMPLATE_HEADERS.size(); i++) {
                header.createCell(i).setCellValue(PatientExcelService.TEMPLATE_HEADERS.get(i));
            }
            for (int r = 0; r < rows.length; r++) {
                Row row = sheet.createRow(r + 1);
                for (int c = 0; c < rows[r].length; c++) {
                    row.createCell(c).setCellValue(rows[r][c]);
                }
            }
            wb.write(out);
            return out.toByteArray();
        }
    }
}
