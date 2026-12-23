package vn.cungbay247.vmb.repository;

import vn.cungbay247.vmb.entity.BankStatement;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface BankStatementRepository extends JpaRepository<BankStatement, Long> {

    /** Bản sao kê của 1 tài khoản đúng 1 ngày (để upsert). */
    Optional<BankStatement> findByAccountCodeAndStatementDate(String accountCode, String statementDate);

    /**
     * Bản sao kê MỚI NHẤT của 1 tài khoản: ưu tiên ngày lớn nhất, cùng ngày thì
     * bản tải sau. Dùng cho preview "gần nhất" (tự lấy ngày trước nếu hôm nay
     * chưa sao kê).
     */
    Optional<BankStatement> findTopByAccountCodeOrderByStatementDateDescUploadedAtDesc(String accountCode);
}
