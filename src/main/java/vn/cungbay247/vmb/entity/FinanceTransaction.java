package vn.cungbay247.vmb.entity;

import jakarta.persistence.*;
import lombok.*;

/**
 * Giao dịch tài chính — 1 dòng lịch sử thu/chi gắn với 1 tài khoản.
 *
 * kind:
 *   INIT      — khởi tạo số dư đầu kỳ (user nhập)
 *   INCOME    — thu tiền (vd. thanh toán vé vào CASH/HD/VCB)
 *   EXPENSE   — chi tiền (vd. chuyển khoản, nạp ký quỹ, trả công nợ)
 *   TICKET    — phát sinh khi xuất vé (VJ: trừ ký quỹ, non-VJ: tăng công nợ)
 *
 * Bảng: vmb_finance_transaction
 */
@Entity
@Table(name = "vmb_finance_transaction", indexes = {
        @Index(name = "idx_vmb_fin_tx_account", columnList = "account_id"),
        @Index(name = "idx_vmb_fin_tx_created", columnList = "created_at"),
        @Index(name = "idx_vmb_fin_tx_booking", columnList = "booking_id"),
        @Index(name = "idx_vmb_fin_tx_ticket",  columnList = "ticket_id")
})
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class FinanceTransaction {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "account_id", nullable = false)
    private Long accountId;

    /** INIT | INCOME | EXPENSE | TICKET */
    @Column(name = "kind", nullable = false, length = 20)
    private String kind;

    /** Số tiền (String, VND, không thập phân). Luôn dương; chiều thu/chi suy ra từ kind. */
    @Column(name = "amount", nullable = false, length = 30)
    private String amount;

    /** Người thụ hưởng (chỉ với EXPENSE). */
    @Column(name = "beneficiary", length = 200)
    private String beneficiary;

    /** Ghi chú. */
    @Column(name = "note", length = 500)
    private String note;

    /** Booking liên quan (nullable). */
    @Column(name = "booking_id")
    private Long bookingId;

    /** Ticket liên quan (nullable). */
    @Column(name = "ticket_id")
    private Long ticketId;

    /**
     * ── 2026-11-17: Phiếu thu (BookingPayment) liên quan ───────
     * Gắn khi thu tiền (kind=INCOME) để lúc XOÁ phiếu thu biết trừ lại đúng số
     * đã cộng, và ghi 1 giao dịch REFUND (hoàn trả) đối ứng.
     */
    @Column(name = "payment_id")
    private Long paymentId;

    /**
     * ── Metadata cho phiếu chi vào tài khoản ảo ───────────────
     * Khi user chi từ CASH/HD/VCB sang HNH_DEBT (trả bớt công nợ) hoặc VJ_DEPOSIT
     * (nạp ký quỹ), BE sẽ tạo 2 giao dịch đối ứng:
     *   • 1 EXPENSE ở tài khoản nguồn (CASH/HD/VCB)
     *   • 1 EXPENSE ở tài khoản ảo (HNH_DEBT: giảm công nợ / VJ_DEPOSIT: tăng ký quỹ)
     * counterAccountId trỏ sang nhau để FE có thể truy vết cặp giao dịch.
     */
    @Column(name = "counter_account_id")
    private Long counterAccountId;

    @Column(name = "counter_tx_id")
    private Long counterTxId;

    @Column(name = "created_at", nullable = false)
    private Long createdAt;

    @Column(name = "created_by", length = 60)
    private String createdBy;
}
