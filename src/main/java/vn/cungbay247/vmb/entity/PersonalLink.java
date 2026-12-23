package vn.cungbay247.vmb.entity;

import jakarta.persistence.*;
import lombok.*;

/**
 * Link cá nhân người dùng lưu lại để xem sau (tab "Link" ẩn trong Tiện ích).
 *
 * Mỗi bản ghi thuộc về 1 user (owner = username). Bắt buộc có url + name; name
 * dùng để tìm kiếm.
 *
 * Bảng: vmb_personal_link
 */
@Entity
@Table(name = "vmb_personal_link", indexes = {
        @Index(name = "idx_vmb_link_owner", columnList = "owner"),
})
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class PersonalLink {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** Chủ sở hữu — username tools_user. */
    @Column(name = "owner", nullable = false, length = 60)
    private String owner;

    /** Tên gợi nhớ (bắt buộc) — dùng để tìm kiếm. */
    @Column(name = "name", nullable = false, length = 255)
    private String name;

    /** URL (bắt buộc). */
    @Column(name = "url", nullable = false, length = 2000)
    private String url;

    /** Ghi chú tùy chọn. */
    @Column(name = "note", length = 1000)
    private String note;

    @Column(name = "created_at", nullable = false)
    private Long createdAt;

    @Column(name = "updated_at", nullable = false)
    private Long updatedAt;
}
