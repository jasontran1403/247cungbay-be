package vn.cungbay247.vmb.entity;

import jakarta.persistence.*;
import lombok.*;

/**
 * Sao kê ngân hàng tải lên mỗi ngày cho 1 tài khoản (HD / VCB).
 *
 * ── Quy ước ─────────────────────────────────────────────────
 *   - Mỗi tài khoản (accountCode) + 1 ngày (statementDate, giờ VN) chỉ có TỐI
 *     ĐA 1 bản sao kê. Tải lại cùng ngày → ghi đè file (service tự xử upsert).
 *   - File lưu qua {@link vn.cungbay247.vmb.service.VmbStorageService}
 *     (thư mục ./data/vmb, phục vụ public tại /vmb-files/{storedName}).
 *   - User tải file .xlsx → FE preview bằng xlsx-js-style.
 *
 * "Đã sao kê hôm nay" = tồn tại bản ghi có statementDate = ngày hôm nay (VN).
 * Preview "gần nhất" = bản ghi mới nhất theo statementDate (hôm nay nếu đã sao
 * kê, nếu chưa thì tự lấy ngày trước đó).
 *
 * Bảng: vmb_bank_statement
 */
@Entity
@Table(name = "vmb_bank_statement", indexes = {
        @Index(name = "idx_vmb_bank_stmt_acc_date", columnList = "account_code, statement_date"),
})
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class BankStatement {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** HD | VCB (mã FinanceAccount.code) */
    @Column(name = "account_code", nullable = false, length = 20)
    private String accountCode;

    /** Ngày của sao kê, định dạng yyyy-MM-dd theo giờ VN (Asia/Ho_Chi_Minh). */
    @Column(name = "statement_date", nullable = false, length = 10)
    private String statementDate;

    /** Tên file UUID.ext đã lưu trên đĩa (dùng dựng URL /vmb-files/...). */
    @Column(name = "stored_name", nullable = false, length = 120)
    private String storedName;

    /** Tên gốc người dùng tải lên (để hiển thị + tải về). */
    @Column(name = "original_name", length = 255)
    private String originalName;

    @Column(name = "content_type", length = 120)
    private String contentType;

    @Column(name = "size_bytes")
    private Long sizeBytes;

    @Column(name = "uploaded_at", nullable = false)
    private Long uploadedAt;

    @Column(name = "uploaded_by", length = 60)
    private String uploadedBy;

    /**
     * Thời điểm sao kê lấy từ dòng "Chi tiết tại thời điểm" trong file, đã format
     * "HH:mm:ss dd/MM/yyyy" (FE parse lúc tải lên rồi gửi kèm). null nếu file
     * không có dòng này.
     */
    @Column(name = "detail_moment", length = 40)
    private String detailMoment;
}
