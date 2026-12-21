package pe.edu.utp.coronyx.backend.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import pe.edu.utp.coronyx.backend.model.ClinicUser;

import java.util.List;
import java.util.Optional;

@Repository
public interface ClinicUserRepository extends JpaRepository<ClinicUser, Long> {
    @Query("SELECT uc FROM ClinicUser uc JOIN FETCH uc.usuario JOIN FETCH uc.rol JOIN FETCH uc.clinica WHERE uc.id = :id")
    Optional<ClinicUser> findByIdWithIdentity(@Param("id") Long id);

    @Query("SELECT uc FROM ClinicUser uc JOIN FETCH uc.usuario JOIN FETCH uc.rol WHERE uc.clinica.id = :clinicaId AND UPPER(uc.estado) = 'ACTIVO' AND UPPER(uc.rol.codigo) = UPPER(:rolCodigo)")
    List<ClinicUser> findActiveByClinicaIdAndRoleCodigo(@Param("clinicaId") Long clinicaId, @Param("rolCodigo") String rolCodigo);

    List<ClinicUser> findByUsuarioId(Long usuarioId);
    Optional<ClinicUser> findFirstByUsuarioId(Long usuarioId);
    List<ClinicUser> findByClinicaId(Long clinicaId);
    List<ClinicUser> findByClinicaIdOrderByFechaAsignacionDesc(Long clinicaId);
    Optional<ClinicUser> findByUsuarioIdAndClinicaId(Long usuarioId, Long clinicaId);
}
