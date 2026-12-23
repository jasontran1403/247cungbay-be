package vn.cungbay247.vmb.repository;

import vn.cungbay247.vmb.entity.Invoice;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;

public interface InvoiceRepository extends JpaRepository<Invoice, Long> {

    /**
     * Lấy invoices có liên kết tới ticketId cho trước (qua bảng join
     * vmb_invoice_ticket). Không bao gồm invoice "chung cả booking" (empty
     * ticket set) — caller nếu cần cũng phải merge riêng.
     */
    @Query("""
        SELECT i FROM Invoice i JOIN i.tickets t
        WHERE t.id = :ticketId
        ORDER BY i.id ASC
    """)
    List<Invoice> findByTicketId(@Param("ticketId") Long ticketId);

    // ── 2026-10-16 Invoice group ──────────────────────────────

    /** Tất cả mirror invoices của 1 owner invoice. */
    List<Invoice> findBySourceInvoiceId(Long sourceInvoiceId);

    /** Mirrors thuộc 1 booking (member) — dùng để xóa khi bỏ link. */
    @Query("SELECT i FROM Invoice i WHERE i.booking.id = :bookingId AND i.sourceInvoiceId IS NOT NULL")
    List<Invoice> findMirrorsOfBooking(@Param("bookingId") Long bookingId);

    /** Owner invoices (sourceInvoiceId IS NULL) của 1 booking. */
    @Query("SELECT i FROM Invoice i WHERE i.booking.id = :bookingId AND i.sourceInvoiceId IS NULL")
    List<Invoice> findOwnersOfBooking(@Param("bookingId") Long bookingId);

    // ── 2026-11-12: Cross-booking link cấp vé ─────────────────────────────

    /**
     * Invoices có vé của booking này nhưng BOOKING CHỦ (invoice.booking_id)
     * KHÁC. Dùng để mapper trả về cho FE: "các hoá đơn ở nơi khác đang nắm
     * vé của tôi".
     */
    @Query("""
        SELECT DISTINCT i FROM Invoice i JOIN i.tickets t
        WHERE t.booking.id = :bookingId AND i.booking.id <> :bookingId
        ORDER BY i.id ASC
    """)
    List<Invoice> findCrossByBookingId(@Param("bookingId") Long bookingId);

    /**
     * ── 2026-11-17: Batch cross-invoice cho NHIỀU booking một lượt ──────────
     * Thay cho việc gọi {@link #findCrossByBookingId} lặp từng booking (N+1).
     * Trả về từng cặp [bookingId, Invoice]: invoice có vé của booking đó nhưng
     * invoice.booking_id KHÁC booking đó (cross-booking). Caller gom thành
     * Map&lt;bookingId, List&lt;Invoice&gt;&gt;.
     */
    @Query("""
        SELECT t.booking.id, i FROM Invoice i JOIN i.tickets t
        WHERE t.booking.id IN :bookingIds AND i.booking.id <> t.booking.id
        ORDER BY i.id ASC
    """)
    List<Object[]> findCrossByBookingIds(@Param("bookingIds") java.util.Collection<Long> bookingIds);

    /**
     * Tất cả invoice áp cho ÍT NHẤT 1 vé trong tập cho trước. Dùng để
     * {@code recomputeStatus} tính trạng thái booking theo các hoá đơn
     * cover vé của nó (kể cả hoá đơn ở booking khác).
     */
    @Query("""
        SELECT DISTINCT i FROM Invoice i JOIN i.tickets t
        WHERE t.id IN :ticketIds
    """)
    List<Invoice> findByTicketIdIn(@Param("ticketIds") java.util.Collection<Long> ticketIds);
}