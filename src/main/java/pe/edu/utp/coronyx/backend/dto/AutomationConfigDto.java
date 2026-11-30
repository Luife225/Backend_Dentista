package pe.edu.utp.coronyx.backend.dto;

import java.util.LinkedHashMap;
import java.util.Map;

public class AutomationConfigDto {
    public boolean pilotoAutomaticoActivo = true;
    public boolean autoConfirmarNuevaCita = true;
    public boolean autoRecordatorio24h = true;
    public boolean autoRecordatorio2h = true;
    public boolean autoFelizCumpleanos = true;
    public boolean autoPagosPendientes = true;
    public boolean autoClienteFielVip = true;
    public boolean autoRecallPreventivo = false;

    // Configuración de Identidad Clínica
    public String nombreNegocio = "Clínica Dental Coronyx";
    public String direccion = "Av. Los Frutales 124, La Molina, Lima";
    public String simboloMoneda = "S/";
    public String ladaPais = "51";

    // Canal Correo Automático SMTP (ej. Gmail + Contraseña de Aplicación 16 dígitos)
    public boolean emailAutomaticoActivo = true;
    public String smtpHost = "smtp.gmail.com";
    public int smtpPort = 587;
    public String smtpUsername = "";
    public String smtpAppPassword = ""; // En GET se devuelve enmascarado si ya existe
    public boolean smtpPasswordConfigurado = false;

    // Canal WhatsApp Desatendido (Microservicio QR Baileys o Gateway)
    public boolean whatsappAutomaticoActivo = true;
    public String whatsappGatewayUrl = "http://127.0.0.1:8092";
    public String callMeBotApiKey = "";

    // Plantillas personalizadas sincronizadas desde el Estudio de Mensajes
    public Map<String, String> plantillasMensaje = new LinkedHashMap<>();
    public Map<String, String> plantillasAsunto = new LinkedHashMap<>();
}
