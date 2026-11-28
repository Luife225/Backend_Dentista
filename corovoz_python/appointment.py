"""Local slot extraction. Produces editable drafts only; Java resolves and authorizes IDs."""
import re
from datetime import datetime, timedelta, timezone, date
from knowledge import plain

ZONE = timezone(timedelta(hours=-5))  # Clinic currently operates in Peru (no DST).
DAYS = ["lunes", "martes", "miercoles", "jueves", "viernes", "sabado", "domingo"]
MONTHS = "enero febrero marzo abril mayo junio julio agosto septiembre octubre noviembre diciembre".split()
HOURS = ["cero", "una", "dos", "tres", "cuatro", "cinco", "seis", "siete", "ocho", "nueve", "diez", "once", "doce"]
SERVICE = r"limpieza|control|evaluacion|revision|extraccion|ortodoncia|endodoncia|restauracion"
NAME_STOP = r"\b(?:hoy|manana|pasado|a las?|el|con|por|para|motivo|modalidad|presencial|virtual|de la (?:manana|tarde|noche)|" + "|".join(DAYS) + r")\b"
CREATE = r"agend(?:a|ar|ame|emos|o)|program(?:a|ar|ame|emos|o)|reserv(?:a|ar|ame|emos|o)|cre(?:a|ar|ame|emos|o)|sacar|saca|solicitar|pedir"


def normalize_intent(text):
    # Correct operation vocabulary only: never autocorrect a patient/professional name.
    q = plain(text)
    for typo, word in {"ajendar": "agendar", "agendarr": "agendar", "proximaa": "proxima",
                       "sigiente": "siguiente", "siguente": "siguiente", "reprogramacion": "reprogramar"}.items():
        q = re.sub(r"\b" + typo + r"\b", word, q)
    return q


def date_slot(text, now=None):
    """Return (ISO date or None, was mentioned, clarification). Never accept an invalid date."""
    q = normalize_intent(text)
    today = (now or datetime.now(ZONE)).astimezone(ZONE).date()
    requested = None
    numeric = list(re.finditer(r"\b(\d{4})-(\d{2})-(\d{2})\b|\b(\d{1,2})/(\d{1,2})/(\d{4})\b", text))
    calendar = list(re.finditer(r"\b(\d{1,2}) de (" + "|".join(MONTHS) + r")(?: de (\d{4}))?\b", q))
    days = [i for i, day in enumerate(DAYS) if re.search(r"\b" + day + r"\b", q)]
    relative = re.sub(r"(?:de|por) la manana", "", q)
    relatives = re.findall(r"\bpasado manana\b|\bmanana\b|\bhoy\b", relative)
    count = len(numeric) + len(calendar) + len(days) + len(relatives)
    if count > 1:
        return None, True, "Mencionaste más de una fecha. Indica una sola fecha para la cita."
    try:
        if numeric:
            groups = numeric[0].groups()
            requested = date(int(groups[0]), int(groups[1]), int(groups[2])) if groups[0] else date(int(groups[5]), int(groups[4]), int(groups[3]))
        elif calendar:
            match = calendar[0]
            requested = date(int(match[3] or today.year), MONTHS.index(match[2]) + 1, int(match[1]))
            if not match[3] and requested < today:
                requested = requested.replace(year=today.year + 1)
        elif relatives:
            requested = today + timedelta(days={"hoy": 0, "manana": 1, "pasado manana": 2}[relatives[0]])
        elif days:
            requested = today + timedelta(days=(days[0] - today.weekday()) % 7 or 7)
    except ValueError:
        return None, True, "La fecha indicada no existe. Indica una fecha válida, por ejemplo 28/10/2026."
    return requested.isoformat() if requested else None, bool(count), ""


def time_slot(text, previous=None):
    raw = text.lower()
    for hour, word in enumerate(HOURS):
        raw = re.sub(r"\b" + word + r"\b", str(hour), raw)
    raw = re.sub(r"\buno\b", "1", raw)
    clocks = list(re.finditer(r"\b(?:a las?\s+|(?=\d{1,2}(?::\d{2}|\s*[ap]\.?\s*m)))"
                             r"(\d{1,2})(?::(\d{2})|\s+y\s+(media|cuarto|\d{1,2}))?\s*"
                             r"(a\.?\s*m\.?|p\.?\s*m\.?|de la (?:mañana|manana|tarde|noche))?", raw))
    if not clocks:
        return None, False, ""
    if len(clocks) > 1:
        return None, True, "Mencionaste más de una hora. Indica una sola hora para la cita."
    match = clocks[0]
    hour = int(match[1])
    minute = int(match[2] or ("30" if match[3] == "media" else "15" if match[3] == "cuarto" else match[3] or "0"))
    period = match[4] or ""
    if (period and not 1 <= hour <= 12) or (not period and not 0 <= hour <= 23) or minute > 59:
        return None, True, "La hora indicada no es válida. Indícala en formato de 24 horas."
    if period:
        hour = hour % 12 + (12 if re.search(r"p|tarde|noche", period) else 0)
    elif 1 <= hour <= 12 and not match[2]:
        # Corrections may reuse an already established AM/PM period.
        if previous and re.fullmatch(r"(?:[01]\d|2[0-3]):[0-5]\d", str(previous)) and re.search(r"\b(?:mejor|cambia|cambiar|corrige|corregir)\b", normalize_intent(text)):
            hour = hour % 12 + (12 if int(previous[:2]) >= 12 else 0)
        else:
            return None, True, f"¿A las {hour}:{minute:02d} de la mañana o de la tarde? Indica la hora completa, por ejemplo «a las 15:00»."
    return f"{hour:02d}:{minute:02d}", True, ""


