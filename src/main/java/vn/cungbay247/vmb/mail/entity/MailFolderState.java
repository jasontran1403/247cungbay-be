// src/main/java/vn/cungbay247/vmb/mail/entity/MailFolderState.java
package vn.cungbay247.vmb.mail.entity;

import jakarta.persistence.*;
import lombok.*;

@Entity
@Table(name = "vmb_mail_folder_state",
        uniqueConstraints = @UniqueConstraint(name = "uk_vmb_mail_folder",
                columnNames = {"account_email", "folder_name"}))
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class MailFolderState {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "account_email", nullable = false, length = 200)
    private String accountEmail;

    @Column(name = "folder_name", nullable = false, length = 300)
    private String folderName;

    @Column(name = "uid_validity")
    private Long uidValidity;

    @Column(name = "last_uid")
    private Long lastUid;

    @Column(name = "updated_at")
    private Long updatedAt;
}