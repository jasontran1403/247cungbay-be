package vn.cungbay247.vmb.repository;

import vn.cungbay247.vmb.entity.MembershipCard;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface MembershipCardRepository extends JpaRepository<MembershipCard, Long> {

    List<MembershipCard> findByPassengerIdOrderByIdAsc(Long passengerId);
}
