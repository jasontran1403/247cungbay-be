package vn.cungbay247.vmb.dto;

import lombok.*;

import java.util.List;

/**
 * Gom mọi request/response DTO của khu VMB vào một file. Không có logic —
 * chỉ chở dữ liệu qua tầng controller ↔ FE.
 *
 * ── 2026-09-19 bổ sung ─────────────────────────────────────
 *   • {@link TicketFeeIO}          — 1 dòng phí chi tiết.
 *   • {@link BookingProofIO}       — 1 file bằng chứng.
 *   • {@link FeeTypeIO}            — 1 cặp code+label VN cho dropdown FE.
 *   • {@link InvoiceIO}#ticketIds  — thay {@code ticketId} single.
 *   • {@link TicketIO}#fees        — list phí thay {@code serviceFee}.
 *   • {@link BookingIO}#bookingProofs — list bằng chứng của booking.
 */
public final class VmbDtos {

    private VmbDtos() {}

    // ══════════════════════════════════════════════════════════════
    // BOOKING & TICKET
    // ══════════════════════════════════════════════════════════════

    @Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
    public static class SegmentIO {
        private Long id;
        private String fromCode;
        private String toCode;
        private Long departLocalMs;
        private Integer segOrder;
    }

    @Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
    public static class TicketFileIO {
        private Long id;
        private Long ticketId;
        private String originalName;
        private String contentType;
        private Long sizeBytes;
        private String url;
    }

    /**
     * 1 dòng phí trên vé. Cùng feeType có thể lặp nhiều dòng — FE nhận diện
     * qua {@code id} khi update.
     */
    @Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
    public static class TicketFeeIO {
        /** Null khi create; not null khi update. */
        private Long id;
        /** Mã trong {@link vn.cungbay247.vmb.enumtype.VmbFeeType}. */
        private String feeType;
        /** Label VN — BE bơm để FE khỏi lookup. */
        private String feeTypeLabel;
        private String amount;
        /**
         * 2026-10-12: Đơn vị tiền của dòng phí này. "VND" | "USD" | null.
         * Null = kế thừa booking.currency ở tầng hiển thị/tính tổng.
         */
        private String currency;
        private String note;
        private Integer orderIdx;
        /**
         * ── 2026-11-07: Số vé riêng của dịch vụ ──
         * Optional. Khác với {@link TicketIO#ticketNumber} (số vé chính của Ticket).
         * Dùng để lưu số vé mà hãng phát hành RIÊNG cho dịch vụ bổ sung (seat,
         * baggage, meal…) nằm trong cùng 1 vé.
         */
        private String ticketNumber;
        /**
         * ── 2026-11-27: Thuế suất VAT riêng của dòng dịch vụ ──
         * 0 | 5 | 8 | 10. Null = mặc định 8%.
         */
        private Integer vatRate;
    }

    /**
     * 1 file bằng chứng của booking. ticketId null = chung; not null = riêng khách.
     */
    @Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
    public static class BookingProofIO {
        private Long id;
        private Long ticketId;
        private String originalName;
        private String contentType;
        private Long sizeBytes;
        private String url;
        private Long createdAt;
    }

    @Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
    public static class InvoiceIO {
        private Long id;
        /**
         * Danh sách vé mà hóa đơn áp cho.
         *   Empty → chung cả booking.
         *   Non-empty → chỉ những vé này.
         */
        private List<Long> ticketIds;
        private String status;
        private String note;
        /** Số hóa đơn: nếu nhiều, phân cách dấu phẩy "142, 143, 144". */
        private String invoiceNumbers;
        private String draftUrl;
        private String draftOriginal;
        private String issuedUrl;
        private String issuedOriginal;
        private String adjustmentUrl;
        private String adjustmentOriginal;
        private String adjustmentRecordUrl;
        private String adjustmentRecordOriginal;
        /** 2026-10-12: Trạng thái + tổng đã thu CẤP HÓA ĐƠN. */
        private String paymentStatus;
        private String paidAmount;
        /** 2026-10-12: Tổng tiền hóa đơn (format VN theo booking.currency). */
        private String grandTotal;
        /**
         * ── 2026-10-16: Nguồn gốc hóa đơn khi share qua invoice group ──
         * Khi booking A, B cùng invoice_group_id và hóa đơn upload ở A, thì khi
         * fetch booking B, trong list invoices sẽ có hóa đơn đó với
         *   sourceBookingId   = A.id
         *   sourceBookingCode = A.bookingCode
         * FE dùng để hiển thị badge "ké từ booking X" và disable edit từ B.
         * Khi booking đang xem CHÍNH là owner → 2 field này vẫn trả về ID
         * owner (= chính nó) để FE phân biệt dễ bằng so sánh.
         */
        private Long sourceBookingId;
        private String sourceBookingCode;
        private Long createdAt;
        private Long updatedAt;
        private Long issuedDate;
        /**
         * ── 2026-11-12 cross-booking cấp vé ─────────────────────────────
         * Metadata gọn cho từng vé trong {@code ticketIds} để FE hiển thị
         * tên hành khách + booking chủ (vé có thể thuộc booking KHÁC nếu là
         * cross link). Mỗi phần tử: {id, passengerName, bookingId, bookingCode,
         * ticketNumber}. Để tránh phụ thuộc thêm DTO, dùng Map thường.
         */
        private List<java.util.Map<String, Object>> ticketPreviews;
    }

