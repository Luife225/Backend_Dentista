package pe.edu.utp.coronyx.backend.dto;

public class ReminderDispatchRequestDto {
    public Long pacienteId;
    public String escenario; // CITA_PROXIMA, PAGO_PENDIENTE, CUMPLEANOS, CLIENTE_FIEL, RECALL_PREVENTIVO, POST_OPERATORIO, PERSONALIZADO
    public String canal;     // WHATSAPP, EMAIL, AMBOS, IN_APP
    public String asunto;
    public String mensaje;
    public String correoDestino;
    public String telefonoDestino;
}
