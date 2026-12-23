package vn.cungbay247.vmb.repository;

import vn.cungbay247.vmb.entity.PersonalLink;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;

public interface PersonalLinkRepository extends JpaRepository<PersonalLink, Long> {

    /** Link của 1 user, tìm theo tên (null = tất cả), mới nhất trước. */
    @Query("SELECT l FROM PersonalLink l WHERE l.owner = :owner AND " +
            "(:q IS NULL OR LOWER(l.name) LIKE LOWER(CONCAT('%', :q, '%'))) " +
            "ORDER BY l.createdAt DESC, l.id DESC")
    List<PersonalLink> search(@Param("owner") String owner, @Param("q") String q);
}
