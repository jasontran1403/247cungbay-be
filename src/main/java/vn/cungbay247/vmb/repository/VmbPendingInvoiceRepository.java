package vn.cungbay247.vmb.repository;

import vn.cungbay247.vmb.entity.VmbPendingInvoice;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;

public interface VmbPendingInvoiceRepository extends JpaRepository<VmbPendingInvoice, Long> {

    @Query("select p from VmbPendingInvoice p where p.bookingId = :bookingId and p.kind = :kind "
            + "and ((:anchorTicketId is null and p.anchorTicketId is null) or p.anchorTicketId = :anchorTicketId)")
    Optional<VmbPendingInvoice> findUnit(@Param("bookingId") Long bookingId,
                                         @Param("kind") String kind,
                                         @Param("anchorTicketId") Long anchorTicketId);
}