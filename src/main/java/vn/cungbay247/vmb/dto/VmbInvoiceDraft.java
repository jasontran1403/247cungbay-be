package vn.cungbay247.vmb.dto;

import lombok.*;

import java.util.List;

/**
 * ── 2026-11-15 ──────────────────────────────────────────────────────────
 * Bản thể hiện hóa đơn NHÁP suy ra từ 1 {@code Invoice} (các vé của nó), để
 * FE render giống bản thể hiện hóa đơn VAT của VinVoice.
 *
 * Mọi số tiền đã quy về VND (long, đơn vị đồng). Mỗi dòng:
 *   amount = thành tiền TRƯỚC thuế (pre-tax)
 *   vatAmount = tiền thuế
 *   total  = tổng cộng (gross = amount + vatAmount)
 *
 * Quy tắc thuế: hành trình có chặng quốc tế → 0%; chỉ quốc nội → 8%;
 * khoản thu hộ nhà chức trách → không chịu thuế (KCT).
 */
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class VmbInvoiceDraft {

    private Long invoiceId;
    private String status;        // DRAFT | ISSUED | ADJUSTED
    private String serial;        // Ký hiệu, VD "1C26MCB"
    private String invoiceNo;     // Số hóa đơn (null/blank khi còn nháp)
    private String dateText;      // "Ngày 15 tháng 11 năm 2026"
    private String paymentMethod; // VD "TM/CK"
    private String currencyCode;  // "VND"

    private Party seller;
    private Party buyer;

    private List<Item> items;

    private long amountBeforeTax; // tổng thành tiền trước thuế
    private long vatTotal;        // tổng tiền thuế
    private long grandTotal;      // tổng cộng
    private int ticketCount;      // số vé thực tế trong đơn vị hóa đơn
    private String amountInWords; // "Bảy mươi bốn triệu ... đồng"

    @Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
    public static class Party {
        /** true = bên mua là CÔNG TY (có đơn vị + MST); false = khách lẻ. */
        private boolean company;
        /** Họ tên người mua hàng — khách lẻ (công ty bỏ trống). */
        private String personName;
        /** Tên đơn vị (công ty). Khách lẻ bỏ trống. */
        private String name;
        private String address;
        private String taxId;        // MST công ty; khách lẻ bỏ trống
        private String phone;
        private String email;
        /** Khách lẻ: loại + số giấy tờ ("CCCD" | "Hộ chiếu"). */
        private String documentType;
        private String documentNumber;
        private String bankAccount;  // dùng cho bên bán
        private String bankName;
    }

    @Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
    public static class Item {
        private int no;
        private String name;        // hành trình + số vé/mã booking (+ dịch vụ)
        private String unit;        // "Vé"
        private long qty;
        private long unitPrice;     // đơn giá trước thuế
        private long amount;        // thành tiền trước thuế
        private String vatRateText; // "0%" | "8%" | "KCT"
        private long vatAmount;
        private long total;         // tổng cộng (gross)
    }
}