    @Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
    public static class TicketIO {
        private Long id;
        private String passengerName;
        private Long companyId;
        private String companyName;
        private String companyShortName;
        private String ticketNumber;
        private String basePrice;
        private String collectionFee;
        private String issuanceFee;
        /** 2026-11-07: Phí xuất vé của HNH, VND. Optional. */
        private String hnhFee;
        /** 2026-11-16: % hoa hồng user tự nhập (0 < x < 100). */
        private String commission;
        /** 2026-11-16: Số tiền hoa hồng (1 <= x < 999999999). */
        private String commissionAmount;
        /** 2026-11-17: Giá vốn (VND). Mặc định = thành tiền quy VNĐ; sửa được. */
        private String costAmount;
        private String paidStatus;
        private String note;
        private TicketFileIO ticketFace;
        /** 2026-12-02: toàn bộ mặt vé riêng của vé này; ticketFace là file đầu. */
        private List<TicketFileIO> ticketFaces;
        /** List phí chi tiết (đổi vé/hoàn/hành lý…). */
        private List<TicketFeeIO> fees;
        /** 2026-10-16: Link tới Passenger khi chọn qua dropdown. Null = nhập tay. */
        private Long passengerId;
        /** 2026-10-16: Loại giấy tờ user đã chọn ("CCCD" | "PASSPORT"). */
        private String passengerDocumentType;
        /**
         * 2026-11-20: Hành khách này được NGƯỜI DÙNG chọn làm bên mua trên hóa
         * đơn (khách lẻ). Chỉ 1 vé/booking nên đặt true. Response: BE set theo
         * Booking.invoiceBuyerTicketId. Request: FE gửi true ở vé được chọn.
         */
        private Boolean invoiceBuyer;
        /**
         * ── 2026-12-03 ─── Nhóm hóa đơn trong cùng booking. Các vé cùng số
         * nằm chung một hóa đơn; null = chưa tách. Chỉ đọc — đặt qua
         * POST /invoices/split.
         */
        private Integer invoiceSplitNo;
        /** ── 2026-11-12 Link ở cấp vé ─── chủ booking vé này ké. Null = không link. */
        private Long linkedBookingId;
        private String linkedBookingCode;   // mã chủ (FE hiển thị "Link {code}")
        /**
         * ── 2026-11-20 ─── IDs các vé của BOOKING CHỦ mà vé này dùng chung hoá đơn.
         * Rỗng/null = link TOÀN BỘ vé của chủ (backward compatible).
         * Có giá trị = link theo nhóm cụ thể (chủ sẽ tách hoá đơn theo nhóm).
         */
        private List<Long> linkedTicketIds;

        // ── 2026-12-09: Trạng thái HỦY VÉ cấp vé (per-ticket refund). ──────
        private Boolean airlineRefunded;
        private Boolean refundMoneyBack;
        private Boolean customerRefunded;
        private String  refundNote;
        private Long    refundedAt;
        /** URL biên bản hãng hoàn (nhiều file) của riêng vé này. */
        private List<String> refundRecordUrls;
        /** URL ảnh bằng chứng đã chuyển tiền cho khách của riêng vé này. */
        private List<String> refundProofUrls;
    }

