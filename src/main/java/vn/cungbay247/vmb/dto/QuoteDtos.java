package vn.cungbay247.vmb.dto;

import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.util.List;

/**
 * DTO cho tính năng "Báo giá vé máy bay" (tab Vé máy bay → nút Tạo báo giá).
 *
 * ── Luồng ────────────────────────────────────────────────────────────────
 * FE gửi multipart:
 *   - part "payload" : JSON {@link QuoteRequest} (thông tin khách + danh sách chuyến)
 *   - part "images"  : nhiều file ảnh mặt vé/booking (theo thứ tự),
 *                      mỗi chuyến tham chiếu qua {@code imageIndex}.
 *
 * BE render HTML → PDF (iText html2pdf, cùng cơ chế với {@code InvoicePdf}),
 * mỗi chuyến = 1 trang. Header (letterhead công ty) + footer (thông tin thanh
 * toán) lặp trên mọi trang. Không lưu DB — chỉ sinh file rồi trả về.
 */
public final class QuoteDtos {

    private QuoteDtos() {}

    /** Payload JSON gửi kèm multipart. */
    @Getter
    @Setter
    @NoArgsConstructor
    public static class QuoteRequest {
        /** Tên người đặt (vd "Ms Mai"). Bắt buộc. */
        private String recipientName;

        /** Tên công ty khách (để trống nếu là khách lẻ). */
        private String companyName;

        /**
         * Tên rút gọn công ty dùng để đặt tên file (vd "VI NA ÚC").
         * FE tự gợi ý nhưng cho sửa; nếu để trống BE tự suy ra.
         */
        private String fileShortName;

        /** Danh sách chuyến — tối thiểu 1. */
        private List<QuoteBooking> bookings;
    }

    /** Một chuyến trong báo giá = một trang PDF. */
    @Getter
    @Setter
    @NoArgsConstructor
    public static class QuoteBooking {
        /** Hãng vận chuyển (vd "Vietjet Air"). */
        private String carrier;

        /** Hành trình (vd "HỒ CHÍ MINH (SGN) - ĐÀ NẴNG (DAD)"). */
        private String route;

        /** Ngày hành trình (vd "09DEC 06:55"). */
        private String travelDate;

        /** Giá vé (vd "1.200.000VNĐ" hoặc "9.000.000VNĐ/3 hành khách"). */
        private String price;

        /** Hành lý (vd "7kg xách tay và 20kg ký gửi"). */
        private String baggage;

        /** Điều kiện vé (nhiều dòng). */
        private String conditions;

        /**
         * Vị trí ảnh trong mảng multipart "images" (0-based), hoặc null nếu
         * chuyến này không đính ảnh.
         */
        private Integer imageIndex;
    }
}
