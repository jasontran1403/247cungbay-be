// src/main/java/vn/cungbay247/vmb/mail/repository/MailAttachmentRepository.java
package vn.cungbay247.vmb.mail.repository;

import vn.cungbay247.vmb.mail.entity.MailAttachment;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface MailAttachmentRepository extends JpaRepository<MailAttachment, Long> {
    List<MailAttachment> findByMailIdOrderByIdAsc(Long mailId);

    List<MailAttachment> findByMailIdIn(List<Long> mailIds);

    List<MailAttachment> findByMailIdInOrderByIdAsc(List<Long> mailIds);

    void deleteByMailIdIn(List<Long> mailIds);
}