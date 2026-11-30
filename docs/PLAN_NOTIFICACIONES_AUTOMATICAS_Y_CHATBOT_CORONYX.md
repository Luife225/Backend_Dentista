# Plan de Ingeniería: Notificaciones 100% Automáticas (Zero-Click) y Chatbot Inteligente Coronyx

> **Autor:** Equipo Coronyx Dental  
> **Fecha:** 12 de Noviembre de 2026  
> **Restricción de Costo:** $0.00 USD (100% Gratuito / Free-Tier Perpetuo / Sin Tarjeta de Crédito)  
> **Compatibilidad:** Despliegue en producción en Railway (Spring Boot + PostgreSQL + React + Vite)

---

## 1. Diagnóstico y Visión General

El usuario solicita dos capacidades de alto impacto:
1. **Notificaciones 100% Automáticas (Desatendidas / Sin Clics):** Que el sistema envíe recordatorios de citas y saludos de cumpleaños en segundo plano a horas programadas (ej. 8:00 AM o 24h antes), extrayendo información real de la base de datos (pacientes, doctores, fechas, consultorios) sin que una secretaria tenga que presionar ningún botón.
2. **Chatbot Coronyx para Pacientes:** Un asistente virtual interactivo en el portal del paciente que responda consultas clínicas frecuentes, triaje básico de molestias dentales, consulte sus citas activas y derive a recepción cuando sea necesario.

---

## 2. Arquitectura de Notificaciones Desatendidas (Zero-Click & Zero-Cost)

```mermaid
flowchart TD
    subgraph SpringBoot ["Backend Spring Boot (Railway)"]
        Cron["@Scheduled Cron Job<br>(Ej: Diario 08:00 AM & 19:00 PM)"]
        Query["PostgreSQL JPA Repository<br>SELECT c FROM Cita c WHERE c.inicioEn BETWEEN :tomorrowStart AND :tomorrowEnd"]
        Engine["Notification Dispatcher Engine"]
        Cron --> Query
        Query --> Engine
    end

    subgraph CanalesGratuitos ["Canales Automáticos Desatendidos ($0.00)"]
        CanalEmail["Canal 1: Email HTML Transaccional + .ICS Adjunto<br>(Resend API / Brevo / Spring Mail SMTP)"]
        CanalWhatsAppAuto["Canal 2: WhatsApp Desatendido API Free<br>(CallMeBot Gateway / Evolution API Node.js)"]
        CanalWebPush["Canal 3: Web Push Notifications PWA<br>(Estándar VAPID Browser / Móvil)"]
    end

    subgraph Destinatarios ["Receptores Reales"]
        PacienteReal["Paciente Real (Email / Teléfono / Dispositivo)"]
        DoctorReal["Odontólogo / Recepción"]
    end

    Engine -->|Envío Automático| CanalEmail
    Engine -->|Envío Automático| CanalWhatsAppAuto
    Engine -->|Envío Automático| CanalWebPush

    CanalEmail --> PacienteReal
    CanalWhatsAppAuto --> PacienteReal
    CanalWebPush --> PacienteReal
```

### Canales Automáticos Evaluados ($0.00 USD)

| Canal | Tecnología / Proveedor | Costo | ¿Requiere Clics? | Viabilidad en Railway |
| :--- | :--- | :--- | :--- | :--- |
| **Email HTML + .ICS** | **Resend API** (3,000 emails/mes gratis) o **Spring Mail SMTP** con Gmail App Password (500/día gratis). | **$0.00** | **NO** (100% en backend) | **Inmediata (10/10)**. Cero riesgo de bloqueo o spam. |
| **WhatsApp Desatendido** | **CallMeBot API** (Gateway HTTP GET para WhatsApp) o **Evolution API** (Microservicio Node en Railway). | **$0.00** | **NO** (Backend dispara `restTemplate.getForObject`) | **Media (8/10)**. Ideal para demos y notificaciones personales. |
| **Web Push (PWA)** | **VAPID WebPush** (RFC 8291). Notificación nativa en la barra de Android/Windows. | **$0.00** | **NO** (Disparada por el servidor a la suscripción del navegador) | **Alta (9/10)**. Funciona como una app de celular sin Google Play. |

---

## 3. Arquitectura del Chatbot Clínico: "Coronyx AI"

