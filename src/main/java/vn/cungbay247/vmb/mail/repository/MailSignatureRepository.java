// src/main/java/vn/cungbay247/vmb/mail/repository/MailSignatureRepository.java
package vn.cungbay247.vmb.mail.repository;

import vn.cungbay247.vmb.mail.entity.MailSignature;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface MailSignatureRepository extends JpaRepository<MailSignature, Long> {
    Optional<MailSignature> findByAccountEmailIgnoreCase(String accountEmail);
}
