package pe.edu.utp.coronyx.backend.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import pe.edu.utp.coronyx.backend.model.Appointment;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;

@Repository
public interface AppointmentRepository extends JpaRepository<Appointment, Long> {

    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @Query("select a from Appointment a where a.id = :id and a.clinica.id = :clinicaId")
    Optional<Appointment> findLockedByIdAndClinicaId(@Param("id") Long id, @Param("clinicaId") Long clinicaId);

    @Query("SELECT a FROM Appointment a JOIN FETCH a.clinica JOIN FETCH a.paciente JOIN FETCH a.odontologo o JOIN FETCH o.usuario LEFT JOIN FETCH a.creadoPor cp LEFT JOIN FETCH cp.usuario WHERE a.clinica.id = :clinicaId AND a.inicioEn BETWEEN :desde AND :hasta ORDER BY a.inicioEn ASC")
    List<Appointment> findByClinicaIdAndInicioEnBetweenOrderByInicioEnAsc(
            @Param("clinicaId") Long clinicaId, @Param("desde") OffsetDateTime desde, @Param("hasta") OffsetDateTime hasta);

    @Query("SELECT a FROM Appointment a JOIN FETCH a.clinica JOIN FETCH a.paciente JOIN FETCH a.odontologo o JOIN FETCH o.usuario LEFT JOIN FETCH a.creadoPor cp LEFT JOIN FETCH cp.usuario WHERE a.odontologo.id = :odontologoId AND a.inicioEn BETWEEN :desde AND :hasta ORDER BY a.inicioEn ASC")
    List<Appointment> findByOdontologoIdAndInicioEnBetweenOrderByInicioEnAsc(
            @Param("odontologoId") Long odontologoId, @Param("desde") OffsetDateTime desde, @Param("hasta") OffsetDateTime hasta);

    @Query("SELECT a FROM Appointment a JOIN FETCH a.clinica JOIN FETCH a.paciente JOIN FETCH a.odontologo o JOIN FETCH o.usuario LEFT JOIN FETCH a.creadoPor cp LEFT JOIN FETCH cp.usuario WHERE a.paciente.id = :pacienteId ORDER BY a.inicioEn DESC")
    List<Appointment> findByPacienteIdOrderByInicioEnDesc(@Param("pacienteId") Long pacienteId);

    Optional<Appointment> findByIdAndClinicaId(Long id, Long clinicaId);

    @Query("SELECT a FROM Appointment a JOIN FETCH a.clinica JOIN FETCH a.paciente JOIN FETCH a.odontologo o JOIN FETCH o.usuario LEFT JOIN FETCH a.creadoPor cp LEFT JOIN FETCH cp.usuario WHERE a.paciente.id = :pacienteId AND a.clinica.id = :clinicaId ORDER BY a.inicioEn DESC")
    List<Appointment> findByPacienteIdAndClinicaIdOrderByInicioEnDesc(@Param("pacienteId") Long pacienteId, @Param("clinicaId") Long clinicaId);

    @Query("SELECT a FROM Appointment a JOIN FETCH a.clinica JOIN FETCH a.paciente JOIN FETCH a.odontologo o JOIN FETCH o.usuario LEFT JOIN FETCH a.creadoPor cp LEFT JOIN FETCH cp.usuario WHERE a.odontologo.id = :odontologoId AND a.clinica.id = :clinicaId AND a.inicioEn BETWEEN :desde AND :hasta ORDER BY a.inicioEn ASC")
    List<Appointment> findByOdontologoIdAndClinicaIdAndInicioEnBetweenOrderByInicioEnAsc(
            @Param("odontologoId") Long odontologoId, @Param("clinicaId") Long clinicaId, @Param("desde") OffsetDateTime desde, @Param("hasta") OffsetDateTime hasta);

    @Query("SELECT a FROM Appointment a JOIN FETCH a.paciente JOIN FETCH a.odontologo o JOIN FETCH o.usuario WHERE a.clinica.id = :clinicaId ORDER BY a.inicioEn DESC")
    List<Appointment> findAllWithDetailsByClinicaId(@Param("clinicaId") Long clinicaId);

    /**
     * Valida si el odontólogo ya tiene una cita activa que se solape con el horario deseado.
     * Regla: Una cita se solapa si (inicioEn < nuevoFin) Y (finEn > nuevoInicio).
     * La cita reprogramada ocupa su nuevo intervalo. Solo la cancelación libera la reserva.
     */
    @Query("SELECT COUNT(a) > 0 FROM Appointment a " +
           "WHERE a.odontologo.id = :odontologoId " +
           "AND a.estado <> 'CANCELADA' " +
           "AND (:excludeId IS NULL OR a.id != :excludeId) " +
           "AND (a.inicioEn < :finEn AND a.finEn > :inicioEn)")
    boolean existsOverlapping(
            @Param("odontologoId") Long odontologoId,
            @Param("inicioEn") OffsetDateTime inicioEn,
            @Param("finEn") OffsetDateTime finEn,
            @Param("excludeId") Long excludeId);

    /**
     * Valida si el consultorio/sillón ya está ocupado en ese rango de horario por otra cita activa.
     */
    @Query("SELECT COUNT(a) > 0 FROM Appointment a " +
           "WHERE a.clinica.id = :clinicaId " +
           "AND LOWER(a.consultorio) = LOWER(:consultorio) " +
           "AND a.estado <> 'CANCELADA' " +
           "AND (:excludeId IS NULL OR a.id != :excludeId) " +
           "AND (a.inicioEn < :finEn AND a.finEn > :inicioEn)")
    boolean existsConsultorioOverlapping(
            @Param("clinicaId") Long clinicaId,
            @Param("consultorio") String consultorio,
            @Param("inicioEn") OffsetDateTime inicioEn,
            @Param("finEn") OffsetDateTime finEn,
            @Param("excludeId") Long excludeId);

    /**
     * Valida si el paciente ya tiene otra cita en el mismo rango de horario.
     */
    @Query("SELECT COUNT(a) > 0 FROM Appointment a " +
           "WHERE a.paciente.id = :pacienteId " +
           "AND a.estado <> 'CANCELADA' " +
           "AND (:excludeId IS NULL OR a.id != :excludeId) " +
           "AND (a.inicioEn < :finEn AND a.finEn > :inicioEn)")
    boolean existsPacienteOverlapping(
            @Param("pacienteId") Long pacienteId,
            @Param("inicioEn") OffsetDateTime inicioEn,
            @Param("finEn") OffsetDateTime finEn,
            @Param("excludeId") Long excludeId);
}
