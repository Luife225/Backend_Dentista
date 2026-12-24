package pe.edu.utp.coronyx.backend.controller;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.core.io.Resource;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import pe.edu.utp.coronyx.backend.dto.AttachmentMlDtos.MlManualFindingRequestDto;
import pe.edu.utp.coronyx.backend.dto.AttachmentMlDtos.MlReviewRequestDto;
import pe.edu.utp.coronyx.backend.dto.AttachmentResponseDto;
import pe.edu.utp.coronyx.backend.dto.UpdateVisibilityRequestDto;
import pe.edu.utp.coronyx.backend.model.Attachment;
import pe.edu.utp.coronyx.backend.security.UserPrincipal;
import pe.edu.utp.coronyx.backend.service.AttachmentService;

import java.util.List;
import java.util.concurrent.TimeUnit;

@RestController
@RequestMapping({"/api/v1/attachments", "/api/v1/archivos"})
public class AttachmentController {

    private final AttachmentService attachmentService;

    public AttachmentController(AttachmentService attachmentService) {
        this.attachmentService = attachmentService;
    }

    /**
     * Carga de archivo binario y persistencia de metadata con compensación.
     */
    @PostMapping(value = {"", "/upload"}, consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<AttachmentResponseDto> upload(
            @RequestParam("file") MultipartFile file,
            @RequestParam("pacienteId") Long pacienteId,
            @RequestParam(value = "tipoArchivo", required = false) String tipoArchivo,
            @RequestParam(value = "regionAnatomica", required = false) String regionAnatomica,
            @RequestParam(value = "citaId", required = false) Long citaId,
            @RequestParam(value = "esVisiblePaciente", required = false, defaultValue = "false") Boolean esVisiblePaciente,
            @AuthenticationPrincipal UserPrincipal principal) {

        AttachmentResponseDto response = attachmentService.upload(
                file, pacienteId, tipoArchivo, regionAnatomica, citaId, esVisiblePaciente, principal);
        return ResponseEntity.status(HttpStatus.CREATED).body(response);
    }

    /**
     * Descarga de binario por proxy autenticado con validación ETag / 304 Not Modified.
     * En cada solicitud se revalida visibilidad y pertenencia a la clínica en tiempo real antes de responder 304 o 200.
     */
    @GetMapping({"/{id}/download", "/{id}/descarga"})
    public ResponseEntity<Resource> download(
            @PathVariable("id") Long id,
            @AuthenticationPrincipal UserPrincipal principal,
            HttpServletRequest request) {

        Attachment attachment = attachmentService.getAttachmentMetadataEntity(id, principal);
        String etag = "\"att-" + attachment.getId() + "-" + attachment.getPesoBytes() + "\"";
        String ifNoneMatch = request != null ? request.getHeader(HttpHeaders.IF_NONE_MATCH) : null;
        if (ifNoneMatch != null && (ifNoneMatch.contains(etag) || "*".equals(ifNoneMatch.trim()))) {
            return ResponseEntity.status(HttpStatus.NOT_MODIFIED)
                    .eTag(etag)
                    .cacheControl(CacheControl.maxAge(24, TimeUnit.HOURS).cachePrivate().immutable())
                    .build();
        }

        Resource resource = attachmentService.download(id, principal);

        MediaType mediaType;
        try {
            mediaType = MediaType.parseMediaType(attachment.getTipoMime());
        } catch (Exception e) {
            mediaType = MediaType.APPLICATION_OCTET_STREAM;
        }

        String safeFilename = attachment.getNombreOriginal() != null
                ? attachment.getNombreOriginal().replace("\"", "").replace("\r", "").replace("\n", "")
                : "adjunto.bin";

        boolean inlineSafe = mediaType.getType().equalsIgnoreCase("image")
                || MediaType.APPLICATION_PDF.isCompatibleWith(mediaType);
        String disposition = (inlineSafe ? "inline" : "attachment") + "; filename=\"" + safeFilename + "\"";

        return ResponseEntity.ok()
                .contentType(mediaType)
                .contentLength(attachment.getPesoBytes())
                .eTag(etag)
                .cacheControl(CacheControl.maxAge(24, TimeUnit.HOURS).cachePrivate().immutable())
                .header(HttpHeaders.CONTENT_DISPOSITION, disposition)
                .header("X-Content-Type-Options", "nosniff")
                .header("Content-Security-Policy", "default-src 'none'; img-src 'self' data:; style-src 'unsafe-inline'; sandbox")
                .body(resource);
    }

    public ResponseEntity<Resource> download(Long id, UserPrincipal principal) {
        return download(id, principal, null);
    }

    /**
     * Consulta de metadata de un archivo.
     */
    @GetMapping("/{id}")
    public ResponseEntity<AttachmentResponseDto> getMetadata(
            @PathVariable("id") Long id,
            @AuthenticationPrincipal UserPrincipal principal) {

        AttachmentResponseDto dto = attachmentService.getAttachmentMetadata(id, principal);
        return ResponseEntity.ok(dto);
    }

    /**
     * Publicar o revocar visibilidad de un archivo para el paciente.
     */
    @PatchMapping({"/{id}/visibility", "/{id}/visibilidad"})
    public ResponseEntity<AttachmentResponseDto> updateVisibility(
            @PathVariable("id") Long id,
            @Valid @RequestBody UpdateVisibilityRequestDto request,
            @AuthenticationPrincipal UserPrincipal principal) {

        AttachmentResponseDto updated = attachmentService.updateVisibility(
                id, request.getEsVisiblePaciente(), principal);
        return ResponseEntity.ok(updated);
    }

    /**
     * Acción directa para publicar archivo.
     */
    @PostMapping({"/{id}/publicar", "/{id}/publish"})
    public ResponseEntity<AttachmentResponseDto> publish(
            @PathVariable("id") Long id,
            @AuthenticationPrincipal UserPrincipal principal) {

        AttachmentResponseDto updated = attachmentService.updateVisibility(id, true, principal);
        return ResponseEntity.ok(updated);
    }

    /**
     * Acción directa para revocar archivo.
     */
    @PostMapping({"/{id}/revocar", "/{id}/revoke"})
    public ResponseEntity<AttachmentResponseDto> revoke(
            @PathVariable("id") Long id,
            @AuthenticationPrincipal UserPrincipal principal) {

        AttachmentResponseDto updated = attachmentService.updateVisibility(id, false, principal);
        return ResponseEntity.ok(updated);
    }

    /**
     * Listado de archivos de un paciente específico.
     */
    @GetMapping({"/patient/{pacienteId}", "/paciente/{pacienteId}"})
    public ResponseEntity<List<AttachmentResponseDto>> listByPatient(
            @PathVariable("pacienteId") Long pacienteId,
            @AuthenticationPrincipal UserPrincipal principal) {

        List<AttachmentResponseDto> list = attachmentService.listByPatient(pacienteId, principal);
        return ResponseEntity.ok(list);
    }

    /**
     * Listado de archivos propios del paciente autenticado (Portal Paciente).
     */
    @GetMapping({"/me", "/mis-archivos"})
    public ResponseEntity<List<AttachmentResponseDto>> listMine(
            @AuthenticationPrincipal UserPrincipal principal) {

        if (principal == null || principal.getPacienteId() == null) {
            throw new AccessDeniedException("No se encontró expediente de paciente asociado a esta sesión.");
        }
        List<AttachmentResponseDto> list = attachmentService.listByPatient(principal.getPacienteId(), principal);
        return ResponseEntity.ok(list);
    }

    /**
     * Fase I: Ejecuta el análisis asistido de caries y caries_profunda en la radiografía adjunta.
     * Exclusivo para ODONTOLOGO de la misma clínica.
     */
    @PostMapping({"/{id}/analyze-ml", "/{id}/analizar-ia"})
    public ResponseEntity<AttachmentResponseDto> analyzeMl(
            @PathVariable("id") Long id,
            @RequestParam(value = "threshold", required = false) Double threshold,
            @AuthenticationPrincipal UserPrincipal principal) {

        AttachmentResponseDto dto = attachmentService.analyzeRadiographWithMl(id, threshold, principal);
        return ResponseEntity.ok(dto);
    }

    /**
     * Fase I: Registra la revisión del odontólogo (ACEPTADO, RECHAZADO, CORREGIDO) sobre los hallazgos ML,
     * preservando siempre intacta la predicción original del modelo.
     */
    @RequestMapping(
            value = {"/{id}/review-ml", "/{id}/revisar-ia"},
            method = {RequestMethod.PATCH, RequestMethod.POST}
    )
    public ResponseEntity<AttachmentResponseDto> reviewMl(
            @PathVariable("id") Long id,
            @RequestBody MlReviewRequestDto request,
            @AuthenticationPrincipal UserPrincipal principal) {

        AttachmentResponseDto dto = attachmentService.reviewRadiographMl(id, request, principal);
        return ResponseEntity.ok(dto);
    }

    /**
     * Registra un hallazgo clínico manual (falso negativo no detectado por el modelo ML)
     * dibujado por el odontólogo directamente sobre la radiografía.
     */
    @PostMapping({"/{id}/manual-finding", "/{id}/hallazgo-manual"})
    public ResponseEntity<AttachmentResponseDto> addManualFinding(
            @PathVariable("id") Long id,
            @RequestBody MlManualFindingRequestDto request,
            @AuthenticationPrincipal UserPrincipal principal) {

        AttachmentResponseDto dto = attachmentService.addManualFinding(id, request, principal);
        return ResponseEntity.status(HttpStatus.CREATED).body(dto);
    }

    /**
     * Elimina un hallazgo manual creado por el odontólogo.
     */
    @DeleteMapping({"/{id}/manual-finding/{findingId}", "/{id}/hallazgo-manual/{findingId}"})
    public ResponseEntity<AttachmentResponseDto> deleteManualFinding(
            @PathVariable("id") Long id,
            @PathVariable("findingId") String findingId,
            @AuthenticationPrincipal UserPrincipal principal) {

        AttachmentResponseDto dto = attachmentService.deleteManualFinding(id, findingId, principal);
        return ResponseEntity.ok(dto);
    }
}
