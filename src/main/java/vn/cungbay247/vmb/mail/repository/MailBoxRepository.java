// src/main/java/vn/cungbay247/vmb/mail/repository/MailBoxRepository.java
package vn.cungbay247.vmb.mail.repository;

import vn.cungbay247.vmb.mail.entity.MailBox;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface MailBoxRepository extends JpaRepository<MailBox, Long> {

    List<MailBox> findAllByOrderByNameAsc();

    Optional<MailBox> findByNameIgnoreCase(String name);
}
