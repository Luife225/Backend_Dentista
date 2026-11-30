# 🚀 Propuesta de Innovación: Sistema Integral de Notificaciones, WhatsApp y Google Calendar (100% Gratuito)
**Proyecto:** CORONYX Dental SaaS  
**Módulos Afectados:** Recepción, Odontólogo, Administrador de Clínica, Portal del Paciente  
**Presupuesto:** **$0.00 USD (Cero Costo)** — Basado en Web Standards, Deep Links, Web Intents y APIs nativas del navegador y PostgreSQL.

---

## 💡 1. Visión y Justificación de Negocio

En la gestión odontológica privada, las dos mayores causas de pérdida económica son el **ausentismo a las citas programadas (*No-Show*, 18% a 25% de pérdida de ingresos)** y la **falta de seguimiento y fidelización post-atención**.

Implementar servicios empresariales de mensajería (como Meta Cloud API o Twilio) implica costos fijos en dólares por cada plantilla de mensaje ($0.05 a $0.08 por envío). **Esta propuesta resuelve el 100% de la necesidad con $0 de presupuesto**, aprovechando los protocolos oficiales de comunicación de WhatsApp, Google Calendar y el navegador web.

---

## 🛠️ 2. Arquitectura de las 5 Innovaciones Gratuitas

```mermaid
flowchart TD
    subgraph S1 ["1. Base de Datos PostgreSQL"]
        DB1[("paciente\n(fecha_nacimiento, telefono)")]
        DB2[("cita\n(inicio_en, fin_en, modalidad)")]
        DB3[("notificacion\n(tipo_evento, leida)")]
    end

    subgraph S2 ["2. Motores de Notificación ($0 Costo)"]
        WPP["💬 Motor WhatsApp Deep Link\n(wa.me API URI con Plantillas)"]
        GCAL["📅 Motor Google Calendar & .ICS\n(Web Intent Universal)"]
        DESK["🔔 Web Notifications API\n(Alertas de Escritorio en Navegador)"]
        INAPP["📲 Centro de Notificaciones In-App\n(Campana en Tiempo Real)"]
    end

    subgraph S3 ["3. Experiencia por Rol"]
        ADM["👨‍💼 ADMIN: Configuración de Plantillas y Teléfonos"]
        REC["👩‍💼 RECEPCIÓN: Recordatorios 1-Click y Cumpleaños"]
        ODO["👨‍⚕️ ODONTÓLOGO: Alertas Clínicas y Cuidados Post-Op"]
        PAC["👤 PACIENTE: Guardar en Calendario y WhatsApp Directo"]
    end

    DB1 & DB2 --> WPP & GCAL & DESK
    DB3 --> INAPP
    WPP & GCAL --> REC & PAC & ODO
    DESK & INAPP --> ODO & REC & ADM
```

---

## 📱 3. Detalle de las Innovaciones Propuestas

### Innovación 1: Automatización de WhatsApp en 1-Clic (`wa.me`) con Plantillas Clínicas
No requiere pago de API ni aprobación de Meta. Utiliza el protocolo oficial universal `https://wa.me/51[telefono]?text=[mensaje_codificado]` para abrir directamente WhatsApp Web (en PC) o la App nativa (en móvil/tablet) con el texto prellenado y personalizado.

#### Casos de Uso con Botones Directos:
1. **Recordatorio de Cita Odontológica (24h antes):**
   > *"Hola **Marina**, te saludamos de **Coronyx Dental** 🦷. Te recordamos tu cita programada para mañana **Jueves 12/11 a las 10:30 AM** con la **Dra. Camila Soto** en el **Sillón 1**.  
   > 📍 Dirección: Av. Los Frutales 124, La Molina  
   > 🔗 Ubicación en Maps: https://maps.google.com/?q=Coronyx+Dental  
   > Por favor responde este mensaje con 'CONFIRMO' para asegurar tu turno."*

2. **🎂 Fidelización por Cumpleaños con Beneficio Clínico:**
   - En el Dashboard y Agenda de Recepción, se muestra la tarjeta: **"🎂 2 Pacientes cumplen años hoy"**.
   - Con un solo clic en el botón verde *"Felicitar por WhatsApp"*, se abre:
   > *"¡Feliz Cumpleaños, **Carlos**! 🎉🎂  
   > En **Coronyx Dental** celebramos contigo. Como regalo especial por tu día, tienes un **20% de descuento en tu próxima limpieza dental con ultrasonido (profilaxis)** durante todo este mes.  
   > ¡Que pases un día extraordinario junto a tu familia! 🦷✨"*

3. **Instrucciones de Cuidados Post-Operatorios (Odontología Asistencial):**
   - Al finalizar una extracción dental, endodoncia o cirugía, el odontólogo o recepcionista presiona *"Enviar Cuidados Post-Op"* por WhatsApp:
   > *"Estimado(a) **Marina**, esperamos que te sientas muy bien tras tu atención de hoy con la **Dra. Camila Soto**.  
   > 📌 **Recomendaciones importantes para las próximas 24 horas:**  
   > 1. No consumir alimentos ni bebidas calientes.  
   > 2. Mantener la gasa mordida por 30 minutos.  
   > 3. No realizar esfuerzos físicos ni enjuagues bruscos.  
   > 4. Tomar la medicación prescrita según la receta entregada.  
   > 📞 Ante cualquier emergencia comunícate directamente con nosotros a este número."*

