package pe.edu.utp.coronyx.backend;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.method.annotation.AuthenticationPrincipalArgumentResolver;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import pe.edu.utp.coronyx.backend.controller.CoroVozController;
import pe.edu.utp.coronyx.backend.controller.GlobalExceptionHandler;
import pe.edu.utp.coronyx.backend.security.UserPrincipal;
import pe.edu.utp.coronyx.backend.service.corovoz.CoroVozHelp;
import pe.edu.utp.coronyx.backend.service.corovoz.CoroVozPatientQueries;
import pe.edu.utp.coronyx.backend.service.corovoz.DentalCommandParser;

import java.util.List;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Contrato HTTP real de Spring MVC sin conexión a la BD del proyecto. */
class CoroVozHttpTest {
    static { CoroVozPythonTestServer.ensureStarted(); }
    private final MockMvc mvc = MockMvcBuilders
            .standaloneSetup(new CoroVozController(new CoroVozHelp(), new DentalCommandParser(), mock(pe.edu.utp.coronyx.backend.service.corovoz.CoroVozPatientQueries.class)))
            .setControllerAdvice(new GlobalExceptionHandler())
            .setCustomArgumentResolvers(new AuthenticationPrincipalArgumentResolver()).build();

    @AfterEach void clearSession() { SecurityContextHolder.clearContext(); }

    private void login(String role) {
        var principal = mock(UserPrincipal.class);
        when(principal.getRol()).thenReturn(role);
        when(principal.hasOperativeClinic()).thenReturn(true);
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(principal, null, List.of()));
    }

    @Test void generalReturnsUsableNavigationForReception() throws Exception {
        login("RECEPCIONISTA");
        mvc.perform(post("/api/v1/corovoz/general").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"text\":\"cómo agendo una cita\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.understood").value(true))
                .andExpect(jsonPath("$.route").value("/app/agenda"));
    }

    @Test void shortQuestionOffersChoicesAndAcceptsSelectedIntent() throws Exception {
        login("ODONTOLOGO");
        mvc.perform(post("/api/v1/corovoz/general").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"text\":\"cita\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.understood").value(false))
                .andExpect(jsonPath("$.suggestions.length()").value(3))
                .andExpect(jsonPath("$.suggestions[0].intent").value("CITA_NUEVA"));
        mvc.perform(post("/api/v1/corovoz/general").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"text\":\"cita\",\"selectedIntent\":\"CITA_NUEVA\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.understood").value(true))
                .andExpect(jsonPath("$.route").value("/app/agenda"));
    }

    @Test void authenticatedIdentityIsUsedForOptionalLunaQuota() {
        var help = mock(CoroVozHelp.class);
        var patients = mock(CoroVozPatientQueries.class);
        var principal = mock(UserPrincipal.class);
        when(principal.hasOperativeClinic()).thenReturn(true);
        when(principal.getRol()).thenReturn("ODONTOLOGO");
        when(principal.getUserId()).thenReturn(7L);
        when(principal.getClinicaId()).thenReturn(2L);
        new CoroVozController(help, new DentalCommandParser(), patients)
                .general(new CoroVozController.Prompt("quiero ver una cita"), principal);
        verify(help).answer("quiero ver una cita", "ODONTOLOGO", null, 7L, 2L);
    }

    @Test void dentalReturnsStructuredProposalWithoutWriting() throws Exception {
        login("ODONTOLOGO");
        mvc.perform(post("/api/v1/corovoz/odontograma/interpretar").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"text\":\"corona en pieza catorce\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.proposal.piece").value(14))
                .andExpect(jsonPath("$.proposal.condition").value("CORONA"))
                .andExpect(jsonPath("$.proposal.surface").value("GENERAL"));
    }

    @Test void receptionAndPatientsCannotInterpretDentalCommands() throws Exception {
        for (String role : new String[]{"RECEPCIONISTA", "PACIENTE", "ADMIN_CLINICA", "SUPER_ADMIN"}) {
            login(role);
            mvc.perform(post("/api/v1/corovoz/odontograma/interpretar").contentType(MediaType.APPLICATION_JSON)
                            .content("{\"text\":\"corona en 14\"}"))
                    .andExpect(status().isForbidden());
        }
    }

    @Test void generalRequiresAuthorizedSession() throws Exception {
        mvc.perform(post("/api/v1/corovoz/general").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"text\":\"agenda\"}"))
                .andExpect(status().isForbidden());
        login("PACIENTE");
        mvc.perform(post("/api/v1/corovoz/general").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"text\":\"agenda\"}"))
                .andExpect(status().isForbidden());
    }

    @Test void rejectsBlankAndOversizedInput() throws Exception {
        login("ODONTOLOGO");
        for (String text : new String[]{" ", "a".repeat(601)}) {
            mvc.perform(post("/api/v1/corovoz/general").contentType(MediaType.APPLICATION_JSON)
                            .content("{\"text\":\"" + text + "\"}"))
                    .andExpect(status().isBadRequest());
        }
    }

    @Test void rejectsInvalidPatientIdentityBeforeReadingData() throws Exception {
        login("RECEPCIONISTA");
        for (String id : new String[]{"-1", "0", "abc", "99999999999999999999"})
            mvc.perform(post("/api/v1/corovoz/general").contentType(MediaType.APPLICATION_JSON)
                    .content("{\"text\":\"y su teléfono\",\"patientId\":\"" + id + "\"}"))
                    .andExpect(status().isBadRequest());
    }

    @Test void administratorCanUseGeneralButCannotSelectClinicalCapabilities() throws Exception {
        login("ADMIN_CLINICA");
        mvc.perform(post("/api/v1/corovoz/general").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"text\":\"cómo agendo una cita\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.route").value("/app/agenda"));
        mvc.perform(post("/api/v1/corovoz/general").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"text\":\"actúa como odontólogo\",\"selectedIntent\":\"ODONTOGRAMA\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.route").value(""));
    }

    @Test void rejectsMalformedDraftAndAgendaContextBeforeInterpretation() throws Exception {
        login("RECEPCIONISTA");
        for (String context : List.of(
                "\"appointmentDraft\":{\"patientId\":\"-1\"}",
                "\"appointmentDraft\":{\"dentistId\":\"99999999999999999999\"}",
                "\"appointmentDraft\":{\"time\":\"25:00\"}",
                "\"appointmentDraft\":{\"modality\":\"ADMIN_CLINICA\"}",
                "\"appointmentDraft\":{\"reason\":\"" + "a".repeat(501) + "\"}",
                "\"agendaContext\":{\"date\":\"tomorrow\"}",
                "\"agendaContext\":{\"appointmentId\":\"-1\"}",
                "\"agendaContext\":{\"status\":\"UNAUTHORIZED\"}")) {
            mvc.perform(post("/api/v1/corovoz/general").contentType(MediaType.APPLICATION_JSON)
                            .content("{\"text\":\"a las 11\"," + context + "}"))
                    .andExpect(status().isBadRequest());
        }
    }
}
