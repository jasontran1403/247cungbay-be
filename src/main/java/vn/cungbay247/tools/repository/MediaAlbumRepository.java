package vn.cungbay247.tools.repository;

import vn.cungbay247.tools.entity.MediaAlbum;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface MediaAlbumRepository extends JpaRepository<MediaAlbum, Long> {
    List<MediaAlbum> findAllByOrderByCreatedAtDesc();
}