def analyze_appointment(text, now=None, draft=None):
    q = normalize_intent(text)
    draft = draft if isinstance(draft, dict) else None
    create = bool(re.search(r"\b(?:" + CREATE + r")\b", q) and re.search(r"\b(?:citas?|consultas?|turnos?)\b", q))
    if re.search(r"\b(?:como|donde|cancelar|reprogramar|anular)\b", q):
        return None
    # Negation cannot open a form. "No, mejor ..." needs an active draft.
    if re.search(r"\b(?:no|nunca|tampoco|sin)\b", q) and not (draft is not None and re.match(r"no mejor\b", q)):
        return None
    continuation = draft is not None and bool(re.search(r"^(?:para |el |hoy\b|manana\b|pasado |a las? |(?:no )?mejor |con |por |presencial\b|virtual\b|cambia |corrige |" + "|".join(DAYS) + r"\b)", q)
                                                or re.match(r"^\d{1,2}(?::\d{2}|\s*[ap]\.?\s*m)", text.lower()))
    if not create and not continuation:
        return None
    values = {key: (draft or {}).get(key) for key in ("date", "time", "reason", "modality", "dentistSearch", "serviceSearch")}
    values["reason"] = values["reason"] or ""
    updated = []
    clarifications = []
    if re.search(r"\b(?:dos|tres|varias|\d+) citas\b", q):
        clarifications.append("Prepara una cita por vez. Indica los datos de una sola cita.")
    requested_date, has_date, error = date_slot(text, now)
    today = (now or datetime.now(ZONE)).astimezone(ZONE).date().isoformat()
    if requested_date and requested_date < today:
        error = "La fecha indicada ya pasó. Indica una fecha futura."
        requested_date = None
    if error:
        clarifications.append(error)
    if requested_date:
        values["date"] = requested_date
        updated.append("date")
    requested_time, has_time, error = time_slot(text, values["time"])
    if error:
        clarifications.append(error)
    if requested_time:
        values["time"] = requested_time
        updated.append("time")
    stop = NAME_STOP
    name = re.search(r"\b(?:paciente|para|a nombre de)\s+(?!hoy\b|manana\b|pasado\b|el\b|la\b|las\b|una?\b|\d)([a-z ]+)", q)
    search = []
    if name:
        part = re.split(stop, name[1], maxsplit=1)[0]
        search = [t for t in part.split() if t not in {"paciente", "llamado", "llamada", "ella", "el", "esa", "ese", "misma", "mismo", "persona"}]
        if search and re.fullmatch(SERVICE, " ".join(search)):
            search = []
    document = re.search(r"\b(?:dni|documento)\s+(\d{6,12})\b", q)
    if document:
        search = [document[1]]
    if search:
        updated.append("patient")
    dentist = re.search(r"\bcon (?:el |la )?(?:doctor(?:a)?|dr|dra|odontologo|odontologa|profesional)\s+([a-z ]+)", q)
    if dentist:
        terms = re.split(stop, dentist[1], maxsplit=1)[0].split()
        if terms:
            values["dentistSearch"] = " ".join(terms)
            updated.append("dentistSearch")
    service = re.search(r"\b(?:motivo|por|para una?|para)\s*(" + SERVICE + r")\b", q)
    if service:
        values["reason"] = service[1]
        values["serviceSearch"] = service[1]
        updated.extend(["reason", "serviceSearch"])
    modalities = {"VIRTUAL" if item != "presencial" else "PRESENCIAL" for item in re.findall(r"\b(?:virtual|teleodontologia|presencial)\b", q)}
    if len(modalities) == 1:
        values["modality"] = modalities.pop()
        updated.append("modality")
    elif modalities:
        clarifications.append("Indica si la cita será presencial o virtual.")
    missing = [key for key in ("date", "time") if not values[key]]
    if not clarifications and missing:
        clarifications.append("¿Para qué fecha y hora quieres la cita? Indica " + ("la fecha y la hora." if len(missing) == 2 else "la fecha." if missing == ["date"] else "la hora, incluyendo mañana o tarde."))
    values.update(clarification=" ".join(clarifications), updatedFields=updated, missingFields=missing)
    return {"handles": True, "restricted": False, "field": "appointment_draft", "fields": ["appointment_draft"],
            "search": search, "agenda": True, "appointment": values}