```mermaid
flowchart LR
    P["Paciente en PatientApp.tsx"] --> Widget["Widget Chatbot Coronyx<br>(Burbuja interactiva)"]
    Widget --> Hook["useCoronyxChatbot()"]
    Widget --> Context["Inyección de Contexto Real<br>(Nombre del paciente, próximas citas, especialidades)"]
    Context --> AI["Google Gemini 1.5 Flash API<br>(Free Tier: 15 req/min, $0.00)"]
    AI --> Guardrails["Filtro de Seguridad Médica<br>(No reemplaza diagnóstico presencial)"]
    Guardrails --> Widget
```

### ¿Por qué Gemini 1.5 Flash para el Chatbot?
1. **Free Tier Generoso:** 15 solicitudes por minuto (RPM), 1 millón de tokens por día completamente **gratis** a través de Google AI Studio, sin ingresar tarjeta de crédito.
2. **Latencia Ultrarrápida:** Respuestas en menos de 800 milisegundos.
3. **Contexto Clínico en Español:** Comprende odontología en español peruano (calzas, curaciones, profilaxis, exodoncia, endodoncia, ortodoncia, carillas).

### Capacidades del Chatbot Coronyx
1. **Asistente de Citas:** Consulta las citas activas del paciente autenticado:
   * *Paciente:* "¿Cuándo me toca ir al dentista?"
   * *Coronyx AI:* "Hola Luis, tu próxima cita es este **Viernes 14 de Noviembre a las 10:30 AM** con el Dr. Andrés Herrera para Consulta Odontológica en la Sede Central."
2. **Orientación de Síntomas & Preguntas Frecuentes:**
   * *Paciente:* "Siento dolor agudo con bebidas frías, ¿qué puede ser?"
   * *Coronyx AI:* "Podría tratarse de sensibilidad dental o una caries incipiente que expone la dentina. Te sugiero no cepillarte con demasiada fuerza y agendar una revisión. Si el dolor es constante o pulsa, acude a recepción de inmediato."
3. **Cuidados Post-Tratamiento:** Responde dudas tras una extracción o endodoncia.
4. **Botón de Escape Humano:** Si el paciente dice "quiero hablar con alguien" o describe una urgencia traumática (fractura dental, sangrado continuo), el bot despliega un botón directo para transferir la conversación a WhatsApp de Recepción.

---

## 4. Plan de Implementación por Fases

### Fase 1: Motor de Notificaciones Desatendidas en Spring Boot (Backend)
- [ ] **1.1. Dependencia de Correo Transaccional:**
  * Agregar `spring-boot-starter-mail` en `Backend_Dentista/pom.xml`.
- [ ] **1.2. Plantillas HTML Odontológicas:**
  * Crear plantilla de correo institucional con diseño responsive (logo Coronyx, tarjeta de fecha/hora, doctor, mapa de ubicación) y archivo `.ics` estándar adjunto automáticamente.
- [ ] **1.3. Programador `@Scheduled` en Spring Boot:**
  * Crear servicio `NotificationSchedulerService.java`:
    * `enviarRecordatoriosDiarios()`: Se ejecuta a las 08:00 AM (hora Lima). Busca citas de mañana y envía el correo con el `.ics` sin clics humanos.
    * `enviarFelicitacionesCumpleanos()`: Se ejecuta a las 09:00 AM. Busca cumpleañeros del día y envía el saludo con su cupón promocional.
- [ ] **1.4. Canal WhatsApp Desatendido (Opcional Demo):**
  * Integrar cliente HTTP ligero para CallMeBot o endpoint webhook para disparo directo al teléfono registrado.

---

## 5. Chatbot Clínico Inteligente "Coronyx AI" (Frontend)
- [ ] **2.1. Componente Widget Chatbot:**
  * Crear `src/components/features/CoronyxChatbot.tsx` flotante en el portal de pacientes (`PatientApp.tsx`).
- [ ] **2.2. Inyección de Contexto en Tiempo Real:**
  * El componente lee el perfil del paciente logueado (`user.nombres`, `citasProximas`, `doctor`) y el catálogo de especialidades clínicas.
- [ ] **2.3. Integración con Gemini 1.5 Flash:**
  * Servicio `src/services/coronyxAiService.ts` que envía los prompts estructurados con directrices médicas estrictas (descargo de responsabilidad ético, tono empático y lenguaje claro).
- [ ] **2.4. Modo Híbrido (Preguntas Frecuentes Rápidas + Chat Libre):**
  * Píldoras de 1-toque: *"¿Cuándo es mi cita?"*, *"Cuidados tras una extracción"*, *"¿Qué servicios ofrecen?"*, *"Hablar con Recepción"*.