    @Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
    public static class BookingIO {
        private Long id;
        private String kind;
        private String airlineCode;
        private String bookingCode;
        private String routeStr;
        private String currency;
        private String exchangeRate;
        private String note;
        /** 2026-11-07: Người giới thiệu (free text) cho booking khách lẻ. */
        private String referrerName;
        private Long saleDate;
        /** CHỈ ảnh hưởng mặt vé (TicketFile), KHÔNG ảnh hưởng BookingProof/Invoice. */
        private Boolean sharedTicketFace;
        private TicketFileIO bookingFace;
        /** 2026-12-02: toàn bộ mặt vé chung; bookingFace là file đầu. */
        private List<TicketFileIO> bookingFaces;
        private String paymentStatus;
        private String paidAmount;
        private Boolean refundedPaid;
        // ── 2026-12-08: Hãng hoàn/hủy vé (xem Booking entity) ──
        // 2026-12-09: airlineRefunded = tổng hợp "MỌI vé đã hủy" (hủy toàn bộ);
        //   partiallyRefunded = có vé bị hủy nhưng CHƯA phải toàn bộ (hủy lẻ).
        //   refundMoneyBack/customerRefunded = mọi vé-đã-hủy đều đã sang bước đó.
        private Boolean airlineRefunded;
        private Boolean partiallyRefunded;
        private Boolean refundMoneyBack;
        private Boolean customerRefunded;
        private String refundRecordUrl;
        private java.util.List<String> refundRecordUrls;
        private java.util.List<String> refundProofUrls;
        private Long refundedAt;
        private String refundNote;
        private Long createdAt;
        private Long updatedAt;
        private List<SegmentIO> segments;
        private List<TicketIO> tickets;
        private List<InvoiceIO> invoices;
        /** File bằng chứng của booking. Xem {@link BookingProofIO}. */
        private List<BookingProofIO> bookingProofs;
        /**
         * ── 2026-10-16 v2: Invoice group ───────────────────────
         * invoiceGroupId: null = đứng 1 mình. Khác null = thuộc nhóm,
         *                  giá trị = id của booking OWNER (self-pointer khi là owner).
         * isInvoiceGroupOwner: true nếu booking này là owner (= invoiceGroupId == id).
         * ownerBookingCode: khi là member (không phải owner), mã của owner.
         *                   Null khi tự là owner hoặc không trong group.
         * linkedBookings: các booking khác cùng group (loại chính nó).
         */
        private Long invoiceGroupId;
        private Boolean isInvoiceGroupOwner;
        private String ownerBookingCode;
        private List<LinkedBookingIO> linkedBookings;

        /**
         * ── 2026-11-12 Chủ: vé của booking khác đã link sang mình ────
         * Khi b là chủ: list các vé cross-booking mà member đã link sang
         * đây. Mỗi phần tử: {id, passengerName, ticketNumber, bookingId,
         * bookingCode} — để FE upload hóa đơn có thể tick vé này vào scope.
         */
        private List<java.util.Map<String, Object>> linkedForeignTickets;
    }

    @Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
    public static class LinkedBookingIO {
        private Long id;
        private String bookingCode;
    }

    @Getter @Setter @NoArgsConstructor @AllArgsConstructor
    public static class SaveBookingRequest {
        private String kind;
        private String airlineCode;
        private String bookingCode;
        private String routeStr;
        private String currency;
        private String exchangeRate;
        private String note;
        /** 2026-11-07: Người giới thiệu — optional, free text. */
        private String referrerName;
        private Long saleDate;
        private Boolean sharedTicketFace;
        private List<SegmentIO> segments;
        private List<TicketIO> tickets;
        /**
         * ── 2026-10-16: Link invoice group ──
         * linkedBookingCode: mã booking khác muốn gộp vào cùng invoice group.
         *   - Trống/null: không thay đổi group hiện tại.
         *   - Có giá trị: tìm booking có mã này. Nếu nó đã có group → booking
         *     này gia nhập cùng group. Nếu nó chưa có → tạo group mới, cả 2
         *     cùng gán.
         *
         * clearInvoiceGroup: true = bỏ hẳn khỏi group hiện tại (invoice_group_id
         *   = null). Khi group chỉ còn 1 booking sau khi rời → service cũng xóa
         *   luôn group cho booking còn lại (về trạng thái mặc định).
         */
        private String linkedBookingCode;
        private Boolean clearInvoiceGroup;

        /**
         * ── 2026-11-12 Link theo HÀNH KHÁCH (ticket) ─────────────────
         * IDs các vé trong CHÍNH booking này mà user muốn link sang chủ
         * (linkedBookingCode). Sau khi lưu: ticket.linkedBookingId = chủ.id.
         * Chủ upload hóa đơn và cho các vé link này vào ticketIds → booking
         * phụ thấy hóa đơn qua cross-booking lookup.
         *
         * Rỗng + có linkedBookingCode → link TOÀN BỘ vé của booking này
         * (shortcut khi "cả booking link qua chủ").
         */
        private List<Long> linkedTicketIds;
    }

    @Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
    public static class BookingTotals {
        private String currency;
        private String withCollection;   // Sum(basePrice + collectionFee)
        private String serviceFee;       // Sum(all TicketFee.amount) — tính lại từ list fees mới
        private String subTotal;         // Sum(basePrice + collectionFee + fees)
        private String issuanceFee;
        private String grandTotal;
        private Integer ticketCount;
    }

    /** Dropdown loại phí cho FE. */
    @Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
    public static class FeeTypeIO {
        private String code;
        private String label;
    }

