package vn.cungbay247.vmb.entity;

import jakarta.persistence.*;
import lombok.*;

/**
 * Một khoản chi tiêu (tab "Chi tiêu").
 *
 * Gồm: nhãn (labelId — chi cho cái gì), danh mục (categoryId), số tiền (amount,
 * VND dạng String theo convention tiền của khu VMB) và thời điểm chi (spentAt).
 *
 * Bảng: vmb_expense_entry
 */
@Entity
@Table(name = "vmb_expense_entry", indexes = {
        @Index(name = "idx_vmb_exp_owner_spent", columnList = "owner, spent_at"),
        @Index(name = "idx_vmb_exp_label", columnList = "label_id"),
        @Index(name = "idx_vmb_exp_category", columnList = "category_id"),
})
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class ExpenseEntry {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "owner", nullable = false, length = 60)
    private String owner;

    @Column(name = "label_id", nullable = false)
    private Long labelId;

    @Column(name = "category_id", nullable = false)
    private Long categoryId;

    /** Số tiền VND, lưu String không thập phân (vd "1.500.000"). */
    @Column(name = "amount", nullable = false, length = 30)
    private String amount;

    /** Thời điểm chi (epoch ms) — dùng để lọc theo khoảng thời gian. */
    @Column(name = "spent_at", nullable = false)
    private Long spentAt;

    @Column(name = "note", length = 1000)
    private String note;

    /** 2026-12-20: Vị trí lúc tạo phiếu (tùy chọn, có thể null nếu user từ chối). */
    @Column(name = "lat")
    private Double lat;

    @Column(name = "lng")
    private Double lng;

    @Column(name = "created_at", nullable = false)
    private Long createdAt;

    @Column(name = "updated_at", nullable = false)
    private Long updatedAt;
}
