package vn.cungbay247.vmb.entity;

import jakarta.persistence.*;
import lombok.*;

/**
 * Nhãn chi tiêu — "chi tiêu cho cái gì" (tab "Chi tiêu").
 *
 * Nhãn được CHỌN (không gõ tự do) khi thêm khoản chi, để tránh gõ sai thành
 * nhiều nhãn trùng nghĩa. Mỗi user có bộ nhãn riêng.
 *
 * Quy tắc: tạo mới / đổi tên được; KHÔNG xóa khi còn khoản chi dùng nhãn đó.
 *
 * Bảng: vmb_expense_label
 */
@Entity
@Table(name = "vmb_expense_label", indexes = {
        @Index(name = "idx_vmb_exp_label_owner", columnList = "owner"),
})
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class ExpenseLabel {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "owner", nullable = false, length = 60)
    private String owner;

    @Column(name = "name", nullable = false, length = 120)
    private String name;

    /**
     * 2026-12-20: Nhãn thuộc 1 danh mục. Khi thêm khoản chi chỉ cần chọn nhãn →
     * danh mục tự suy ra từ đây. Nullable để tương thích nhãn cũ (chưa gán).
     */
    @Column(name = "category_id")
    private Long categoryId;

    @Column(name = "created_at", nullable = false)
    private Long createdAt;

    @Column(name = "updated_at", nullable = false)
    private Long updatedAt;
}
