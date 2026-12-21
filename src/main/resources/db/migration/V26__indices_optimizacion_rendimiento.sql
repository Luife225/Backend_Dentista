-- =========================================================================================
-- PROYECTO CORONYX - OPTIMIZACION DE RENDIMIENTO Y COSTOS POSTGRESQL
-- FLYWAY MIGRATION V26: INDICES COMPUESTOS PARA SESION, AGENDA, PACIENTES, CAJA Y ADJUNTOS
-- Todos los índices usan IF NOT EXISTS para garantizar idempotencia en local y Railway.
-- =========================================================================================

-- 1. Acelera SessionIdentityService.uniquePatient (login y peticiones de rol PACIENTE)
CREATE INDEX IF NOT EXISTS idx_paciente_usuario_id
    ON paciente (usuario_id)
    WHERE usuario_id IS NOT NULL;

-- 2. Acelera listado ordenado de pacientes y conteo por rango de fechas en clínica
CREATE INDEX IF NOT EXISTS idx_paciente_clinica_fecha_desc
    ON paciente (clinica_id, fecha_creacion DESC);

-- 3. Acelera agenda global por rango de fechas (Recepción / Admin sin filtro de odontólogo)
CREATE INDEX IF NOT EXISTS idx_cita_clinica_inicio
    ON cita (clinica_id, inicio_en);

-- 4. Acelera resolución de membresías en login (WHERE usuario_id = ?)
CREATE INDEX IF NOT EXISTS idx_usuario_clinica_usuario_id
    ON usuario_clinica (usuario_id);

-- 5. Acelera consulta de pagos válidos por clínica (SmartReminderService / Directorio CRM)
CREATE INDEX IF NOT EXISTS idx_caja_pago_clinica_anulado
    ON caja_pago (clinica_id, anulado);

-- 6. Acelera listado ordenado de archivos adjuntos por clínica y paciente
CREATE INDEX IF NOT EXISTS idx_archivo_clinica_paciente_fecha
    ON archivo_adjunto (clinica_id, paciente_id, fecha_creacion DESC);
