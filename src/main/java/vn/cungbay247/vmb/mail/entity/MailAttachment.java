// src/main/java/vn/cungbay247/vmb/mail/entity/MailAttachment.java
package vn.cungbay247.vmb.mail.entity;

import jakarta.persistence.*;
import lombok.*;

@Entity
@Table(name = "vmb_mail_attachment",
        indexes = @Index(name = "idx_vmb_mail_att_mail", columnList = "mail_id"))
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class MailAttachment {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "mail_id", nullable = false)
    private Long mailId;

    @Column(name = "file_name", nullable = false, length = 500)
    private String fileName;

    @Column(name = "content_type", length = 200)
    private String contentType;

    @Column(name = "size_bytes")
    private Long sizeBytes;

    @Column(name = "stored_name", nullable = false, length = 200)
    private String storedName;

    @Column(name = "content_id", length = 300)
    private String contentId;

    @Column(name = "inline_part", nullable = false)
    private boolean inlinePart;
}