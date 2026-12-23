// src/main/java/vn/cungbay247/vmb/mail/repository/MailFolderStateRepository.java
package vn.cungbay247.vmb.mail.repository;

import vn.cungbay247.vmb.mail.entity.MailFolderState;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface MailFolderStateRepository extends JpaRepository<MailFolderState, Long> {
    Optional<MailFolderState> findByAccountEmailAndFolderName(String accountEmail, String folderName);
}