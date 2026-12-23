package vn.cungbay247.vmb.entity;

import jakarta.persistence.*;
import lombok.*;

/**
 * Tài khoản tài chính của HNH. Có 5 tài khoản cố định:
 *   CASH         — Tiền mặt
 *   HD           — Tài khoản HD
 *   VCB          — Tài khoản Vietcombank
 *   HNH_DEBT     — Công nợ HNH, lưu dạng SỐ ÂM (âm thêm khi xuất vé non-VJ,
 *                  tăng về 0 khi chi trả)
 *   VJ_DEPOSIT   — Tài khoản ký quỹ VJ (giảm khi xuất vé VJ, tăng khi chi nạp)
 *
 * balance lưu dạng String (VND, không có phần thập phân) để cùng convention
 * với các entity money khác trong khu VMB.
 *
 * Bảng: vmb_finance_account
 */
@Entity
@Table(name = "vmb_finance_account", indexes = {
        @Index(name = "idx_vmb_fin_account_code", columnList = "code", unique = true)
})
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class FinanceAccount {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** CASH | HD | VCB | HNH_DEBT | VJ_DEPOSIT */
    @Column(name = "code", nullable = false, length = 20, unique = true)
    private String code;

    /** Tên hiển thị trên UI, VN */
    @Column(name = "name", nullable = false, length = 100)
    private String name;

    /** Số dư hiện tại — lưu String (VND, không thập phân). */
    @Column(name = "balance", length = 30)
    private String balance;

    /** TRUE với công nợ HNH & ký quỹ VJ (không cho "chi" trực tiếp). */
    @Column(name = "is_virtual", nullable = false)
    @Builder.Default
    private Boolean isVirtual = Boolean.FALSE;

    /**
     * 2026-11-19: Mốc "đồng bộ sổ cái" gần nhất (epoch ms). Lịch sử giao dịch
     * trước mốc này KHÔNG hiển thị nữa (số dư đã được chốt lại tại mốc). null =
     * chưa đồng bộ lần nào → hiển thị toàn bộ.
     */
    @Column(name = "synced_at")
    private Long syncedAt;

    @Column(name = "created_at", nullable = false)
    private Long createdAt;

    @Column(name = "updated_at", nullable = false)
    private Long updatedAt;
}