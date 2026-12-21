package pe.edu.utp.coronyx.backend.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import jakarta.persistence.LockModeType;
import org.springframework.stereotype.Repository;
import pe.edu.utp.coronyx.backend.model.Patient;

import java.util.List;
import java.util.Optional;
import java.time.OffsetDateTime;

@Repository
public interface PatientRepository extends JpaRepository<Patient, Long> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from Patient p where p.id = :id")
    Optional<Patient> findLockedById(@Param("id") Long id);
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from Patient p where p.clinica.id = :clinicId and p.id = (select v.paciente.id from VersionOdontograma v where v.id = :versionId)")
    Optional<Patient> lockByOdontogramVersion(@Param("versionId") Long versionId, @Param("clinicId") Long clinicId);
    List<Patient> findAllByOrderByFechaCreacionDesc();
    @Query("SELECT p FROM Patient p JOIN FETCH p.clinica LEFT JOIN FETCH p.usuario WHERE p.clinica.id = :clinicaId ORDER BY p.fechaCreacion DESC")
    List<Patient> findByClinicaIdOrderByFechaCreacionDesc(@Param("clinicaId") Long clinicaId);
    Optional<Patient> findByIdAndClinicaId(Long id, Long clinicaId);
    Optional<Patient> findFirstByUsuarioId(Long usuarioId);
    List<Patient> findByUsuarioId(Long usuarioId);
    long countByClinicaId(Long clinicaId);
    long countByClinicaIdAndFechaCreacionGreaterThanEqualAndFechaCreacionLessThan(Long clinicaId, OffsetDateTime start, OffsetDateTime end);
}
