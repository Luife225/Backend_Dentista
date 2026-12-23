-- =========================================================================================
-- FLYWAY MIGRATION V27: CAMPOS DE RECUPERACIÓN CRM EN PACIENTE (CUMPLEAÑOS PARCIAL + TEMP)
-- =========================================================================================

-- 1. Ampliar tipo_documento para admitir contactos CRM recuperados sin DNI ('TEMP')
ALTER TABLE paciente DROP CONSTRAINT IF EXISTS paciente_tipo_documento_check;
ALTER TABLE paciente ADD CONSTRAINT paciente_tipo_documento_check
    CHECK (tipo_documento IN ('DNI', 'CE', 'PASAPORTE', 'CC', 'RUC', 'TEMP'));

-- 2. Columnas para rescate de día/mes de cumpleaños (cuando el Excel histórico no trae año)
--    y bandera de ficha con datos pendientes de completar en recepción
ALTER TABLE paciente ADD COLUMN IF NOT EXISTS cumpleanos_mes SMALLINT;
ALTER TABLE paciente ADD COLUMN IF NOT EXISTS cumpleanos_dia SMALLINT;
ALTER TABLE paciente ADD COLUMN IF NOT EXISTS datos_incompletos BOOLEAN NOT NULL DEFAULT FALSE;

-- 3. Poblar cumpleanos_mes y cumpleanos_dia para pacientes que ya tienen fecha_nacimiento
UPDATE paciente
SET cumpleanos_mes = EXTRACT(MONTH FROM fecha_nacimiento)::SMALLINT,
    cumpleanos_dia = EXTRACT(DAY FROM fecha_nacimiento)::SMALLINT
WHERE fecha_nacimiento IS NOT NULL
  AND (cumpleanos_mes IS NULL OR cumpleanos_dia IS NULL);

CREATE INDEX IF NOT EXISTS idx_paciente_cumpleanos ON paciente (clinica_id, cumpleanos_mes, cumpleanos_dia);
