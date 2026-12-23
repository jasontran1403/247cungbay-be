// src/main/java/vn/cungbay247/vmb/mail/repository/MailMessageRepository.java
package vn.cungbay247.vmb.mail.repository;

import vn.cungbay247.vmb.mail.entity.MailMessage;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface MailMessageRepository extends JpaRepository<MailMessage, Long> {

    boolean existsByAccountEmailAndMessageId(String accountEmail, String messageId);

    Optional<MailMessage> findByAccountEmailAndMessageId(String accountEmail, String messageId);

    /** Mốc thư mới nhất đã lưu của hộp này — lần fetch sau chỉ lấy từ đây trở đi. */
    @Query("""
            SELECT MAX(m.sentAt) FROM MailMessage m
            WHERE m.accountEmail = :email AND m.outgoing = :outgoing
        """)
    Long maxSentAt(@Param("email") String email, @Param("outgoing") boolean outgoing);

    List<MailMessage> findByAccountEmailAndThreadKeyOrderBySentAtAsc(String accountEmail, String threadKey);

    @Query("""
            SELECT m.accountEmail, m.threadKey, COUNT(m)
            FROM MailMessage m
            WHERE m.threadKey IN :keys
            GROUP BY m.accountEmail, m.threadKey
        """)
    List<Object[]> countByThreadKeys(@Param("keys") List<String> keys);

    List<MailMessage> findByFromEmailIgnoreCase(String fromEmail);

    /** Đếm thôi — nạp cả entity chỉ để đếm sẽ kéo theo cả thân thư. */
    long countByFromEmailIgnoreCase(String fromEmail);

    long countBySeenFalse();

    long countByStarredTrue();

    long countByAccountEmailAndSeenFalse(String accountEmail);

    /*
     * Đếm CHUỖI chưa đọc, không phải từng lá thư: ngoài danh sách mỗi chuỗi
     * chỉ là một dòng, chuỗi 11 thư mà 3 thư chưa đọc vẫn chỉ là một dòng in
     * đậm — đếm theo thư thì con số không bao giờ khớp với những gì nhìn thấy.
     * COALESCE phòng bản ghi cũ chưa kịp gán khóa chuỗi.
     */
    @Query("""
            SELECT COUNT(DISTINCT COALESCE(m.threadKey, m.messageId)) FROM MailMessage m
            WHERE m.seen = FALSE
        """)
    long countUnreadThreads();

    @Query("""
            SELECT COUNT(DISTINCT COALESCE(m.threadKey, m.messageId)) FROM MailMessage m
            WHERE m.seen = FALSE AND m.accountEmail = :account
        """)
    long countUnreadThreadsOf(@Param("account") String account);

    /** (accountEmail, số chuỗi chưa đọc) — dựng số trên thanh chọn hộp thư. */
    @Query("""
            SELECT m.accountEmail, COUNT(DISTINCT COALESCE(m.threadKey, m.messageId))
            FROM MailMessage m
            WHERE m.seen = FALSE
            GROUP BY m.accountEmail
        """)
    List<Object[]> unreadThreadsByAccount();

    long countByAccountEmailAndStarredTrue(String accountEmail);

    /** (accountEmail, tổng thư, số chưa đọc) — dựng thanh chọn hộp thư. */
    @Query("""
            SELECT m.accountEmail, COUNT(m), SUM(CASE WHEN m.seen = FALSE THEN 1 ELSE 0 END)
            FROM MailMessage m
            GROUP BY m.accountEmail
        """)
    List<Object[]> statsByAccount();

    @Query("""
            SELECT m.accountEmail, m.threadKey, COUNT(m)
            FROM MailMessage m
            WHERE m.threadKey IN :keys AND m.seen = FALSE
            GROUP BY m.accountEmail, m.threadKey
        """)
    List<Object[]> countUnseenByThreadKeys(@Param("keys") List<String> keys);

    @Query("SELECT DISTINCT m.accountEmail FROM MailMessage m")
    List<String> distinctAccounts();

    /** (id, subject, threadKey, messageId, refIds) của cả hộp thư, theo thứ tự thời gian. */
    @Query("""
            SELECT m.id, m.subject, m.threadKey, m.messageId, m.refIds, m.sentAt, m.threadLastAt
            FROM MailMessage m
            WHERE m.accountEmail = :account
            ORDER BY m.sentAt ASC, m.id ASC
        """)
    List<Object[]> timelineOf(@Param("account") String account);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("UPDATE MailMessage m SET m.threadLastAt = :at WHERE m.id IN :ids AND (m.threadLastAt IS NULL OR m.threadLastAt <> :at)")
    int setThreadLastAt(@Param("ids") List<Long> ids, @Param("at") Long at);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("UPDATE MailMessage m SET m.threadKey = :key WHERE m.id = :id")
    int setThreadKey(@Param("id") Long id, @Param("key") String key);

    @Query("SELECT DISTINCT m.threadKey FROM MailMessage m WHERE m.id IN :ids")
    List<String> threadKeysOfIds(@Param("ids") List<Long> ids);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("UPDATE MailMessage m SET m.seen = :seen WHERE m.id IN :ids AND m.seen <> :seen")
    int updateSeenByIds(@Param("ids") List<Long> ids, @Param("seen") boolean seen);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("UPDATE MailMessage m SET m.starred = :starred WHERE m.id IN :ids AND m.starred <> :starred")
    int updateStarredByIds(@Param("ids") List<Long> ids, @Param("starred") boolean starred);

    /*
     * MySQL cấm UPDATE một bảng mà trong WHERE lại SELECT chính bảng đó
     * (lỗi 1093), nên lấy danh sách khóa chuỗi ra trước rồi mới cập nhật
     * theo khóa. Khóa dải sinh từ id thư mở đầu — duy nhất toàn bảng — nên
     * lọc theo khóa không cần kèm account_email.
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("UPDATE MailMessage m SET m.seen = :seen WHERE m.threadKey IN :keys AND m.seen <> :seen")
    int updateSeenByThreadKeys(@Param("keys") List<String> keys, @Param("seen") boolean seen);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("UPDATE MailMessage m SET m.starred = :starred WHERE m.threadKey IN :keys AND m.starred <> :starred")
    int updateStarredByThreadKeys(@Param("keys") List<String> keys, @Param("starred") boolean starred);

    /**
     * Danh sách thư, mỗi chuỗi hội thoại chỉ một dòng — lấy thư đến CŨ NHẤT
     * của chuỗi làm đại diện, tức thư mở đầu câu chuyện.
     *
     *   q         — từ khóa (đã lowercase ở service); null = không lọc
     *   attachOnly— chỉ chuỗi có đính kèm
     *   unreadOnly— chỉ chuỗi còn thư chưa đọc
     *   starredOnly— chỉ chuỗi có thư gắn sao
     *   account   — lọc theo 1 hộp thư (null = cả hai)
     *
     * Bộ lọc soi MỌI thư trong chuỗi (EXISTS), nên tìm theo nội dung một thư
     * bất kỳ vẫn ra chuỗi đó — dòng hiện lên vẫn là thư mở đầu.
     */
    @Query("""
            SELECT m FROM MailMessage m
            WHERE m.outgoing = FALSE
              AND (:account IS NULL OR m.accountEmail = :account)
              AND NOT EXISTS (SELECT 1 FROM MailMessage n
                              WHERE n.accountEmail = m.accountEmail
                                AND n.threadKey = m.threadKey
                                AND n.outgoing = FALSE
                                AND (n.sentAt < m.sentAt
                                     OR (n.sentAt = m.sentAt AND n.id < m.id)))
              AND EXISTS (SELECT 1 FROM MailMessage t
                          WHERE t.accountEmail = m.accountEmail
                            AND t.threadKey = m.threadKey
                            AND t.outgoing = FALSE
                            AND (:q IS NULL
                                OR LOWER(t.subject)   LIKE CONCAT('%', :q, '%')
                                OR LOWER(t.fromName)  LIKE CONCAT('%', :q, '%')
                                OR LOWER(t.fromEmail) LIKE CONCAT('%', :q, '%')
                                OR LOWER(t.snippet)   LIKE CONCAT('%', :q, '%')
                                OR LOWER(t.bodyText)  LIKE CONCAT('%', :q, '%'))
                            AND (:attachOnly = FALSE OR t.hasAttachment = TRUE)
                            AND (:unreadOnly = FALSE OR t.seen = FALSE)
                            AND (:starredOnly = FALSE OR t.starred = TRUE)
                            AND (:fromDate IS NULL OR t.sentAt >= :fromDate)
                            AND (:toDate   IS NULL OR t.sentAt <= :toDate))
              AND (:boxId IS NULL OR m.boxId = :boxId)
            ORDER BY COALESCE(m.threadLastAt, m.sentAt) DESC, m.id DESC
        """)
    Page<MailMessage> search(@Param("q") String q,
                             @Param("attachOnly") boolean attachOnly,
                             @Param("unreadOnly") boolean unreadOnly,
                             @Param("starredOnly") boolean starredOnly,
                             @Param("account") String account,
                             @Param("fromDate") Long fromDate,
                             @Param("toDate") Long toDate,
                             @Param("boxId") Long boxId,
                             Pageable pageable);

    /** Xếp cả chuỗi vào hộp — thư trả lời sau cũng nằm cùng chỗ. */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("UPDATE MailMessage m SET m.boxId = :boxId WHERE m.threadKey IN :keys")
    int setBoxByThreadKeys(@Param("keys") List<String> keys, @Param("boxId") Long boxId);

    /** Đẩy cả chuỗi lên đầu danh sách sau khi vừa gửi một thư trong chuỗi đó. */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("UPDATE MailMessage m SET m.threadLastAt = :at WHERE m.threadKey = :key")
    int bumpThread(@Param("key") String key, @Param("at") Long at);

    /** Xoá hộp thì thư ở lại, chỉ mất liên kết. */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("UPDATE MailMessage m SET m.boxId = NULL WHERE m.boxId = :boxId")
    int clearBox(@Param("boxId") Long boxId);

    /** (boxId, số CHUỖI trong hộp) — đếm theo chuỗi cho khớp với danh sách. */
    @Query("""
            SELECT m.boxId, COUNT(DISTINCT COALESCE(m.threadKey, m.messageId))
            FROM MailMessage m
            WHERE m.boxId IS NOT NULL AND m.outgoing = FALSE
            GROUP BY m.boxId
        """)
    List<Object[]> countThreadsByBox();
}
