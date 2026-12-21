package pe.edu.utp.coronyx.backend.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import pe.edu.utp.coronyx.backend.model.Attachment;

import java.util.List;
import java.util.Optional;

@Repository
public interface AttachmentRepository extends JpaRepository<Attachment, Long> {

    @Query("SELECT a FROM Attachment a JOIN FETCH a.clinica JOIN FETCH a.paciente LEFT JOIN FETCH a.subidoPorUsuario LEFT JOIN FETCH a.cita WHERE a.clinica.id = :clinicaId AND a.paciente.id = :pacienteId ORDER BY a.fechaCreacion DESC")
    List<Attachment> findByClinicaIdAndPacienteIdOrderByFechaCreacionDesc(@Param("clinicaId") Long clinicaId, @Param("pacienteId") Long pacienteId);

    @Query("SELECT a FROM Attachment a JOIN FETCH a.clinica JOIN FETCH a.paciente LEFT JOIN FETCH a.subidoPorUsuario LEFT JOIN FETCH a.cita WHERE a.clinica.id = :clinicaId AND a.paciente.id = :pacienteId AND a.esVisiblePaciente = true ORDER BY a.fechaCreacion DESC")
    List<Attachment> findByClinicaIdAndPacienteIdAndEsVisiblePacienteTrueOrderByFechaCreacionDesc(@Param("clinicaId") Long clinicaId, @Param("pacienteId") Long pacienteId);

    @Query("SELECT a FROM Attachment a JOIN FETCH a.clinica JOIN FETCH a.paciente LEFT JOIN FETCH a.subidoPorUsuario LEFT JOIN FETCH a.cita WHERE a.clinica.id = :clinicaId AND a.paciente.id = :pacienteId AND a.ambito = :ambito ORDER BY a.fechaCreacion DESC")
    List<Attachment> findByClinicaIdAndPacienteIdAndAmbitoOrderByFechaCreacionDesc(@Param("clinicaId") Long clinicaId, @Param("pacienteId") Long pacienteId, @Param("ambito") String ambito);

    Optional<Attachment> findByIdAndClinicaId(Long id, Long clinicaId);

    boolean existsByClaveAlmacenamiento(String claveAlmacenamiento);

    Optional<Attachment> findByClaveAlmacenamiento(String claveAlmacenamiento);
}
