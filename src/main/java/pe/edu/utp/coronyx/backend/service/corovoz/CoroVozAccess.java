package pe.edu.utp.coronyx.backend.service.corovoz;

import org.springframework.stereotype.Service;
import org.springframework.security.access.AccessDeniedException;
import pe.edu.utp.coronyx.backend.repository.*;
import pe.edu.utp.coronyx.backend.security.UserPrincipal;
import java.util.Set;

/** Identity is always supplied by Spring Security, never by conversational text. */
@Service
public class CoroVozAccess {
    private final AppointmentRepository appointments;
    private final AtencionClinicaRepository encounters;
    public CoroVozAccess(AppointmentRepository appointments, AtencionClinicaRepository encounters) {
        this.appointments = appointments; this.encounters = encounters;
    }
    public static void requireSession(UserPrincipal p) {
        if (p == null || !p.hasOperativeClinic() || !Set.of("ADMIN_CLINICA", "ODONTOLOGO", "RECEPCIONISTA").contains(p.getRol()))
            throw new AccessDeniedException("Sesión no autorizada para COROVOZ");
    }
    public boolean canReadPatient(long id, UserPrincipal p) {
        requireSession(p);
        if (!"ODONTOLOGO".equals(p.getRol())) return true; // PatientService separately validates clinic.
        Long doctor = p.getUsuarioClinicaId();
        return doctor != null && (appointments.existsByPacienteIdAndClinicaIdAndOdontologoId(id, p.getClinicaId(), doctor)
                || encounters.existsByPacienteIdAndClinicaIdAndOdontologoId(id, p.getClinicaId(), doctor));
    }
    public void requirePatient(long id, UserPrincipal p) {
        if (!canReadPatient(id, p)) throw new AccessDeniedException("El paciente no pertenece a tu ámbito de atención autorizado");
    }
}
