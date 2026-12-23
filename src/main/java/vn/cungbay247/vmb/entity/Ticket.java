package vn.cungbay247.vmb.entity;

import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.BatchSize;

import java.util.ArrayList;
import java.util.List;

/**
 * Một Vé cho MỘT hành khách trong một Booking. Cùng booking có thể có nhiều
 * ticket (đoàn 5 người → 5 ticket, chung mã đặt chỗ).
 *
 * ── Giá tiền ────────────────────────────────────────────────────────
 * Lưu dạng String chứ không BigDecimal:
 *   - Người dùng nhập USD có 2 số lẻ, VND thì nguyên. Kiểu String giữ đúng
 *     dạng người dùng gõ, tránh 24500.00 bị thành 24500.
 *   - Các phép cộng (thành tiền, giá bán, quy đổi VND) tính ở FE bằng thư
 *     viện money.js để hiển thị đúng — BE không cộng trừ, chỉ lưu.
 *
 * Các cột giá:
 *   basePrice       = giá bán chưa tính phí thu hộ (dùng làm hóa đơn)
 *   collectionFee   = phí thu hộ
 *   issuanceFee     = phí xuất vé
 *   fees            = danh sách phí phát sinh (đổi vé/hoàn vé/hành lý/ăn uống…).
 *                     Có thể có 0..N dòng, cùng feeType lặp cũng OK.
 *                     Xem {@link TicketFee}.
 *
 * ── 2026-11-16: Thêm commission + commissionAmount ──────────────────
 * Hoa hồng mà user nhập thủ công khi xuất vé:
 *   commission       = % hoa hồng (0 < x < 100) — user chỉ nhập SỐ, không nhập %
 *   commissionAmount = số tiền hoa hồng (>= 1 và < 999999999)
 * Hai trường độc lập; FE chịu trách nhiệm validate range.
 *
 * ── Trạng thái ─────────────────────────────────────────────────────
 * paidStatus:   PENDING | PAID
 *
 * Bảng: vmb_ticket
 */
@Entity
@Table(name = "vmb_ticket", indexes = {
        @Index(name = "idx_vmb_ticket_booking", columnList = "booking_id"),
        @Index(name = "idx_vmb_ticket_number",  columnList = "ticket_number")
})
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class Ticket {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "booking_id", nullable = false)
    private Booking booking;

    @Column(name = "passenger_name", length = 200)
    private String passengerName;

    @Column(name = "company_id")
    private Long companyId;

    @Column(name = "passenger_id")
    private Long passengerId;

    @Column(name = "linked_booking_id")
    private Long linkedBookingId;

    /**
     * 2026-11-20: Nếu vé này link sang CHỦ (linkedBookingId != null), CSV IDs
     * của các vé TRONG BOOKING CHỦ mà vé này dùng chung hoá đơn.
     *   - null / blank → link TOÀN BỘ vé của booking chủ (hành vi cũ).
     *   - "123,456"    → chỉ dùng chung với vé 123 và 456 của chủ (hoá đơn tách).
     */
    @Column(name = "linked_ticket_ids", length = 500)
    private String linkedTicketIds;

    /**
     * Nhóm hóa đơn trong CÙNG một đơn vị hóa đơn. Các vé cùng số nằm chung
     * một hóa đơn; null = chưa tách, gộp với mọi vé null khác.
     * Một booking 5 vé muốn ra 4 hóa đơn thì đặt 1, 2, 3, 4, 4.
     */
    @Column(name = "invoice_split_no")
    private Integer invoiceSplitNo;

    @Column(name = "passenger_document_type", length = 20)
    private String passengerDocumentType;

    @Column(name = "ticket_number", length = 40)
    private String ticketNumber;

    // ── Giá (String để giữ nguyên format người dùng nhập) ──────

    @Column(name = "base_price",      length = 30) private String basePrice;
    @Column(name = "collection_fee",  length = 30) private String collectionFee;
    @Column(name = "issuance_fee",    length = 30) private String issuanceFee;

    @Column(name = "hnh_fee",         length = 30) private String hnhFee;

    /**
     * ── 2026-11-16: Commission ────────────────────────────────────────
     * commission       = % hoa hồng user tự nhập (lưu String để không mất
     *                    định dạng, ví dụ "12.5"). Range hợp lệ: 0 < x < 100.
     * commissionAmount = số tiền hoa hồng tương ứng. Range: 1 <= x < 999999999.
     * Validation thực sự nằm ở FE; BE chỉ lưu nguyên text.
     */
    @Column(name = "commission",        length = 20) private String commission;
    @Column(name = "commission_amount", length = 30) private String commissionAmount;

    /**
     * ── 2026-11-17: Giá vốn (VND) ─────────────────────────────────────
     * Mặc định = thành tiền của vé (basePrice + collectionFee + issuanceFee),
     * quy đổi sang VND theo tỷ giá booking nếu là ngoại tệ. User sửa được —
     * khi đó lưu đúng số user nhập. Dùng cho báo cáo tài chính sau này.
     */
    @Column(name = "cost_amount", length = 30) private String costAmount;

    /** PENDING | PAID */
    @Column(name = "paid_status", nullable = false, length = 20)
    @Builder.Default
    private String paidStatus = "PENDING";

    @Column(name = "note", columnDefinition = "TEXT")
    private String note;

    @Column(name = "created_at", nullable = false)
    private Long createdAt;

    @Column(name = "updated_at", nullable = false)
    private Long updatedAt;

    /**
     * ── 2026-12-09: HỦY VÉ CẤP VÉ ─────────────────────────────────────
     * Cho phép hủy lẻ TỪNG vé trong booking (vé khác vẫn bay). Trạng thái hủy
     * giờ là NGUỒN SỰ THẬT ở cấp vé; cờ ở Booking chỉ còn là tổng hợp (hủy toàn
     * bộ = mọi vé hủy / hủy một phần = vài vé). Luồng 1 chiều giống booking cũ:
     *   airlineRefunded  → đã đánh dấu hủy vé.
     *   refundMoneyBack  → hãng đã hoàn (kèm biên bản refundRecordFiles).
     *   customerRefunded → đã hoàn tiền khách (kèm bằng chứng refundProofFiles).
     * Biên bản / bằng chứng lưu CSV storedName (nhiều file).
     */
    @Column(name = "airline_refunded")  private Boolean airlineRefunded;
    @Column(name = "refund_money_back") private Boolean refundMoneyBack;
    @Column(name = "customer_refunded") private Boolean customerRefunded;
    @Column(name = "refund_record_files", columnDefinition = "TEXT") private String refundRecordFiles;
    @Column(name = "refund_proof_files",  columnDefinition = "TEXT") private String refundProofFiles;
    @Column(name = "refund_note", length = 500) private String refundNote;
    @Column(name = "refunded_at") private Long refundedAt;

    // ── Quan hệ con ───────────────────────────────────────────────

    @OneToMany(mappedBy = "ticket", cascade = CascadeType.ALL, orphanRemoval = true, fetch = FetchType.LAZY)
    @OrderBy("id ASC")
    @Builder.Default
    private List<TicketFile> files = new ArrayList<>();

    @OneToMany(mappedBy = "ticket", cascade = CascadeType.ALL, orphanRemoval = true, fetch = FetchType.LAZY)
    @OrderBy("orderIdx ASC, id ASC")
    @BatchSize(size = 50)
    @Builder.Default
    private List<TicketFee> fees = new ArrayList<>();

    public void addFee(TicketFee f) { f.setTicket(this); fees.add(f); }
}