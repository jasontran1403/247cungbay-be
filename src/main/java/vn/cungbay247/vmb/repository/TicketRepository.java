package vn.cungbay247.vmb.repository;

import vn.cungbay247.vmb.entity.Ticket;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface TicketRepository extends JpaRepository<Ticket, Long> {

    /**
     * Đếm số vé đang gắn 1 công ty — dùng khi xóa công ty để chặn.
     *
     * ── Lưu ý (G1) ────────────────────────────────────────
     * G1 chưa thêm cột company_id vào Ticket (sẽ thêm ở G2). Trước G2,
     * method này LUÔN trả 0 — chấp nhận vì query lấy 0 rows là hợp lệ.
     * Sau G2 thêm cột, method tự hoạt động nhờ Spring Data derived query.
     */
    long countByCompanyId(Long companyId);

    /**
     * ── 2026-11-15 ────────────────────────────────────────
     * Các vé (ở booking khác) được link vào booking chủ = ownerId
     * (ticket.linked_booking_id = ownerId). Dùng để gom vé của 1 hóa đơn GROUP.
     */
    List<Ticket> findByLinkedBookingId(Long linkedBookingId);
}
