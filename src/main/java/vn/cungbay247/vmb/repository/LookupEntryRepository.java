package vn.cungbay247.vmb.repository;

import vn.cungbay247.vmb.entity.LookupEntry;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface LookupEntryRepository extends JpaRepository<LookupEntry, Long> {

    /**
     * Search theo keyword / loginUsername / details.
     * KHÔNG search theo passwordEnc — không có nghĩa (ciphertext).
     */
    /**
     * 2026-10-10: Sort theo orderIdx (NULLS LAST = cuối), rồi theo type/keyword
     * làm fallback. User drag-drop sẽ patch orderIdx của từng mục.
     * MySQL không hỗ trợ NULLS LAST trực tiếp — dùng CASE để đẩy null xuống.
     */
    @Query("""
        SELECT l FROM LookupEntry l
        WHERE (:type IS NULL OR :type = '' OR l.type = :type)
          AND (:q IS NULL OR :q = ''
              OR LOWER(l.keyword)       LIKE LOWER(CONCAT('%', :q, '%'))
              OR LOWER(l.loginUsername) LIKE LOWER(CONCAT('%', :q, '%'))
              OR LOWER(l.details)       LIKE LOWER(CONCAT('%', :q, '%')))
        ORDER BY CASE WHEN l.orderIdx IS NULL THEN 1 ELSE 0 END,
                 l.orderIdx ASC,
                 l.type ASC, l.keyword ASC
    """)
    Page<LookupEntry> search(@Param("q") String q,
                             @Param("type") String type,
                             Pageable pageable);
}
