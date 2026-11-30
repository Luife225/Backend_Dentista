"""Bounded intent plans for authorized Java queries, with no records or permissions here."""
import calendar
import re
from datetime import date, datetime, timedelta
from appointment import ZONE, NAME_STOP, date_slot, normalize_intent


def named_filters(q):
    """Extract explicit names without resolving or broadening a requested filter."""
    professional = r"doctor(?:a)?|dr|dra|odontolog[oa]|dentista|profesional"
    dentist = re.search(r"\b(?:del|de la|con(?: el| la)?) (?:" + professional + r") ([a-z ]+)", q)
    patient = re.search(r"\b(?:citas?|consultas?|agenda) (?:de(?:l| la)?|para)(?: el| la)? (?:paciente )?(?!(?:hoy|manana|ayer|este|esta|" + professional + r")\b)([a-z ]+)", q)
    stop = NAME_STOP + r"|\b(?:ayer|este mes|esta semana|confirmadas?|canceladas?|anuladas?|pendientes?|finalizadas?|completadas?)\b"
    def terms(match):
        return re.split(stop, match[1], maxsplit=1)[0].split() if match else []
    return terms(dentist), terms(patient)


def analyze_operations(text, context=None, now=None):
    q = normalize_intent(text)
    context = context if isinstance(context, dict) else {}
    if re.search(r"\b(?:pieza|piezas|diente|dientes|odontograma)\b", q):
        return None
    if re.search(r"\b(?:nunca|tampoco)\b|\bno (?:me |nos )?(?:quiero|deseo|muestres|muestr[ae]s?|ensenes|consultes|busques|abras)\b", q):
        return None
    manage_selected = re.fullmatch(r"(?:corovoz )?(?:(?:quiero|necesito) )?(?:reprograma(?:r)?|mover|cambia(?:r)?|cancela(?:r)?|anula(?:r)?) (?:esta|esa|la) cita", q)
    if not manage_selected and re.search(r"^(?:corovoz )?(?:como|donde)\b|\b(?:agendar|programar|reservar|cancelar|reprogramar|mover|cambiar)\b", q):
        return None
    today = (now or datetime.now(ZONE)).astimezone(ZONE).date()
    requested, mentioned, error = date_slot(text, now)
    start = requested or today.isoformat()
    end = start
    if "este mes" in q or "del mes" in q:
        start = today.replace(day=1).isoformat()
        end = today.replace(day=calendar.monthrange(today.year, today.month)[1]).isoformat()
    elif "esta semana" in q:
        monday = today - timedelta(days=today.weekday())
        start, end = monday.isoformat(), (monday + timedelta(days=6)).isoformat()
    elif "ayer" in q:
        start = end = (today - timedelta(days=1)).isoformat()
    # Java uses [start, end), including the entire final clinic day.
    end = (date.fromisoformat(end) + timedelta(days=1)).isoformat()

    metric = None
    if re.search(r"\brentabilidad\b", q):
        metric = "profitability"
    elif re.search(r"\b(?:utilidades?|ganancias?|ganando|beneficios?)\b", q):
        metric = "profit"
    elif re.search(r"\b(?:cuentas por cobrar|pendiente de cobro|pendiente de cobrar|deudas?|saldos?)\b", q):
        metric = "receivables"
    elif re.search(r"\b(?:facturad[oa]|facturo|facturacion|ventas?|vendimos)\b", q):
        metric = "sales"
    elif re.search(r"\b(?:ingresos|cobramos|cobrado|cobros|recaudacion|recaudado)\b|\bcuanto (?:dinero )?(?:ha )?ingreso\b", q):
        metric = "collections"
    elif re.search(r"\bpacientes? (?:nuevos?|recien registrados?)\b", q):
        metric = "new_patients"
    elif re.search(r"\b(?:cuant[oa]s|cantidad|total|numero)\b", q):
        if re.search(r"\bcitas?\b", q):
            metric = "appointments"
        elif re.search(r"\bpacientes?\b", q):
            metric = "patients"
    if metric and metric != "appointments":
        return {"handles": True, "restricted": False, "field": "analytics", "fields": ["analytics"],
                "search": [], "agenda": False,
                "metric": metric, "query": {"metric": metric, "date": start, "endDate": end, "clarification": error}}

    selection = None
    if manage_selected:
        selection = "manage"
    elif context and re.fullmatch(r"(?:y )?(?:la |el )?(?:primera|primero|primera cita)", q):
        selection = "first"
    elif context and re.search(r"\bcon (?:que|cual) (?:odontologo|doctor|dentista|profesional)\b", q):
        selection = "professional"
    if selection:
        context_date = context.get("date") or start
        context_end = context.get("endDate") or (date.fromisoformat(context_date) + timedelta(days=1)).isoformat()
        return {"handles": True, "restricted": False, "field": "agenda", "fields": ["agenda"],
                "search": [], "agenda": True,
                "query": {"mode": "list", "date": context_date,
                          "endDate": context_end,
                          "status": context.get("status"), "selection": selection,
                          "dentistSearch": context.get("dentistSearch") or [],
                          "patientSearch": context.get("patientSearch") or [],
                          "appointmentId": context.get("appointmentId"), "clarification": ""}}

    dentist_search, patient_search = named_filters(q)
    # Explicit patient/possessive queries retain patient resolution and its scope.
    if re.search(r"\b(?:su siguiente|su proxima|sus citas|tiene su)\b", q):
        return None
    next_query = bool(re.search(r"\b(?:proxima|proximo|siguiente) (?:cita|consulta|paciente)\b|\bcita que sigue\b|\bquien viene despues\b", q))
    # A person's name after the intent belongs to the existing patient resolver.
    if next_query and not dentist_search and re.search(r"\b(?:cita|consulta) (?:de|del|para)\b", q):
        return None
    statuses = {
        "CANCELADA": r"canceladas?|anuladas?",
        "FINALIZADA": r"completadas?|finalizadas?|atendidas?",
        "CONFIRMADA": r"confirmadas?",
        "PROGRAMADA": r"pendientes?(?: de confirmacion)?|sin confirmar",
        "NO_SHOW": r"inasistencias?|no asistio|no asistieron|ausentes",
    }
    attendance_rate = bool(re.search(r"\b(?:porcentaje|tasa)\b", q) and re.search(r"\b(?:" + statuses["NO_SHOW"] + r")\b", q))
    found = [status for status, expression in statuses.items() if re.search(r"\b(?:" + expression + r")\b", q)]
    list_query = bool(re.search(r"\b(?:citas|agenda|pacientes que vienen|pacientes tengo)\b", q) and (
        mentioned or found or re.search(r"\b(?:del dia|esta semana|este mes)\b", q)))
    # Omitted noun is natural when asking for a known status, e.g. "las anuladas".
    list_query = list_query or metric == "appointments" or attendance_rate or bool(dentist_search or patient_search) or bool(found and re.search(r"\b(?:muestrame|ensename|cuales|ver|las)\b", q))
    if not next_query and not list_query:
        return None
    if len(found) > 1:
        error = "Indica un solo estado de citas para la consulta."
    if {"o", "y"}.intersection(dentist_search + patient_search):
        error = "Indica un solo paciente y un solo profesional para filtrar la agenda."
    return {"handles": True, "restricted": False, "field": "agenda", "fields": ["agenda"],
            "search": [], "agenda": True,
            "query": {"mode": "next" if next_query else "attendance_rate" if attendance_rate else "count" if metric == "appointments" else "list", "date": start,
                      "endDate": None if next_query else end, "status": found[0] if len(found) == 1 and not attendance_rate else None,
                      "dentistSearch": dentist_search, "patientSearch": patient_search,
                      "selection": None, "clarification": error}}
