package pe.edu.utp.coronyx.backend.service;

import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.util.CellRangeAddress;
import org.apache.poi.xssf.usermodel.XSSFSheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.web.MockMultipartFile;
import pe.edu.utp.coronyx.backend.dto.InventoryExcelDtos.InventoryImportPreviewResponse;
import pe.edu.utp.coronyx.backend.dto.PatientExcelDtos.PatientImportPreviewResponse;
import pe.edu.utp.coronyx.backend.dto.SupplierExcelDtos.SupplierImportConfirmResponse;
import pe.edu.utp.coronyx.backend.dto.SupplierExcelDtos.SupplierImportPreviewResponse;
import pe.edu.utp.coronyx.backend.model.Clinic;
import pe.edu.utp.coronyx.backend.model.InventoryItem;
import pe.edu.utp.coronyx.backend.model.Supplier;
import pe.edu.utp.coronyx.backend.repository.CatalogImportBatchRepository;
import pe.edu.utp.coronyx.backend.repository.ClinicRepository;
import pe.edu.utp.coronyx.backend.repository.InventoryItemRepository;
import pe.edu.utp.coronyx.backend.repository.PatientRepository;
import pe.edu.utp.coronyx.backend.repository.SupplierRepository;
import pe.edu.utp.coronyx.backend.security.UserPrincipal;

