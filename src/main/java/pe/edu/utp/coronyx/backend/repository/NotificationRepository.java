package pe.edu.utp.coronyx.backend.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import pe.edu.utp.coronyx.backend.model.Notification;

import java.time.OffsetDateTime;
import java.util.List;

@Repository
public interface NotificationRepository extends JpaRepository<Notification, Long> {

    List<Notification> findByDestinatarioIdOrderByFechaCreacionDesc(Long destinatarioId);

    long countByDestinatarioIdAndEstado(Long destinatarioId, String estado);

    List<Notification> findTop5ByDestinatarioIdAndClinicaIdOrderByFechaCreacionDesc(Long usuarioId, Long clinicaId);

    List<Notification> findTop5ByDestinatarioIdAndClinicaIdAndEstadoOrderByFechaCreacionDesc(
            Long usuarioId, Long clinicaId, String estado);

    long countByDestinatarioIdAndClinicaIdAndEstado(Long usuarioId, Long clinicaId, String estado);

    boolean existsByClinicaIdAndDestinatarioIdAndTipoEventoAndFechaCreacionAfter(
            Long clinicaId, Long destinatarioId, String tipoEvento, OffsetDateTime after);

    @Query("SELECT n FROM Notification n JOIN FETCH n.destinatario WHERE n.clinica.id = :clinicaId ORDER BY n.fechaCreacion DESC")
    List<Notification> findRecentByClinicaId(@Param("clinicaId") Long clinicaId, org.springframework.data.domain.Pageable pageable);
}
