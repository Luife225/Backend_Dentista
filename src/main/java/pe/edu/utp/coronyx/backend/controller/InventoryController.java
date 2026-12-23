package pe.edu.utp.coronyx.backend.controller;

import jakarta.validation.Valid;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import pe.edu.utp.coronyx.backend.dto.BusinessDtos.*;
import pe.edu.utp.coronyx.backend.dto.InventoryExcelDtos.InventoryImportConfirmResponse;
import pe.edu.utp.coronyx.backend.dto.InventoryExcelDtos.InventoryImportPreviewResponse;
import pe.edu.utp.coronyx.backend.security.UserPrincipal;
import pe.edu.utp.coronyx.backend.service.InventoryCatalogService;
import pe.edu.utp.coronyx.backend.service.InventoryExcelService;
import pe.edu.utp.coronyx.backend.service.InventoryService;

import java.time.LocalDate;
import java.util.List;

@RestController
@RequestMapping("/api/v1/inventario")
public class InventoryController {
    private static final MediaType XLSX_MEDIA_TYPE = MediaType.parseMediaType(
            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
    );

    private final InventoryService service;
    private final InventoryCatalogService catalogService;
    private final InventoryExcelService excelService;

    @org.springframework.beans.factory.annotation.Autowired
    public InventoryController(InventoryService service,
                               InventoryCatalogService catalogService,
                               InventoryExcelService excelService) {
        this.service = service;
        this.catalogService = catalogService;
        this.excelService = excelService;
    }

    public InventoryController(InventoryService service,
                               InventoryCatalogService catalogService) {
        this(service, catalogService, null);
    }

    @GetMapping("/insumos")
    public List<ItemResponse> list() {
        return service.list();
    }

    @PostMapping("/insumos")
    public ItemResponse create(@Valid @RequestBody ItemRequest dto) {
        return service.create(dto);
    }

    @PutMapping("/insumos/{id}")
    public ItemResponse update(@PathVariable Long id, @Valid @RequestBody ItemRequest dto) {
        return service.update(id, dto);
    }

    @PostMapping("/insumos/{id}/movimientos")
    public ItemResponse move(@PathVariable Long id, @Valid @RequestBody MovementRequest dto) {
        return service.move(id, dto);
    }

    @GetMapping("/insumos/{id}/movimientos")
    public List<MovementResponse> history(@PathVariable Long id) {
        return service.history(id);
    }

    @PostMapping({"/catalogo/previsualizar", "/catalogo/vista-previa"})
    public CatalogPreviewResponse previewCatalog(@RequestBody CatalogPreviewRequest request) {
        List<RawCatalogRow> rows = request != null ? request.effectiveRows() : List.of();
        return catalogService.preview(rows);
    }

    @PostMapping({"/catalogo/confirmar", "/catalogo/confirm"})
    public CatalogImportConfirmResponse confirmCatalog(@Valid @RequestBody CatalogImportConfirmRequest request) {
        return catalogService.confirm(request);
    }

    // ── Carga Masiva y Exportación Excel (BIEN&SERVICIOS) ────────────────────

    @GetMapping("/excel/template")
    public ResponseEntity<byte[]> downloadExcelTemplate(@AuthenticationPrincipal UserPrincipal principal) {
        byte[] content = excelService.generateTemplate(principal);
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(XLSX_MEDIA_TYPE);
        headers.setContentDisposition(ContentDisposition.attachment()
                .filename("plantilla_inventario_coronyx.xlsx")
                .build());
        return ResponseEntity.ok().headers(headers).body(content);
    }

    @GetMapping("/excel/export")
    public ResponseEntity<byte[]> exportInventoryExcel(@AuthenticationPrincipal UserPrincipal principal) {
        byte[] content = excelService.exportInventory(principal);
        String filename = "inventario_bienes_servicios_" + LocalDate.now() + ".xlsx";
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(XLSX_MEDIA_TYPE);
        headers.setContentDisposition(ContentDisposition.attachment()
                .filename(filename)
                .build());
        return ResponseEntity.ok().headers(headers).body(content);
    }

    @PostMapping(value = "/excel/preview", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<InventoryImportPreviewResponse> previewExcelImport(
            @RequestPart("file") MultipartFile file,
            @RequestParam(name = "includeServices", defaultValue = "false") boolean includeServices,
            @AuthenticationPrincipal UserPrincipal principal) {
        return ResponseEntity.ok(excelService.previewImport(file, includeServices, principal));
    }

    @PostMapping(value = "/excel/import", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<InventoryImportConfirmResponse> confirmExcelImport(
            @RequestPart("file") MultipartFile file,
            @RequestParam(name = "includeServices", defaultValue = "false") boolean includeServices,
            @AuthenticationPrincipal UserPrincipal principal) {
        return ResponseEntity.ok(excelService.confirmImport(file, includeServices, principal));
    }
}



