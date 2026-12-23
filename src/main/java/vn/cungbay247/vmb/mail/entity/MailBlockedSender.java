// src/main/java/vn/cungbay247/vmb/mail/entity/MailBlockedSender.java
package vn.cungbay247.vmb.mail.entity;

import jakarta.persistence.*;
import lombok.*;

/**
 * Địa chỉ bị đánh dấu rác — thư từ địa chỉ này KHÔNG lưu vào database nữa.
 *
 * Đánh dấu ở UI sẽ: thêm bản ghi vào đây + xóa các thư đã lưu của địa chỉ đó.
 * Bỏ đánh dấu (xóa bản ghi) thì lần fetch sau thư mới lại được lưu bình thường
 * (thư cũ đã xóa thì không khôi phục).
 *
 * Bảng: vmb_mail_blocked
 */
@Entity
@Table(name = "vmb_mail_blocked",
        uniqueConstraints = @UniqueConstraint(name = "uk_vmb_mail_blocked_email",
                columnNames = "email"))
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class MailBlockedSender {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** Luôn lưu chữ thường. */
    @Column(name = "email", nullable = false, length = 300)
    private String email;

    /** Tên hiển thị lúc chặn — để danh sách filter dễ đọc. */
    @Column(name = "display_name", length = 300)
    private String displayName;

    @Column(name = "blocked_at", nullable = false)
    private Long blockedAt;

    /** Số thư đã xóa lúc bấm chặn — cho người dùng biết ảnh hưởng. */
    @Column(name = "removed_count")
    private Integer removedCount;
}