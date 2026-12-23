package vn.cungbay247.vmb.repository;

import vn.cungbay247.vmb.entity.Booking;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;

/**
 * ── 2026-11-15 (v2) ──────────────────────────────────────────────
 * Trang "Quản lý hóa đơn" liệt kê theo ĐƠN VỊ HÓA ĐƠN (group vé đã link),
 * nhưng mỗi đơn vị được NEO vào 1 booking (owner của group, hoặc chính booking
 * nếu đứng lẻ). Nên ở tầng query ta phân trang theo BOOKING, sắp xếp theo
 * createdAt mới nhất → cũ nhất; service sẽ suy ra kind (GROUP / BOOKING) cho
 * mỗi booking.
 *
 * Tách repo riêng (query trên Booking) để không đụng BookingRepository sẵn có.
 */
public interface VmbInvoiceListRepository extends JpaRepository<Booking, Long> {

    @Query(value = """
            SELECT DISTINCT b FROM Booking b
            LEFT JOIN b.tickets t
            LEFT JOIN b.invoices inv
            WHERE (:q IS NULL OR :q = ''
                OR LOWER(b.bookingCode)      LIKE LOWER(CONCAT('%', :q, '%'))
                OR LOWER(t.ticketNumber)     LIKE LOWER(CONCAT('%', :q, '%'))
                OR LOWER(t.passengerName)    LIKE LOWER(CONCAT('%', :q, '%'))
                OR LOWER(b.routeStr)         LIKE LOWER(CONCAT('%', :q, '%'))
                OR LOWER(inv.invoiceNumbers) LIKE LOWER(CONCAT('%', :q, '%')))
              AND (:companyId IS NULL OR t.companyId = :companyId)
              AND (:noPax = 1 OR UPPER(TRIM(t.passengerName)) IN :passengers)
              AND (:fromDate IS NULL OR b.createdAt >= :fromDate)
              AND (:toDate   IS NULL OR b.createdAt <= :toDate)
            ORDER BY b.createdAt DESC, b.id DESC
        """,
            countQuery = """
            SELECT COUNT(DISTINCT b) FROM Booking b
            LEFT JOIN b.tickets t
            LEFT JOIN b.invoices inv
            WHERE (:q IS NULL OR :q = ''
                OR LOWER(b.bookingCode)      LIKE LOWER(CONCAT('%', :q, '%'))
                OR LOWER(t.ticketNumber)     LIKE LOWER(CONCAT('%', :q, '%'))
                OR LOWER(t.passengerName)    LIKE LOWER(CONCAT('%', :q, '%'))
                OR LOWER(b.routeStr)         LIKE LOWER(CONCAT('%', :q, '%'))
                OR LOWER(inv.invoiceNumbers) LIKE LOWER(CONCAT('%', :q, '%')))
              AND (:companyId IS NULL OR t.companyId = :companyId)
              AND (:noPax = 1 OR UPPER(TRIM(t.passengerName)) IN :passengers)
              AND (:fromDate IS NULL OR b.createdAt >= :fromDate)
              AND (:toDate   IS NULL OR b.createdAt <= :toDate)
        """)
    Page<Booking> searchBookings(@Param("q") String q,
                                 @Param("companyId") Long companyId,
                                 @Param("noPax") int noPax,
                                 @Param("passengers") List<String> passengers,
                                 @Param("fromDate") Long fromDate,
                                 @Param("toDate") Long toDate,
                                 Pageable pageable);
}