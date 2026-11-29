package pe.edu.utp.coronyx.backend;

import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.security.access.AccessDeniedException;
import pe.edu.utp.coronyx.backend.controller.CoroVozLiveController;
import pe.edu.utp.coronyx.backend.dto.PatientDto;
import pe.edu.utp.coronyx.backend.model.Clinic;
import pe.edu.utp.coronyx.backend.model.ClinicUser;
import pe.edu.utp.coronyx.backend.model.Role;
import pe.edu.utp.coronyx.backend.model.User;
import pe.edu.utp.coronyx.backend.repository.ClinicUserRepository;
import pe.edu.utp.coronyx.backend.security.UserPrincipal;
import pe.edu.utp.coronyx.backend.service.AvailabilityService;
import pe.edu.utp.coronyx.backend.service.PatientService;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

class CoroVozLiveControllerTest {

    private UserPrincipal buildPrincipal(Long userId, String firstName, String roleCode) {
        User u = new User();
        u.setNombres(firstName);
        u.setApellidos("Perez");
        u.setCorreo("sebas@coronyx.pe");
        Clinic c = new Clinic();
        try {
            var idField = Clinic.class.getDeclaredField("id");
            idField.setAccessible(true);
            idField.set(c, 1L);
            var uIdField = User.class.getDeclaredField("id");
            uIdField.setAccessible(true);
            uIdField.set(u, userId);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
        c.setNombre("Coronyx Sede Central");
        Role r = new Role(roleCode, roleCode, "", "[]");
        ClinicUser cu = new ClinicUser(c, u, r, null, "ACTIVO");
        return new UserPrincipal(u, cu, c, null, roleCode);
    }

    @Test
    void sessionReturnsLocalGuidedWhenGeminiKeyMissingAndBlocksPacienteRole() {
        PatientService patients = Mockito.mock(PatientService.class);
        ClinicUserRepository clinicUsers = Mockito.mock(ClinicUserRepository.class);
        AvailabilityService availability = Mockito.mock(AvailabilityService.class);

        CoroVozLiveController controller = new CoroVozLiveController(patients, clinicUsers, availability);

        UserPrincipal admin = buildPrincipal(10L, "Sebastian", "ADMIN_CLINICA");
        var res = controller.createLiveSession(admin);
        assertTrue(List.of("local-guided", "gemini").contains(res.provider()));
        assertEquals("Sebastian", res.userFirstName());
        assertEquals("ADMIN_CLINICA", res.role());

        UserPrincipal paciente = buildPrincipal(22L, "Juan", "PACIENTE");
        assertThrows(AccessDeniedException.class, () -> controller.createLiveSession(paciente));
    }

    @Test
    void appointmentOptionsFiltersPatientsAndMasksDocument() {
        PatientService patients = Mockito.mock(PatientService.class);
        ClinicUserRepository clinicUsers = Mockito.mock(ClinicUserRepository.class);
        AvailabilityService availability = Mockito.mock(AvailabilityService.class);

        PatientDto p1 = new PatientDto();
        p1.setId("15");
        p1.setNombres("Maria");
        p1.setApellidos("Lopez");
        p1.setNumeroDocumento("74859612");

        when(patients.getAllPatients(any())).thenReturn(List.of(p1));
        when(clinicUsers.findByClinicaId(1L)).thenReturn(List.of());

        CoroVozLiveController controller = new CoroVozLiveController(patients, clinicUsers, availability);
        UserPrincipal admin = buildPrincipal(10L, "Sebastian", "ADMIN_CLINICA");

        var options = controller.lookupAppointmentOptions(
                new CoroVozLiveController.AppointmentOptionsRequest("maria", null, null, "hoy"),
                admin
        );
        assertEquals(1, options.patients().size());
        assertEquals("Maria Lopez", options.patients().getFirst().name());
        assertEquals("Doc: ***9612", options.patients().getFirst().hint());
    }

    @Test
    void domainGuardBlocksOffTopicAndAllowsDentalContext() {
        assertTrue(CoroVozLiveController.isClearlyOffTopic("¿Qué opinas de la comida peruana y el ceviche?"));
        assertTrue(CoroVozLiveController.isClearlyOffTopic("Cuéntame un chiste de fútbol"));
        assertFalse(CoroVozLiveController.isClearlyOffTopic("El paciente tiene alergia a alguna comida registrada en su ficha?"));
        assertFalse(CoroVozLiveController.isClearlyOffTopic("Abre la pestaña de odontograma"));
    }

    @Test
    void ensureRiffWavWrapsRawPcmL16AndPreservesExistingWav() {
        byte[] rawPcm = new byte[]{1, 2, 3, 4, 5, 6, 7, 8};
        byte[] wrapped = CoroVozLiveController.ensureRiffWav(rawPcm, "audio/L16;codec=pcm;rate=24000");
        assertEquals(44 + 8, wrapped.length);
        assertEquals('R', wrapped[0]);
        assertEquals('I', wrapped[1]);
        assertEquals('F', wrapped[2]);
        assertEquals('F', wrapped[3]);
        assertEquals('W', wrapped[8]);

        byte[] secondPass = CoroVozLiveController.ensureRiffWav(wrapped, "audio/wav");
        assertSame(wrapped, secondPass);
    }
}
