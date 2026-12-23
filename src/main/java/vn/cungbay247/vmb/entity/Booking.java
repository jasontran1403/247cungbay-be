package vn.cungbay247.vmb.entity;

import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.BatchSize;

import java.util.ArrayList;
import java.util.List;

/**
 * Một Booking = một mã đặt chỗ (PNR). Chứa nhiều {@link Ticket} và nhiều
 * {@link BookingSegment}.
 *
 * ── sharedTicketFace ───────────────────────────────────────
 * Cờ điều khiển scope của MẶT VÉ (TicketFile):
 *   TRUE  → chỉ có 1 mặt vé chung cho toàn booking (case Vietjet, VNA nội địa).
 *   FALSE → mỗi hành khách trong booking có mặt vé riêng.
 *
 * ⚠ Cờ này CHỈ ảnh hưởng {@link TicketFile}. KHÔNG ảnh hưởng {@link BookingProof}
 * (bằng chứng booking) và KHÔNG ảnh hưởng {@link Invoice} (hóa đơn).
 * BookingProof + Invoice tự chọn scope linh hoạt qua field {@code ticket} nullable.
 *
 * ── @BatchSize ─────────────────────────────────────────────
 * Đọc size() collection lazy trong service để trigger 1 IN query gộp thay vì
 * N+1.
 */
