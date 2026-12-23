// src/main/java/vn/cungbay247/vmb/mail/entity/MailSignature.java
package vn.cungbay247.vmb.mail.entity;

import jakarta.persistence.*;
import lombok.*;

/**
 * Chữ ký của từng địa chỉ gửi. Chữ ký đặt trong Gmail chỉ được Gmail chèn khi
 * soạn thư trên giao diện của họ — thư gửi qua SMTP không có nó, nên phải lưu
 * lại ở đây một bản.
 *
 * Bảng: vmb_mail_signature
 */
@Entity
@Table(name = "vmb_mail_signature",
        uniqueConstraints = @UniqueConstraint(name = "uk_vmb_mail_sig_acc",
                columnNames = "account_email"))
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class MailSignature {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "account_email", nullable = false, length = 320)
    private String accountEmail;

    @Lob
    @Column(name = "html", columnDefinition = "LONGTEXT")
    private String html;

    @Column(name = "updated_at")
    private Long updatedAt;
}
