package vn.cungbay247.vmb.repository;

import vn.cungbay247.vmb.entity.ExpenseCategory;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface ExpenseCategoryRepository extends JpaRepository<ExpenseCategory, Long> {

    List<ExpenseCategory> findByOwnerOrderByCreatedAtAscIdAsc(String owner);

    Optional<ExpenseCategory> findByIdAndOwner(Long id, String owner);

    boolean existsByOwnerAndNameIgnoreCase(String owner, String name);

    long countByOwner(String owner);
}
