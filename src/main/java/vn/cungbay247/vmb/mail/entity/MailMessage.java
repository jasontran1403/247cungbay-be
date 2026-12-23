// src/main/java/vn/cungbay247/vmb/mail/entity/MailMessage.java
package vn.cungbay247.vmb.mail.entity;

import jakarta.persistence.*;
import lombok.*;

/**
 * Một thư đã đồng bộ về từ hộp Gmail.
 *
 * Chống trùng: unique (account_email, message_id). {@code messageId} là header
 * Message-ID của thư — ổn định hơn UID của IMAP (UID đổi khi folder bị
 * recreate). Mỗi lần fetch chỉ lấy thư MỚI hơn mốc đã có, rồi vẫn kiểm tra
 * trùng theo cặp khóa trên trước khi ghi.
 *
 * Bảng: vmb_mail
 */
@Entity
@Table(name = "vmb_mail",
        uniqueConstraints = @UniqueConstraint(name = "uk_vmb_mail_msgid",
                columnNames = {"account_email", "message_id"}),
        indexes = {
                @Index(name = "idx_vmb_mail_sent",   columnList = "sent_at"),
                @Index(name = "idx_vmb_mail_from",   columnList = "from_email"),
                @Index(name = "idx_vmb_mail_seen",   columnList = "seen"),
                @Index(name = "idx_vmb_mail_acc",    columnList = "account_email"),
                @Index(name = "idx_vmb_mail_thread", columnList = "thread_key"),
                @Index(name = "idx_vmb_mail_star",   columnList = "starred"),
                @Index(name = "idx_vmb_mail_tlast",  columnList = "thread_last_at"),
                @Index(name = "idx_vmb_mail_box",    columnList = "box_id")
        })
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class MailMessage {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** Badge hiển thị trên UI: "247cungbay", "Kim Yến"… */
    @Column(name = "account_label", nullable = false, length = 60)
    private String accountLabel;

    @Column(name = "account_email", nullable = false, length = 200)
    private String accountEmail;

    @Column(name = "message_id", nullable = false, length = 500)
    private String messageId;

    /** Message-ID gốc của chuỗi hội thoại — mọi thư cùng thread chung giá trị này. */
    @Column(name = "ref_ids", columnDefinition = "TEXT")
    private String refIds;

    /**
     * Thời điểm của thư MỚI NHẤT trong cùng chuỗi. Lưu sẵn thay vì tính bằng
     * subquery mỗi lần truy vấn: danh sách phải sắp theo lần trao đổi gần nhất
     * thì chuỗi vừa có thư mới mới nhảy lên đầu, mà sắp xếp kiểu đó trên cột
     * có sẵn mới dùng được index.
     */
    @Column(name = "thread_last_at")
    private Long threadLastAt;

    /** Hộp phân loại người dùng xếp thư vào; null = chưa xếp. */
    @Column(name = "box_id")
    private Long boxId;

    @Column(name = "thread_key", length = 500)
    private String threadKey;

    /** true = thư trong hộp Đã gửi (thư mình gửi đi). */
    @Column(name = "outgoing", nullable = false)
    private boolean outgoing;

    @Column(name = "from_name", length = 300)
    private String fromName;

    @Column(name = "from_email", nullable = false, length = 300)
    private String fromEmail;

    @Column(name = "to_list", columnDefinition = "TEXT")
    private String toList;

    @Column(name = "cc_list", columnDefinition = "TEXT")
    private String ccList;

    @Column(name = "bcc_list", columnDefinition = "TEXT")
    private String bccList;

    @Column(name = "subject", length = 1000)
    private String subject;

    /** Vài dòng đầu — hiển thị ở danh sách cho khỏi phải tải cả thân thư. */
    @Column(name = "snippet", length = 500)
    private String snippet;

    @Column(name = "body_html", columnDefinition = "LONGTEXT")
    private String bodyHtml;

    @Column(name = "body_text", columnDefinition = "LONGTEXT")
    private String bodyText;

    @Column(name = "sent_at", nullable = false)
    private Long sentAt;

    @Column(name = "fetched_at", nullable = false)
    private Long fetchedAt;

    /** Đã đọc hay chưa — CHỈ trong tool, không đẩy ngược lên Gmail. */
    @Column(name = "seen", nullable = false)
    private boolean seen;

    /** Gắn sao — CHỈ trong tool, không đẩy ngược lên Gmail. */
    @Column(name = "starred", nullable = false)
    private boolean starred;

    @Column(name = "has_attachment", nullable = false)
    private boolean hasAttachment;

    // ── Thông tin kỹ thuật hiển thị ở trang nội dung ───────────────

    /** Mã hóa đường truyền, suy từ header Received: "TLS1_3 / ECDHE-RSA…". */
    @Column(name = "encryption", length = 300)
    private String encryption;

    /** SPF / DMARC — "spf=pass dmarc=pass". */
    @Column(name = "security", length = 300)
    private String security;

    /** DKIM — "dkim=pass header.i=@vietnamairlines.com". */
    @Column(name = "authentication", length = 300)
    private String authentication;
}
