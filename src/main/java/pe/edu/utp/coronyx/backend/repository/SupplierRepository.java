package pe.edu.utp.coronyx.backend.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import pe.edu.utp.coronyx.backend.model.Supplier;

import java.util.List;
import java.util.Optional;

public interface SupplierRepository extends JpaRepository<Supplier, Long> {
    List<Supplier> findByClinicaIdOrderByRazonSocialAsc(Long clinicaId);
    Optional<Supplier> findByClinicaIdAndRuc(Long clinicaId, String ruc);
}
