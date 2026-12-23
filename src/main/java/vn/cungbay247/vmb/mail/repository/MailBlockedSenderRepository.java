// src/main/java/vn/cungbay247/vmb/mail/repository/MailBlockedSenderRepository.java
package vn.cungbay247.vmb.mail.repository;

import vn.cungbay247.vmb.mail.entity.MailBlockedSender;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface MailBlockedSenderRepository extends JpaRepository<MailBlockedSender, Long> {

    Optional<MailBlockedSender> findByEmailIgnoreCase(String email);

    List<MailBlockedSender> findAllByOrderByBlockedAtDesc();
}