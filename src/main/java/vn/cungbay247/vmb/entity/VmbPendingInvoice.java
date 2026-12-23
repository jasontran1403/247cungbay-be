package vn.cungbay247.vmb.entity;

import jakarta.persistence.*;
import lombok.*;

@Entity
@Table(
        name = "vmb_pending_invoice",
        uniqueConstraints = @UniqueConstraint(
                name = "uq_vmb_pending_booking_kind_anchor",
                columnNames = {"booking_id", "kind", "anchor_ticket_id"}
        ),
        indexes = {
                @Index(name = "idx_vmb_pending_tx", columnList = "transaction_uuid"),
                @Index(name = "idx_vmb_pending_booking", columnList = "booking_id"),
        }
)
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class VmbPendingInvoice {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "booking_id", nullable = false)
    private Long bookingId;

    @Column(name = "kind", nullable = false, length = 20)
    private String kind;

    @Column(name = "anchor_ticket_id")
    private Long anchorTicketId;

    @Column(name = "transaction_uuid", nullable = false, length = 64)
    private String transactionUuid;

    @Column(name = "reservation_code", length = 64)
    private String reservationCode;

    @Column(name = "template_code", length = 50)
    private String templateCode;

    @Column(name = "invoice_series", length = 50)
    private String invoiceSeries;

    @Column(name = "status", nullable = false, length = 20)
    @Builder.Default
    private String status = "PENDING";

    @Column(name = "invoice_no", length = 100)
    private String invoiceNo;

    @Column(name = "issued_date")
    private Long issuedDate;

    @Column(name = "issued_invoice_id")
    private Long issuedInvoiceId;

    @Column(name = "created_at", nullable = false)
    private Long createdAt;

    @Column(name = "updated_at", nullable = false)
    private Long updatedAt;
}