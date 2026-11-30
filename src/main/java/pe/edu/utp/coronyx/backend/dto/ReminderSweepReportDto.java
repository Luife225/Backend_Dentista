package pe.edu.utp.coronyx.backend.dto;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;

public class ReminderSweepReportDto {
    public OffsetDateTime ejecutadoEn;
    public String modoEjecucion; // AUTOMATICO_CRON | MANUAL_OPERADOR
    public int pacientesAnalizados;
    public int citasProximasNotificadas;
    public int cumpleanosNotificados;
    public int pagosPendientesNotificados;
    public int clientesFielesDetectados;
    public int recallPreventivoDetectados;
    public int totalNotificacionesEmitidas;
    public int correosExternosEnviados;
    public List<String> detalleEventos = new ArrayList<>();
}
