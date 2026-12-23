package vn.cungbay247.vmb.entity;

import jakarta.persistence.*;
import lombok.*;

/**
 * Danh mục chi tiêu (tab "Chi tiêu"). Mỗi user có bộ danh mục riêng; lần đầu
 * truy cập sẽ được seed sẵn: Công việc, Ăn uống, Điện, Nước, Mạng, Giải trí.
 *
 * Quy tắc: tạo mới / đổi tên được; KHÔNG xóa khi còn khoản chi dùng danh mục đó.
 *
 * Bảng: vmb_expense_category
 */
@Entity
@Table(name = "vmb_expense_category", indexes = {
        @Index(name = "idx_vmb_exp_cat_owner", columnList = "owner"),
})
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class ExpenseCategory {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "owner", nullable = false, length = 60)
    private String owner;

    @Column(name = "name", nullable = false, length = 120)
    private String name;

    @Column(name = "created_at", nullable = false)
    private Long createdAt;

    @Column(name = "updated_at", nullable = false)
    private Long updatedAt;
}
