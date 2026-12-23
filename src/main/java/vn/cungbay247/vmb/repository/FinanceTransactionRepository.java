package vn.cungbay247.vmb.repository;

import vn.cungbay247.vmb.entity.FinanceTransaction;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface FinanceTransactionRepository extends JpaRepository<FinanceTransaction, Long> {

    /** Lịch sử 1 tài khoản, mới nhất trước. */
    List<FinanceTransaction> findByAccountIdOrderByCreatedAtDescIdDesc(Long accountId);

    /** 2026-11-19: Lịch sử từ mốc đồng bộ trở về sau (createdAt >= mốc). */
    List<FinanceTransaction> findByAccountIdAndCreatedAtGreaterThanEqualOrderByCreatedAtDescIdDesc(
            Long accountId, Long createdAt);

    /** Dùng khi xóa ticket → xóa các TICKET-txn gắn với ticket đó. */
    List<FinanceTransaction> findByTicketIdAndKind(Long ticketId, String kind);

    List<FinanceTransaction> findByBookingIdAndKind(Long bookingId, String kind);

    /** 2026-11-17: Giao dịch thu gắn với 1 phiếu thu (để hoàn trả khi xoá). */
    List<FinanceTransaction> findByPaymentIdAndKind(Long paymentId, String kind);
}
