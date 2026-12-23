package pe.edu.utp.coronyx.backend.model;

import jakarta.persistence.*;
import java.time.OffsetDateTime;

@Entity
@Table(name = "proveedor")
public class Supplier {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    public Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "clinica_id", nullable = false)
    public Clinic clinica;

    @Column(name = "ruc", nullable = false, length = 20)
    public String ruc;

    @Column(name = "razon_social", nullable = false, length = 200)
    public String razonSocial;

    @Column(name = "agente_retenedor", nullable = false)
    public boolean agenteRetenedor;

    @Column(name = "direccion", length = 255)
    public String direccion;

    @Column(name = "telefono", length = 80)
    public String telefono;

    @Column(name = "contacto", length = 150)
    public String contacto;

    @Column(name = "correo", length = 150)
    public String correo;

    @Column(name = "lugar_entrega", length = 200)
    public String lugarEntrega;

    @Column(name = "plazo_entrega", length = 120)
    public String plazoEntrega;

    @Column(name = "forma_pago", length = 120)
    public String formaPago;

    @Column(name = "departamento", length = 80)
    public String departamento;

    @Column(name = "rubro", length = 120)
    public String rubro;

    @Column(name = "activo", nullable = false)
    public boolean activo = true;

    @Column(name = "fecha_creacion", nullable = false)
    public OffsetDateTime fechaCreacion;

    @Column(name = "fecha_actualizacion", nullable = false)
    public OffsetDateTime fechaActualizacion;
}
