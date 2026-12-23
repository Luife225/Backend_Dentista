package pe.edu.utp.coronyx.backend.controller;

import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import pe.edu.utp.coronyx.backend.dto.SupplierExcelDtos.SupplierDto;
import pe.edu.utp.coronyx.backend.dto.SupplierExcelDtos.SupplierImportConfirmResponse;
import pe.edu.utp.coronyx.backend.dto.SupplierExcelDtos.SupplierImportPreviewResponse;
import pe.edu.utp.coronyx.backend.security.UserPrincipal;
import pe.edu.utp.coronyx.backend.service.SupplierExcelService;

import java.time.LocalDate;
import java.util.List;

@RestController
@RequestMapping("/api/v1/proveedores")
public class SupplierController {

    private static final MediaType XLSX_MEDIA_TYPE = MediaType.parseMediaType(
            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
    );

    private final SupplierExcelService supplierExcelService;

    public SupplierController(SupplierExcelService supplierExcelService) {
        this.supplierExcelService = supplierExcelService;
    }

    @GetMapping
    public ResponseEntity<List<SupplierDto>> listSuppliers(@AuthenticationPrincipal UserPrincipal principal) {
        return ResponseEntity.ok(supplierExcelService.listSuppliers(principal));
    }

    @GetMapping("/excel/template")
    public ResponseEntity<byte[]> downloadTemplate(@AuthenticationPrincipal UserPrincipal principal) {
        byte[] content = supplierExcelService.generateTemplate(principal);
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(XLSX_MEDIA_TYPE);
        headers.setContentDisposition(ContentDisposition.attachment()
                .filename("plantilla_proveedores_coronyx.xlsx")
                .build());
        return ResponseEntity.ok().headers(headers).body(content);
    }

    @GetMapping("/excel/export")
    public ResponseEntity<byte[]> exportSuppliers(@AuthenticationPrincipal UserPrincipal principal) {
        byte[] content = supplierExcelService.exportSuppliers(principal);
        String filename = "proveedores_coronyx_" + LocalDate.now() + ".xlsx";
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(XLSX_MEDIA_TYPE);
        headers.setContentDisposition(ContentDisposition.attachment()
                .filename(filename)
                .build());
        return ResponseEntity.ok().headers(headers).body(content);
    }

    @PostMapping(value = "/excel/preview", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<SupplierImportPreviewResponse> previewImport(
            @RequestPart("file") MultipartFile file,
            @AuthenticationPrincipal UserPrincipal principal) {
        return ResponseEntity.ok(supplierExcelService.previewImport(file, principal));
    }

    @PostMapping(value = "/excel/import", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<SupplierImportConfirmResponse> confirmImport(
            @RequestPart("file") MultipartFile file,
            @AuthenticationPrincipal UserPrincipal principal) {
        return ResponseEntity.ok(supplierExcelService.confirmImport(file, principal));
    }
}
