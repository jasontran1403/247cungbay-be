// src/main/java/vn/cungbay247/vmb/mail/dto/MailDtos.java
package vn.cungbay247.vmb.mail.dto;

import lombok.*;

import java.util.List;

/** DTO cho tab Mail. */
public class MailDtos {

    /** 1 dòng trong danh sách thư. */
    @Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
    public static class MailRow {
        private Long id;
        private String accountLabel;   // badge: "247cungbay" | "Kim Yến"
        private String accountEmail;
        private String fromName;       // có thể null → UI hiển thị email rút gọn
        private String fromEmail;
        private String subject;
        private String snippet;
        private Long sentAt;
        private boolean seen;
        private boolean starred;
        private boolean hasAttachment;
        private List<String> attachmentNames;
        /** Tổng số thư trong cùng chuỗi, kể cả thư này (1 = chưa ai trả lời). */
        private int threadCount;
        /** Hộp phân loại đang chứa chuỗi này; null = chưa xếp hộp nào. */
        private Long boxId;
        private String boxName;
    }

    /** Trang nội dung thư. */
    @Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
    public static class MailDetail {
        private Long id;
        private String accountLabel;
        private String accountEmail;
        private String fromName;
        private String fromEmail;
        private String toList;
        private String ccList;
        private String bccList;
        private String subject;
        private Long sentAt;
        private boolean seen;
        private boolean starred;
        private String bodyHtml;
        private String bodyText;
        private String encryption;
        private String security;
        private String authentication;
        private List<AttachmentRow> attachments;
        /** Cả chuỗi hội thoại, cũ → mới. Luôn chứa ít nhất chính thư đang mở. */
        private List<ThreadItem> thread;
        private Long boxId;
        private String boxName;
    }

    /** 1 thư trong chuỗi hội thoại. */
    @Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
    public static class ThreadItem {
        private Long id;
        private String fromName;
        private String fromEmail;
        private String toList;
        private String ccList;
        private Long sentAt;
        private boolean outgoing;
        /** Trạng thái lúc MỞ chuỗi — mở xong cả chuỗi mới bị đánh dấu đã đọc. */
        private boolean seen;
        private String bodyHtml;
        private String bodyText;
        private List<AttachmentRow> attachments;
    }

    @Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
    public static class AttachmentRow {
        private Long id;
        private String fileName;
        private String contentType;
        private Long sizeBytes;
        /** "/vmb-files/uuid.pdf" — dùng thẳng cho VmbFilePreviewModal. */
        private String url;
    }

    @Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
    public static class BlockedRow {
        private Long id;
        private String email;
        private String displayName;
        private Long blockedAt;
        private Integer removedCount;
        /** Số thư của địa chỉ này CÒN trong DB — chặn không xoá thư cũ. */
        private Long storedCount;
    }

    @Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
    public static class BlockRequest {
        private String email;
        private String displayName;
    }

    @Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
    public static class ReadRequest {
        private Boolean read;
    }

    @Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
    public static class StarRequest {
        private Boolean starred;
    }

    /** Thao tác hàng loạt trên các thư đang được chọn. */
    @Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
    public static class BulkRequest {
        private List<Long> ids;
        private Boolean read;
        private Boolean starred;
        /** Hộp đích khi xếp thư; để trống nghĩa là gỡ khỏi hộp. */
        private Long boxId;
    }

    /** Thân yêu cầu gửi thư — đi kèm phần "files" trong multipart. */
    @Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
    public static class SendRequest {
        /** Địa chỉ gửi; để trống thì lấy tài khoản đầu tiên trong cấu hình. */
        private String account;
        private List<String> to;
        private List<String> cc;
        private List<String> bcc;
        private String subject;
        private String html;
        /** Id thư đang trả lời; null nghĩa là thư mới. */
        private Long replyToId;
    }

    /** Payload đẩy qua WebSocket khi fetch được thư mới. */
    @Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
    public static class MailEvent {
        private String type;      // NEW_MAIL
        private int added;        // số thư mới của lần fetch này
        private long unread;      // tổng chưa đọc sau khi fetch
    }
}
