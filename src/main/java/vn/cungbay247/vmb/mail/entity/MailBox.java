// src/main/java/vn/cungbay247/vmb/mail/entity/MailBox.java
package vn.cungbay247.vmb.mail.entity;

import jakarta.persistence.*;
import lombok.*;

/**
 * Hộp phân loại thư do người dùng tự đặt — kiểu thư mục, không phải nhãn:
 * mỗi thư nằm trong nhiều nhất một hộp ({@code MailMessage.boxId}).
 *
 * Xoá hộp chỉ gỡ thư ra khỏi hộp, không xoá thư.
 *
 * Bảng: vmb_mail_box
 */
@Entity
@Table(name = "vmb_mail_box",
        uniqueConstraints = @UniqueConstraint(name = "uk_vmb_mail_box_name",
                columnNames = "name"))
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class MailBox {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "name", nullable = false, length = 120)
    private String name;

    @Column(name = "created_at", nullable = false)
    private Long createdAt;
}
