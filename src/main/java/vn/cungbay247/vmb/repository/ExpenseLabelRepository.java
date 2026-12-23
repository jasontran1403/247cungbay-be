package vn.cungbay247.vmb.repository;

import vn.cungbay247.vmb.entity.ExpenseLabel;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface ExpenseLabelRepository extends JpaRepository<ExpenseLabel, Long> {

    List<ExpenseLabel> findByOwnerOrderByCreatedAtAscIdAsc(String owner);

    Optional<ExpenseLabel> findByIdAndOwner(Long id, String owner);

    boolean existsByOwnerAndNameIgnoreCase(String owner, String name);

    long countByCategoryId(Long categoryId);
}
