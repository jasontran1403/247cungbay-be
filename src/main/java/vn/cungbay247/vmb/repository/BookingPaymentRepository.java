package vn.cungbay247.vmb.repository;

import vn.cungbay247.vmb.entity.BookingPayment;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface BookingPaymentRepository extends JpaRepository<BookingPayment, Long> {

    List<BookingPayment> findByBookingIdOrderByCreatedAtAsc(Long bookingId);

    /** 2026-10-12: Lấy payments của 1 hóa đơn. */
    List<BookingPayment> findByInvoiceIdOrderByCreatedAtAsc(Long invoiceId);

    /** Đếm số record khác đang dùng cùng ảnh — dùng khi xóa 1 payment. */
    long countByStoredName(String storedName);
}
