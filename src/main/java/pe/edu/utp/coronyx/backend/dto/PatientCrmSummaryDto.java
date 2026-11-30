package pe.edu.utp.coronyx.backend.dto;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;

public class PatientCrmSummaryDto {
    public String pacienteId;
    public String usuarioId;
    public String nombres;
    public String apellidos;
    public String nombreCompleto;
    public String tipoDocumento;
    public String numeroDocumento;
    public String telefono;
    public String correo;
    public LocalDate fechaNacimiento;
    public String ciudad;
    public String seguro;
    public String estado;

    // Historial de citas reales
    public int totalCitas;
    public int citasCompletadas;
    public OffsetDateTime ultimaVisitaFecha;
    public String ultimaVisitaMotivo;
    public String ultimaVisitaDoctor;

    // Próxima cita activa
    public String proximaCitaId;
    public OffsetDateTime proximaCitaInicio;
    public OffsetDateTime proximaCitaFin;
    public String proximaCitaMotivo;
    public String proximaCitaDoctor;
    public String proximaCitaConsultorio;
    public String proximaCitaModalidad;
    public String proximaCitaMeetUrl;
    public String proximaCitaEstado;

    // Finanzas reales desde Caja
    public BigDecimal saldoPendiente = BigDecimal.ZERO;
    public int cargosPendientesCount;
    public String conceptoPendiente;

    // Inteligencia de Fidelización y Escenarios
    public boolean esCumpleanosHoy;
    public Integer diasParaCumpleanos;
    public Integer edadCumplir;
    public boolean esClienteFiel;
    public String nivelFidelidad; // NUEVO | REGULAR | FIEL | VIP
    public boolean requiereRecallPreventivo;
    public String escenarioRecomendado;
    public List<String> etiquetasInteligentes = new ArrayList<>();
}
