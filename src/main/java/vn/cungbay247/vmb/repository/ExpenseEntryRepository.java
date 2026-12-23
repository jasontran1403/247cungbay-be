package vn.cungbay247.vmb.repository;

import vn.cungbay247.vmb.entity.ExpenseEntry;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;

public interface ExpenseEntryRepository extends JpaRepository<ExpenseEntry, Long> {

    /**
     * Lọc khoản chi theo owner + (danh mục, nhãn, khoảng thời gian). Mọi tiêu
     * chí optional. Join labelName để tìm kiếm theo tên nhãn ở BE luôn.
     */
    @Query("SELECT e FROM ExpenseEntry e WHERE e.owner = :owner AND " +
            "(:categoryId IS NULL OR e.categoryId = :categoryId) AND " +
            "(:labelId IS NULL OR e.labelId = :labelId) AND " +
            "(:from IS NULL OR e.spentAt >= :from) AND " +
            "(:to IS NULL OR e.spentAt <= :to) " +
            "ORDER BY e.spentAt DESC, e.id DESC")
    List<ExpenseEntry> search(@Param("owner") String owner,
                              @Param("categoryId") Long categoryId,
                              @Param("labelId") Long labelId,
                              @Param("from") Long from,
                              @Param("to") Long to);

    long countByLabelId(Long labelId);

    long countByCategoryId(Long categoryId);
}