import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class BulkExcelModulesUnitTest {

    @Mock
    private PatientRepository patientRepository;
    @Mock
    private InventoryItemRepository inventoryItemRepository;
    @Mock
    private CatalogImportBatchRepository batchRepository;
    @Mock
    private SupplierRepository supplierRepository;
    @Mock
    private ClinicRepository clinicRepository;

    private PatientExcelService patientExcelService;
    private InventoryExcelService inventoryExcelService;
    private SupplierExcelService supplierExcelService;

    private UserPrincipal adminPrincipal;
    private Clinic clinic;

    @BeforeEach
    void setUp() {
        patientExcelService = new PatientExcelService(patientRepository, clinicRepository);
        inventoryExcelService = new InventoryExcelService(inventoryItemRepository, batchRepository, clinicRepository);
        supplierExcelService = new SupplierExcelService(supplierRepository, clinicRepository);

        clinic = new Clinic();
        clinic.setId(1L);
        clinic.setNombre("CEMAFROSALUD");

        adminPrincipal = mock(UserPrincipal.class);
        lenient().when(adminPrincipal.getClinicaId()).thenReturn(1L);
        lenient().when(adminPrincipal.getRol()).thenReturn("ADMIN_CLINICA");
        lenient().when(adminPrincipal.isSuperAdmin()).thenReturn(false);
    }

    @Test
    void patientExcelParsesCemafrosaludClientesFormatWithPrefixAndFakeBirthday() throws Exception {
        when(patientRepository.findByClinicaIdOrderByFechaCreacionDesc(1L)).thenReturn(List.of());

        byte[] bytes;
        try (XSSFWorkbook wb = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            XSSFSheet sheet = wb.createSheet("Clientes (2)");
            Row h = sheet.createRow(2); // fila 3 como en CEMAFROSALUD
            h.createCell(0).setCellValue("RUC / DNI");
            h.createCell(1).setCellValue("cumpleaños");
            h.createCell(2).setCellValue("CLIENTE");
            h.createCell(4).setCellValue("CIUDAD");
            h.createCell(5).setCellValue("TELEFONO 1");

            Row r1 = sheet.createRow(3);
            r1.createCell(0).setCellValue("74581239");
            r1.createCell(1).setCellValue("10000123"); // código falso de excel
            r1.createCell(2).setCellValue("Pt Maria Fernanda Castillo Rojas");
            r1.createCell(4).setCellValue("Trujillo");
            r1.createCell(5).setCellValue("948123456");

            Row r2 = sheet.createRow(4);
            r2.createCell(0).setCellValue("20611814497");
            r2.createCell(1).setCellValue("21-Jul"); // fecha parcial
            r2.createCell(2).setCellValue("EMPRESA DENTAL SAC");
            r2.createCell(5).setCellValue("944111222");

            wb.write(out);
            bytes = out.toByteArray();
        }

        MockMultipartFile file = new MockMultipartFile("file", "cemafro.xlsx",
                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", bytes);

        PatientImportPreviewResponse preview = patientExcelService.previewImport(file, adminPrincipal);
        assertEquals(2, preview.totalRows());
        assertEquals(2, preview.validRows());
        assertEquals("DNI", preview.rows().get(0).tipoDocumento());
        assertEquals("Maria Fernanda", preview.rows().get(0).nombres());
        assertEquals("Castillo Rojas", preview.rows().get(0).apellidos());
        assertEquals("RUC", preview.rows().get(1).tipoDocumento());
    }

    @Test
    void inventoryExcelDetectsSectionsServicesAndDuplicates() throws Exception {
        InventoryItem existing = new InventoryItem();
        existing.codigo = "EXIST01";
        existing.nombre = "Guantes Existentes";
        when(inventoryItemRepository.findByClinicaIdOrderByNombreAsc(1L)).thenReturn(List.of(existing));

        byte[] bytes;
        try (XSSFWorkbook wb = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            XSSFSheet sheet = wb.createSheet("BIEN&SERVICIOS");
            Row h = sheet.createRow(2);
            h.createCell(0).setCellValue("CODIGO");
            h.createCell(1).setCellValue("U.M.");
            h.createCell(2).setCellValue("DESCRIPCION");
            h.createCell(3).setCellValue("Precios Unitario");

            // Banner de categoría
            Row sec = sheet.createRow(3);
            sec.createCell(2).setCellValue("BIOSEGURIDAD");

            // Válida
            Row r1 = sheet.createRow(4);
            r1.createCell(0).setCellValue("GUANDESC");
            r1.createCell(1).setCellValue("CAJA");
            r1.createCell(2).setCellValue("Guantes de Nitrilo x 100 unidades");
            r1.createCell(3).setCellValue(28.50);

            // Duplicada con BD
            Row r2 = sheet.createRow(5);
            r2.createCell(0).setCellValue("EXIST01");
            r2.createCell(1).setCellValue("UND");
            r2.createCell(2).setCellValue("Otro producto con código existente");
            r2.createCell(3).setCellValue(10.00);

            // Servicio clínico CPMS
            Row r3 = sheet.createRow(6);
            r3.createCell(0).setCellValue("D1110");
            r3.createCell(1).setCellValue("SER");
            r3.createCell(2).setCellValue("Profilaxis dental adultos");
            r3.createCell(3).setCellValue(120.00);

            wb.write(out);
            bytes = out.toByteArray();
        }

        MockMultipartFile file = new MockMultipartFile("file", "inventario.xlsx",
                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", bytes);

        InventoryImportPreviewResponse preview = inventoryExcelService.previewImport(file, false, adminPrincipal);
        assertEquals(3, preview.totalRows());
        assertEquals(1, preview.validRows());
        assertEquals(1, preview.duplicateRows());
        assertEquals(1, preview.omittedServices());
        assertEquals("BIOSEGURIDAD", preview.rows().get(0).categoria());
        assertEquals("CAJA", preview.rows().get(0).presentacion());
        assertEquals(new BigDecimal("28.50"), preview.rows().get(0).precioUnitario());
    }

    @Test
    void supplierExcelResolvesMergedCellsAndValidatesRuc() throws Exception {
        when(supplierRepository.findByClinicaIdOrderByRazonSocialAsc(1L)).thenReturn(List.of());
        when(clinicRepository.findById(1L)).thenReturn(Optional.of(clinic));
        when(supplierRepository.saveAll(anyList())).thenAnswer(inv -> inv.getArgument(0));

        byte[] bytes;
        try (XSSFWorkbook wb = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            XSSFSheet sheet = wb.createSheet("Proveedores");
            Row h = sheet.createRow(1);
            h.createCell(0).setCellValue("RUC");
            h.createCell(1).setCellValue("RAZON SOCIAL");
            h.createCell(2).setCellValue("AGENTE RETENEDOR");
            h.createCell(3).setCellValue("DEPARTAMENTO");
            h.createCell(4).setCellValue("RUBRO");

            Row r1 = sheet.createRow(2);
            r1.createCell(0).setCellValue("20601234567");
            r1.createCell(1).setCellValue("DENTAL PERU SAC");
            r1.createCell(2).setCellValue("SI");
            r1.createCell(3).setCellValue("LA LIBERTAD");
            r1.createCell(4).setCellValue("ESTOMATOLOGIA");

            Row r2 = sheet.createRow(3);
            r2.createCell(0).setCellValue("10451234567");
            r2.createCell(1).setCellValue("DEPOSITO DENTAL TRUJILLO");
            r2.createCell(2).setCellValue("NO");

            Row r3 = sheet.createRow(4);
            r3.createCell(0).setCellValue("XXXX"); // RUC inválido
            r3.createCell(1).setCellValue("PROVEEDOR SIN RUC");

            // Celdas combinadas para DEPARTAMENTO y RUBRO en filas 2..4
            sheet.addMergedRegion(new CellRangeAddress(2, 4, 3, 3));
            sheet.addMergedRegion(new CellRangeAddress(2, 4, 4, 4));

            wb.write(out);
            bytes = out.toByteArray();
        }

        MockMultipartFile file = new MockMultipartFile("file", "proveedores.xlsx",
                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", bytes);

        SupplierImportPreviewResponse preview = supplierExcelService.previewImport(file, adminPrincipal);
        assertEquals(3, preview.totalRows());
        assertEquals(2, preview.validRows());
        assertEquals(1, preview.errorRows());
        assertEquals("LA LIBERTAD", preview.rows().get(1).departamento());
        assertEquals("ESTOMATOLOGIA", preview.rows().get(1).rubro());
        assertTrue(preview.rows().get(0).agenteRetenedor());

        SupplierImportConfirmResponse confirm = supplierExcelService.confirmImport(file, adminPrincipal);
        assertEquals(2, confirm.importedRows());
        assertEquals(1, confirm.skippedErrorRows());
    }

    @Test
    void smokeTestAgainstRealCemafrosaludWorkbookIfPresent() throws Exception {
        Path realFile = Path.of("C:/Users/Luis/.gemini/antigravity/brain/17bbcea5-7a3c-4a23-afe0-e47f85cf587c/.user_uploaded/media_1797961998389_f03df69e.xlsx");
        if (!Files.exists(realFile)) {
            return;
        }
        when(patientRepository.findByClinicaIdOrderByFechaCreacionDesc(1L)).thenReturn(List.of());
        when(inventoryItemRepository.findByClinicaIdOrderByNombreAsc(1L)).thenReturn(List.of());
        when(supplierRepository.findByClinicaIdOrderByRazonSocialAsc(1L)).thenReturn(List.of());

        byte[] content = Files.readAllBytes(realFile);
        MockMultipartFile file = new MockMultipartFile("file", "cemafrosalud_real.xlsx",
                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", content);

        PatientImportPreviewResponse pRes = patientExcelService.previewImport(file, adminPrincipal);
        PatientImportPreviewResponse pCrmRes = patientExcelService.previewImport(file, true, adminPrincipal);
        byte[] observedBytes = patientExcelService.exportObservedRows(file, true, adminPrincipal);
        InventoryImportPreviewResponse iRes = inventoryExcelService.previewImport(file, false, adminPrincipal);
        SupplierImportPreviewResponse sRes = supplierExcelService.previewImport(file, adminPrincipal);

        System.out.printf("CEMAFRO REAL -> Pacientes estricto: total=%d valid=%d err=%d dup=%d%n",
                pRes.totalRows(), pRes.validRows(), pRes.errorRows(), pRes.duplicateRows());
        System.out.printf("CEMAFRO REAL -> Pacientes CRM (sin DNI): total=%d valid=%d recuperadosCRM=%d err=%d dup=%d observedExcelBytes=%d%n",
                pCrmRes.totalRows(), pCrmRes.validRows(), pCrmRes.recoveredIncompleteRows(), pCrmRes.errorRows(), pCrmRes.duplicateRows(), observedBytes.length);
        System.out.printf("CEMAFRO REAL -> Inventario: total=%d valid=%d err=%d dup=%d servOmit=%d%n",
                iRes.totalRows(), iRes.validRows(), iRes.errorRows(), iRes.duplicateRows(), iRes.omittedServices());
        System.out.printf("CEMAFRO REAL -> Proveedores: total=%d valid=%d err=%d dup=%d%n",
                sRes.totalRows(), sRes.validRows(), sRes.errorRows(), sRes.duplicateRows());

        assertTrue(pRes.totalRows() > 100, "Debe leer más de 100 filas de Clientes (2)");
        assertTrue(pRes.validRows() > 20, "Debe validar múltiples pacientes reales con DNI/RUC");
        assertTrue(pCrmRes.validRows() > pRes.validRows(), "Modo CRM debe recuperar más contactos reales con teléfono");
        assertTrue(pCrmRes.recoveredIncompleteRows() > 500, "Debe recuperar cientos de contactos sin DNI con teléfono válido");
        assertTrue(observedBytes.length > 2000, "Debe generar archivo Excel de observados");
        assertTrue(iRes.totalRows() > 500, "Debe leer más de 500 filas de BIEN&SERVICIOS");
        assertTrue(iRes.validRows() > 100, "Debe validar más de 100 insumos físicos reales");
        assertTrue(iRes.omittedServices() > 100, "Debe detectar procedimientos CPMS");
        assertTrue(sRes.totalRows() > 50, "Debe leer más de 50 filas de Proveedores");
        assertTrue(sRes.validRows() > 50, "Debe validar más de 50 proveedores reales con RUC");
    }
}
