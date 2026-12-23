package vn.cungbay247.vmb.entity;

import jakarta.persistence.*;
import lombok.*;

/**
 * 1 dòng phí chi tiết của 1 vé. 1 Ticket có N TicketFee, và cùng 1
 * {@code feeType} có thể xuất hiện nhiều dòng (VD: 2 dòng "Phí hành lý"
 * cho 2 kiện, mỗi kiện 200k).
 *
 * ── Vì sao lưu String? ─────────────────────────────────────
 * Đồng bộ với {@code Ticket.basePrice/collectionFee/issuanceFee} — money.js
 * ở FE tính tổng. BE không cộng trừ, chỉ lưu chuỗi user gõ.
 *
 * ── orderIdx ────────────────────────────────────────────────
 * Giữ thứ tự user đã thêm trên UI (add sau xuống dưới). Không dùng id vì
 * id auto-increment không tương ứng "vị trí hiển thị".
 *
 * Bảng: vmb_ticket_fee
 */
@Entity
@Table(name = "vmb_ticket_fee", indexes = {
        @Index(name = "idx_vmb_ticket_fee_ticket", columnList = "ticket_id"),
})
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class TicketFee {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "ticket_id", nullable = false)
    private Ticket ticket;

    /** Mã loại phí, xem {@link vn.cungbay247.vmb.enumtype.VmbFeeType}. */
    @Column(name = "fee_type", nullable = false, length = 40)
    private String feeType;

    @Column(name = "amount", nullable = false, length = 30)
    private String amount;

    /**
     * ── 2026-10-12: Multi-currency fees ───────────────────────
     * Đơn vị tiền của RIÊNG dòng phí này, có thể khác booking.currency.
     * Giá trị hợp lệ: "VND" | "USD".
     * NULL (data cũ) → mặc định theo booking.currency ở tầng service/mapper.
     *
     * Dùng cho case: booking USD nhưng phí chỗ ngồi mua bằng VND, không muốn
     * quy đổi lẻ ($36.03362… cho 943.000vnđ). Khi tính tổng:
     *   - Nếu fee.currency = booking.currency → cộng thẳng
     *   - Nếu fee.currency != booking.currency → cộng vào bucket riêng, hoặc
     *     quy đổi về booking.currency qua booking.exchangeRate khi so sánh
     *     với payment.
     */
    @Column(name = "currency", length = 5)
    private String currency;

    /** Ghi chú riêng cho dòng phí (VD "kiện 20kg"). Có thể trống. */
    @Column(name = "note", length = 200)
    private String note;

    /**
     * ── 2026-11-07: Số vé riêng cho dịch vụ ───────────────────
     * Mỗi dịch vụ trong 1 vé (seat/baggage/meal/…) có thể có số vé phát hành
     * RIÊNG trên hệ thống hãng — khác với số vé chính của Ticket. Giá trị
     * optional; null/blank khi dịch vụ không có số vé riêng.
     * Ví dụ: 1 vé có 2 dịch vụ bổ sung, mỗi dịch vụ có 1 số vé riêng do hãng
     * phát hành (VD 7381952902350 cho vali, 7381952902349 cho seat).
     */
    @Column(name = "ticket_number", length = 40)
    private String ticketNumber;

    /**
     * Thuế suất VAT (%) của riêng dòng dịch vụ này: 0 | 5 | 8 | 10.
     * NULL (data cũ) = mặc định 8% — dịch vụ do đơn vị VN bán luôn chịu thuế,
     * kể cả khi hành trình có chặng quốc tế (tiền vé mới theo hành trình).
     */
    @Column(name = "vat_rate")
    private Integer vatRate;

    /** 0-based. Dùng cho @OrderBy khi load list. */
    @Column(name = "order_idx", nullable = false)
    @Builder.Default
    private Integer orderIdx = 0;

    @Column(name = "created_at", nullable = false)
    private Long createdAt;
}