    // ══════════════════════════════════════════════════════════════
    // PASSENGER & COMPANY & MEMBERSHIP & DOCUMENT
    // ══════════════════════════════════════════════════════════════

    @Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
    public static class CompanyIO {
        private Long id;
        private String name;
        private String shortName;
        private String address;
        private String taxId;
        private String phone;
        private String email;
        private Long parentId;
        private Long createdAt;
        private Long updatedAt;
        private Long passengerCount;
    }

    @Getter @Setter @NoArgsConstructor @AllArgsConstructor
    public static class SaveCompanyRequest {
        private String name;
        private String shortName;
        private String address;
        private String taxId;
        private String phone;
        private String email;
    }

    @Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
    public static class PaymentIO {
        private Long id;
        private Long bookingId;
        /** 2026-10-12: Payment giờ link tới Invoice (NOT NULL). */
        private Long invoiceId;
        private String amount;
        private String note;
        private String fileUrl;
        private String fileOriginal;
        private Long createdAt;
        private String createdBy;
    }

    /**
     * ── 2026-11-20: 1 dòng "thu tiền hàng loạt" theo TỪNG BOOKING ──────────
     * Mỗi booking trả PHẦN RIÊNG của mình (các vé của chính nó) dù dùng chung
     * 1 hóa đơn nhóm với booking khác. {@code remain} là phần còn phải thu của
     * RIÊNG booking này (đã trừ phần đã thu cho nó), không gộp vé booking khác.
     */
    @Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
    public static class BatchCollectRowIO {
        private Long bookingId;
        private String bookingCode;
        private String currency;
        private String exchangeRate;
        private Long invoiceId;          // hóa đơn sẽ ghi phiếu thu vào (có thể là HĐ nhóm ở booking chủ)
        private String invoiceNumbers;
        private String status;           // DRAFT | ISSUED | ADJUSTED
        private String remain;           // còn phải thu của RIÊNG booking này (đơn vị booking, không kèm unit)
        private Double remainVnd;        // quy đổi VND để tổng hợp
        private String passengerNames;   // tên khách của booking này trong hóa đơn
        private Boolean shared;          // hóa đơn này dùng chung nhiều booking (thuộc nhóm)
        private java.util.List<String> otherBookingCodes; // các booking khác cùng hóa đơn
    }

    @Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
    public static class MembershipCardIO {
        private Long id;
        private String passengerName;
        private String cardNumber;
        private String airlineCode;
        private Long createdAt;
        private Long updatedAt;
    }

    @Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
    public static class PassengerDocumentIO {
        private Long id;
        private Long passengerId;
        private String type;
        private String docNumber;
        private String nationality;
        private String issueDate;
        private String expiryDate;
        private String fileUrl;
        private String fileOriginal;
        private Long createdAt;
        private Long updatedAt;
    }

    @Getter @Setter @NoArgsConstructor @AllArgsConstructor
    public static class SavePassengerDocumentRequest {
        private String docNumber;
        private String nationality;
        private String issueDate;
        private String expiryDate;
    }

    @Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
    public static class PassengerIO {
        private Long id;
        private Long companyId;
        private String companyName;
        private String fullName;
        private String dob;
        private String gender;
        /** 2026-11-08: Người giới thiệu (walk-in). Free text, optional. */
        private String referrerName;
        private List<PassengerDocumentIO> documents;
        private String nearestExpiry;
        private Long createdAt;
        private Long updatedAt;
        private Integer membershipCount;
    }

    @Getter @Setter @NoArgsConstructor @AllArgsConstructor
    public static class SavePassengerRequest {
        private Long companyId;
        private String newCompanyName;
        private String fullName;
        private String dob;
        private String gender;
        /** 2026-11-08: Người giới thiệu — free text, optional. */
        private String referrerName;
    }

    // ══════════════════════════════════════════════════════════════
    // LOOKUP
    // ══════════════════════════════════════════════════════════════

    @Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
    public static class LookupIO {
        private Long id;
        private String type;
        private String keyword;
        private String details;
        private String loginUrl;
        private String loginUsername;
        private String agencyCode;
        private String passwordMasked;
        private Long createdAt;
        private Long updatedAt;
    }

    @Getter @Setter @NoArgsConstructor @AllArgsConstructor
    public static class SaveLookupRequest {
        private String type;
        private String keyword;
        private String details;
        private String loginUrl;
        private String loginUsername;
        private String agencyCode;
        private String password;
    }

    @Getter @Setter @NoArgsConstructor @AllArgsConstructor
    public static class RevealPasswordRequest {
        private String code;
    }

    @Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
    public static class RevealPasswordResponse {
        private String password;
        private String state;
        private Long   lockedUntil;
        private Integer remaining;
    }
}