@Entity
@Table(name = "vmb_booking", indexes = {
        @Index(name = "idx_vmb_booking_code",  columnList = "booking_code"),
        @Index(name = "idx_vmb_booking_created", columnList = "created_at"),
        @Index(name = "idx_vmb_booking_sale",   columnList = "sale_date"),
        @Index(name = "idx_vmb_booking_invgrp", columnList = "invoice_group_id"),
})
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class Booking {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "kind", nullable = false, length = 20)
    private String kind;

    @Column(name = "airline_code", length = 5)
    private String airlineCode;

    @Column(name = "booking_code", length = 30)
    private String bookingCode;

    @Column(name = "route_str", length = 200)
    private String routeStr;

    @Column(name = "currency", nullable = false, length = 5)
    private String currency;

    @Column(name = "exchange_rate", length = 20)
    private String exchangeRate;

    @Column(name = "note", columnDefinition = "TEXT")
    private String note;

    /**
     * ── 2026-11-07: Người giới thiệu (walk-in referrer) ──
     * Free-text, mô tả nguồn khách lẻ. Có thể là tên công ty, tên nhân viên
     * của công ty, kèm liên hệ... Ví dụ "Tiểu Hà (Zalo) thuộc Create Medic".
     * Nullable, chỉ hiển thị với booking khách lẻ ở FE.
     */
    @Column(name = "referrer_name", length = 255)
    private String referrerName;

    @Column(name = "sale_date")
    private Long saleDate;

    /**
     * ── 2026-10-16: Liên kết hóa đơn giữa nhiều booking ──────
     * Nhóm booking cùng share hóa đơn (merge draft invoices cross-booking).
     * NULL = booking đứng một mình (default).
     * != NULL = thuộc nhóm có cùng id — service sẽ gộp invoices của tất cả
     *            booking cùng group khi trả về BookingIO.
     *
     * File hóa đơn vẫn thuộc 1 Invoice ở 1 Booking cụ thể (owner); các booking
     * khác trong group chỉ "hiển thị ké". Bỏ group → booking về trạng thái
     * mặc định, không còn thấy invoice của người khác.
     */
    @Column(name = "invoice_group_id")
    private Long invoiceGroupId;

    /**
     * 2026-11-20: Hành khách (vé) do NGƯỜI DÙNG chọn để đưa thông tin lên hóa
     * đơn (khách lẻ). Null = người dùng chưa chọn → BE tự suy ra (ưu tiên người
     * có CCCD/Hộ chiếu). Trỏ tới {@link Ticket#id} của booking này.
     */
    @Column(name = "invoice_buyer_ticket_id")
    private Long invoiceBuyerTicketId;

    /**
     * Chỉ ảnh hưởng {@link TicketFile}. Xem javadoc lớp.
     */
    @Column(name = "shared_ticket_face", nullable = false)
    @Builder.Default
    private Boolean sharedTicketFace = Boolean.FALSE;

    @Column(name = "payment_status", nullable = false, length = 20)
    @Builder.Default
    private String paymentStatus = "UNPAID";

    @Column(name = "paid_amount", length = 30)
    private String paidAmount;

    @Column(name = "refunded_paid", nullable = false)
    @Builder.Default
    private Boolean refundedPaid = Boolean.FALSE;

    /**
     * ── 2026-12-08: Hãng hoàn/hủy vé (delay…) ─────────────────────────────
     * KHÁC với kind=REFUND (booking hoàn vé của khách). Đây là cờ đánh dấu
     * booking GỐC được hãng cho hoàn/hủy:
     *   airlineRefunded  = đã đánh dấu hoàn (loại khỏi công nợ/doanh thu/quỹ).
     *   refundMoneyBack  = hãng đã hoàn tiền về chưa (VJ: cộng lại ký quỹ khi true).
     *                      Thường trễ 30–45 ngày nên tách riêng.
     *   refundRecordFile = biên bản (storedName) — bắt buộc khi đã có HĐ phát hành.
     */
    @Column(name = "airline_refunded", nullable = false)
    @Builder.Default
    private Boolean airlineRefunded = Boolean.FALSE;

    @Column(name = "refund_money_back", nullable = false)
    @Builder.Default
    private Boolean refundMoneyBack = Boolean.FALSE;

    /** 2026-12-09: "Đã hoàn khách" — CỜ thuần, không tác động sổ sách
     *  (chỉ ghi nhận kế toán đã chuyển trả tiền cho khách). */
    @Column(name = "customer_refunded", nullable = false)
    @Builder.Default
    private Boolean customerRefunded = Boolean.FALSE;

    /** 2026-12-09: Ảnh bằng chứng đã hoàn tiền cho khách — nhiều file, lưu
     *  storedName ngăn cách bởi dấu phẩy. Ai cũng xem được, khỏi hỏi lẫn nhau. */
    @Column(name = "refund_proof_files", columnDefinition = "TEXT")
    private String refundProofFiles;

    @Column(name = "refund_record_file", length = 100)
    private String refundRecordFile;

    /** 2026-12-09: Biên bản hãng hoàn — NHIỀU file (bắt buộc ở bước "Hãng đã
     *  hoàn"), lưu storedName ngăn cách bởi dấu phẩy. Thao tác 1 chiều: đã lưu
     *  thì không sửa/thêm được nữa. (refundRecordFile cũ giữ cho dữ liệu legacy.) */
    @Column(name = "refund_record_files", columnDefinition = "TEXT")
    private String refundRecordFiles;

    @Column(name = "refunded_at")
    private Long refundedAt;

    @Column(name = "refund_note", length = 500)
    private String refundNote;

    @Column(name = "created_at", nullable = false)
    private Long createdAt;

    @Column(name = "updated_at", nullable = false)
    private Long updatedAt;

    @OneToMany(mappedBy = "booking", cascade = CascadeType.ALL, orphanRemoval = true, fetch = FetchType.LAZY)
    @OrderBy("segOrder ASC")
    @BatchSize(size = 50)
    @Builder.Default
    private List<BookingSegment> segments = new ArrayList<>();

    @OneToMany(mappedBy = "booking", cascade = CascadeType.ALL, orphanRemoval = true, fetch = FetchType.LAZY)
    @OrderBy("id ASC")
    @BatchSize(size = 50)
    @Builder.Default
    private List<Ticket> tickets = new ArrayList<>();

    @OneToMany(mappedBy = "booking", cascade = CascadeType.ALL, orphanRemoval = true, fetch = FetchType.LAZY)
    @OrderBy("id ASC")
    @BatchSize(size = 50)
    @Builder.Default
    private List<TicketFile> ticketFiles = new ArrayList<>();

    @OneToMany(mappedBy = "booking", cascade = CascadeType.ALL, orphanRemoval = true, fetch = FetchType.LAZY)
    @OrderBy("id ASC")
    @BatchSize(size = 50)
    @Builder.Default
    private List<Invoice> invoices = new ArrayList<>();

    /**
     * Bằng chứng của booking — nhiều file, mixed scope (chung/riêng khách).
     * Xem {@link BookingProof}.
     */
    @OneToMany(mappedBy = "booking", cascade = CascadeType.ALL, orphanRemoval = true, fetch = FetchType.LAZY)
    @OrderBy("id ASC")
    @BatchSize(size = 50)
    @Builder.Default
    private List<BookingProof> bookingProofs = new ArrayList<>();

    public void addSegment(BookingSegment s) { s.setBooking(this); segments.add(s); }
    public void addTicket(Ticket t)          { t.setBooking(this); tickets.add(t); }

    public boolean isSharedFace() {
        return Boolean.TRUE.equals(sharedTicketFace);
    }
}