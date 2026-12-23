package vn.cungbay247.vmb.repository;

import vn.cungbay247.vmb.entity.FinanceAccount;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface FinanceAccountRepository extends JpaRepository<FinanceAccount, Long> {

    Optional<FinanceAccount> findByCode(String code);

    List<FinanceAccount> findAllByOrderByIdAsc();
}
