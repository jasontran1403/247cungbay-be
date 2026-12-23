package vn.cungbay247.vmb.repository;

import vn.cungbay247.vmb.entity.TicketFee;
import org.springframework.data.jpa.repository.JpaRepository;

public interface TicketFeeRepository extends JpaRepository<TicketFee, Long> {
    void deleteByTicketId(Long ticketId);
}