---

### Innovación 2: Sincronización Universal de Citas en Google Calendar (.ics + Web Intent)
Permite al paciente y al odontólogo registrar su turno directamente en su calendario digital para recibir alarmas nativas en Android, iPhone o PC.

1. **Web Intent de Google Calendar (1-Clic en Web):**
   - Genera una URL parametrizada:
     ```text
     https://calendar.google.com/calendar/render?action=TEMPLATE&text=Cita+Odontológica+Coronyx+-+Dra.+Camila+Soto&dates=20261115T150000Z/20261115T153000Z&details=Consulta+asistencial+en+Sillón+1.+Sede+Central.&location=Coronyx+Dental,+Av.+Los+Frutales+124
     ```
   - Abre la ventana de Google Calendar del usuario con el título, fecha, hora, consultorio y enlace de videollamada (si la cita es de tipo `VIRTUAL`) listos para guardar.

2. **Generación de Archivo iCalendar (`.ics`) descargable:**
   - Generado en milisegundos en el Frontend (cero carga de servidor) para pacientes que usan Apple Calendar (iOS), Outlook o Samsung Calendar.

---

### Innovación 3: Alertas Nativas de Escritorio (Web Notifications API)
- Para que la recepcionista o el odontólogo no pierdan una cita si tienen el navegador minimizado.
- **Cómo funciona:**
  - El navegador solicita permiso de notificación estándar: `Notification.requestPermission()`.
  - Un temporizador ligero revisa citas en los próximos 15 minutos.
  - Cuando falten 15 minutos, Windows/Mac muestra la notificación del sistema:
    > **🔔 Coronyx Dental — Próximo Turno en 15 min**  
    > *Paciente: Marina Ríos Demo — Dra. Camila Soto (Sillón 1)*

---

### Innovación 4: "Semáforo Clínico" de Alergias Críticas en Tiempo Real
- **Innovación en Seguridad del Paciente (Riesgo Clínico):**
  - Si un paciente tiene registrada una alergia severa (ej. **Alergia a la Penicilina**, **Látex** o **Anestesia local**), al momento en que el Odontólogo abre su Historia Clínica o la Recepcionista abre su cita, se dispara una notificación visual flotante de alerta médica color rojo:
    > **⚠️ ALERTA MÉDICA: PACIENTE ALÉRGICO A PENICILINA**  
    > *Verifique la prescripción farmacológica antes de emitir recetas.*

---

### Innovación 5: Panel de Configuración para el Administrador (`Consultorio.tsx`)
En la pestaña **Integraciones** de `Consultorio.tsx`, en lugar de tarjetas estáticas sin funcionalidad:
1. **Configuración de WhatsApp:**
   - Campo para el número oficial de la clínica.
   - Editor de plantillas con variables dinámicas: `{paciente}`, `{fecha}`, `{hora}`, `{doctor}`, `{sede}`.
   - Switch de activación: `[✔] Habilitar recordatorios WhatsApp`.
2. **Configuración de Calendario:**
   - Switch de activación: `[✔] Habilitar botón Google Calendar`.
   - Selector de tiempo de anticipación de alarma (15 min, 1 hora, 1 día).

---

## 📊 4. Matriz de Roles y Accesos

| Funcionalidad | ADMIN_CLINICA | RECEPCIONISTA | ODONTOLOGO | PACIENTE |
| :--- | :---: | :---: | :---: | :---: |
| **Configurar Teléfono y Plantillas de WhatsApp** | ✅ Total | ❌ | ❌ | ❌ |
| **Enviar Recordatorio de Cita por WhatsApp** | ✅ | ✅ (Frecuente) | ✅ | ❌ |
| **Enviar Saludos de Cumpleaños por WhatsApp** | ✅ | ✅ (Frecuente) | ❌ | ❌ |
| **Enviar Cuidados Post-Operatorios por WhatsApp** | ❌ | ✅ | ✅ (Frecuente) | ❌ |
| **Añadir Cita a mi Google Calendar** | ✅ | ✅ | ✅ (Sus citas) | ✅ (Su cita) |
| **Alertas Nativas de Escritorio (15 min antes)** | ✅ | ✅ | ✅ | ❌ |
| **Alerta Clínica de Alergia Crítica** | ❌ | ❌ | ✅ (Obligatorio) | ❌ |

---

## 🚀 5. Beneficios para la Sustentación Académica (Evaluación APF3)

1. **Impacto Visual Inmediato:** El jurado puede ver cómo al pulsar un botón en el sistema se abre WhatsApp con el mensaje ya redactado y con los datos del paciente real en vivo.
2. **Cero Dependencia de Terceros:** No depende de saldos de tarjetas de crédito, cuentas de Twilio o aprobaciones de Facebook/Meta que puedan fallar durante la demostración.
3. **Cumplimiento de Requerimientos No Funcionales:** Seguridad de datos, confidencialidad médica y alta disponibilidad.

