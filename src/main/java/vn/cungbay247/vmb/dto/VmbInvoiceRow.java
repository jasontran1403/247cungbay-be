package vn.cungbay247.vmb.dto;

import lombok.*;

/**
 * ── 2026-11-15 (v2) ─────────────────────────────────────────────────────
 * 1 dòng ở trang "Quản lý hóa đơn" = 1 ĐƠN VỊ HÓA ĐƠN (group vé đã link, hoặc
 * các vé chưa link của 1 booking). Neo vào 1 booking:
 *
 *   kind = "GROUP"   → booking là owner của group; hóa đơn gồm vé của cả group.
 *   kind = "BOOKING" → các vé CHƯA link của booking này.
 *
 * FE không hiển thị mã booking / số vé / tên hành khách; chỉ hiển thị
 * {@link #buyerDisplay}: tên công ty (hóa đơn công ty) hoặc "Khách lẻ - <tên>".
 */
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class VmbInvoiceRow {
    private Long bookingId;      // booking neo (owner nếu GROUP)
    private Long anchorTicketId; // 2026-11-24: vé neo khi GROUP tách theo vé (null = hóa đơn gộp cả group)
    private String kind;         // GROUP | BOOKING
    private String bookingCode;  // mã booking neo (để tham chiếu nội bộ)
    private String status;       // DRAFT | ISSUED | ADJUSTED
    private String invoiceNo;    // số hóa đơn (khi đã phát hành)
    private String grandTotal;   // tổng tiền, format VN
    private String currency;     // "VND"
    private Long createdAt;      // booking.createdAt (dùng để sort + hiển thị)
    private String buyerDisplay; // "CÔNG TY ..." | "Khách lẻ - NGUYỄN VĂN A"
    private Integer ticketCount;
    private String issuedUrl;    // file đã phát hành (nếu có)
    // ── 2026-11-15: phục vụ tô màu dòng + filter ở FE ──
    private boolean paid;        // booking đã thu đủ tiền
    private Long issuedAt;       // thời điểm phát hành (để tính số ngày + badge > 5 ngày)
    private boolean company;     // true = hóa đơn công ty; false = khách lẻ
    private String companyName;  // tên công ty (null nếu khách lẻ) — cho filter
    // ── 2026-11-15: ảnh thanh toán (biên nhận đã thu) ──
    private String paymentUrl;   // URL ảnh biên nhận mới nhất (null nếu chưa thu/không có ảnh)
    private boolean pendingPushed;  // đã đẩy hóa đơn nháp lên VinVoice (có bản ghi vmb_pending_invoice)
}