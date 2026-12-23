// src/main/java/vn/cungbay247/vmb/mail/service/MailSendService.java
package vn.cungbay247.vmb.mail.service;

import vn.cungbay247.tools.ToolsException;
import vn.cungbay247.vmb.mail.config.MailAccountsProperties;
import vn.cungbay247.vmb.mail.entity.MailAttachment;
import vn.cungbay247.vmb.mail.entity.MailMessage;
import vn.cungbay247.vmb.mail.entity.MailSignature;
import vn.cungbay247.vmb.mail.repository.MailAttachmentRepository;
import vn.cungbay247.vmb.mail.repository.MailMessageRepository;
import vn.cungbay247.vmb.mail.repository.MailSignatureRepository;
import vn.cungbay247.vmb.service.VmbStorageService;
import jakarta.mail.Message;
import jakarta.mail.Session;
import jakarta.mail.Transport;
import jakarta.mail.internet.*;
import jakarta.mail.util.ByteArrayDataSource;
import lombok.RequiredArgsConstructor;
import lombok.extern.log4j.Log4j2;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import jakarta.activation.DataHandler;
import java.io.IOException;
import java.util.*;

/**
 * Gửi thư qua SMTP của chính tài khoản đang dùng để nhận — cùng App Password,
 * không cần cấu hình thêm.
 *
 * Hai điểm đáng nhớ:
 *
 * 1. Message-ID do mình tự đặt chứ không để thư viện sinh lúc gửi. Gmail chép
 *    thư đã gửi vào thư mục Sent, vòng đồng bộ sẽ đọc lại nó; nhờ cùng
 *    Message-ID mà bản ghi cục bộ và bản Gmail trả về là MỘT, không nhân đôi.
 *
 * 2. Thư trả lời phải mang In-Reply-To và References thì Gmail bên kia mới xếp
 *    đúng chuỗi. Chuỗi phía mình cũng lấy luôn threadKey của thư gốc.
 */
@Service
@RequiredArgsConstructor
@Log4j2
public class MailSendService {

    private final MailAccountsProperties props;
    private final MailMessageRepository mailRepo;
    private final MailAttachmentRepository attachmentRepo;
    private final MailSignatureRepository signatureRepo;
    private final VmbStorageService storage;

    /** Message-ID tự đặt: ghi đè bước sinh ID mặc định của thư viện. */
    private static class FixedIdMessage extends MimeMessage {
        private final String id;

        FixedIdMessage(Session session, String id) {
            super(session);
            this.id = id;
        }

        @Override
        protected void updateMessageID() throws jakarta.mail.MessagingException {
            setHeader("Message-ID", id);
        }
    }

    @Transactional
    public MailMessage send(String accountEmail,
                            List<String> to, List<String> cc, List<String> bcc,
                            String subject, String html,
                            Long replyToId,
                            List<MultipartFile> files) {

        MailAccountsProperties.Account acc = pickAccount(accountEmail);
        List<InternetAddress> toAddr = parse(to);
        List<InternetAddress> ccAddr = parse(cc);
        List<InternetAddress> bccAddr = parse(bcc);
        if (toAddr.isEmpty() && ccAddr.isEmpty() && bccAddr.isEmpty()) {
            throw new ToolsException("Chưa có người nhận.");
        }

        MailMessage parent = replyToId == null ? null : mailRepo.findById(replyToId).orElse(null);
        String messageId = "<" + UUID.randomUUID() + "@" + domainOf(acc.getEmail()) + ">";
        String refs = referencesOf(parent);

        try {
            Session session = Session.getInstance(smtpProps(), null);
            MimeMessage msg = new FixedIdMessage(session, messageId);
            msg.setFrom(new InternetAddress(acc.getEmail(), displayName(acc), "UTF-8"));
            for (InternetAddress a : toAddr)  msg.addRecipient(Message.RecipientType.TO, a);
            for (InternetAddress a : ccAddr)  msg.addRecipient(Message.RecipientType.CC, a);
            for (InternetAddress a : bccAddr) msg.addRecipient(Message.RecipientType.BCC, a);
            msg.setSubject(subject == null ? "" : subject, "UTF-8");
            msg.setSentDate(new Date());

            if (parent != null && parent.getMessageId() != null) {
                msg.setHeader("In-Reply-To", parent.getMessageId());
                if (!refs.isBlank()) msg.setHeader("References", refs);
            }

            MimeMultipart mixed = new MimeMultipart("mixed");
            MimeBodyPart bodyPart = new MimeBodyPart();
            bodyPart.setContent(html == null ? "" : html, "text/html; charset=UTF-8");
            mixed.addBodyPart(bodyPart);

            List<MultipartFile> list = files == null ? List.of() : files;
            for (MultipartFile f : list) {
                if (f == null || f.isEmpty()) continue;
                MimeBodyPart part = new MimeBodyPart();
                String type = f.getContentType() == null ? "application/octet-stream" : f.getContentType();
                part.setDataHandler(new DataHandler(new ByteArrayDataSource(f.getBytes(), type)));
                part.setFileName(MimeUtility.encodeText(
                        Objects.requireNonNullElse(f.getOriginalFilename(), "file"), "UTF-8", null));
                mixed.addBodyPart(part);
            }

            msg.setContent(mixed);
            msg.saveChanges();

            Transport transport = session.getTransport("smtp");
            try {
                transport.connect(props.getSmtpHost(), props.getSmtpPort(),
                        acc.getEmail(), acc.getAppPassword());
                transport.sendMessage(msg, msg.getAllRecipients());
            } finally {
                try { transport.close(); } catch (Exception ignore) { }
            }

            return persist(acc, parent, messageId, refs, toAddr, ccAddr, bccAddr, subject, html, list);

        } catch (ToolsException e) {
            throw e;
        } catch (Exception e) {
            log.error("[VMB-MAIL] gửi thư thất bại từ {}", acc.getEmail(), e);
            throw new ToolsException("Gửi thư thất bại: " + rootMessage(e));
        }
    }

    // ── Chữ ký ───────────────────────────────────────────────────────

    @Transactional(readOnly = true)
    public String signatureOf(String accountEmail) {
        if (accountEmail == null || accountEmail.isBlank()) return "";
        return signatureRepo.findByAccountEmailIgnoreCase(accountEmail.trim())
                .map(MailSignature::getHtml).orElse("");
    }

    @Transactional
    public void saveSignature(String accountEmail, String html) {
        if (accountEmail == null || accountEmail.isBlank()) throw new ToolsException("Thiếu địa chỉ gửi.");
        MailSignature sig = signatureRepo.findByAccountEmailIgnoreCase(accountEmail.trim())
                .orElseGet(() -> MailSignature.builder().accountEmail(accountEmail.trim()).build());
        sig.setHtml(html);
        sig.setUpdatedAt(System.currentTimeMillis());
        signatureRepo.save(sig);
    }

    // ── Bên trong ────────────────────────────────────────────────────

    private MailMessage persist(MailAccountsProperties.Account acc, MailMessage parent,
                                String messageId, String refs,
                                List<InternetAddress> to, List<InternetAddress> cc,
                                List<InternetAddress> bcc,
                                String subject, String html, List<MultipartFile> files) throws IOException {

        long now = System.currentTimeMillis();
        boolean hasFiles = files.stream().anyMatch(f -> f != null && !f.isEmpty());

        MailMessage saved = mailRepo.save(MailMessage.builder()
                .accountLabel(acc.getLabel())
                .accountEmail(acc.getEmail())
                .messageId(messageId)
                .refIds(refs.isBlank() ? null : refs)
                .threadKey(parent != null ? parent.getThreadKey() : null)
                .threadLastAt(now)
                .outgoing(true)
                .fromName(displayName(acc))
                .fromEmail(acc.getEmail())
                .toList(join(to))
                .ccList(join(cc))
                .bccList(join(bcc))
                .subject(subject)
                .snippet(snippet(html))
                .bodyHtml(html)
                .sentAt(now)
                .fetchedAt(now)
                .seen(true)
                .hasAttachment(hasFiles)
                .build());

        // Thư mới chưa có chuỗi thì tự nó là gốc chuỗi
        if (saved.getThreadKey() == null) {
            saved.setThreadKey(MailThreadKey.run(saved.getId()));
            saved = mailRepo.save(saved);
        } else {
            mailRepo.bumpThread(saved.getThreadKey(), now);
        }

        for (MultipartFile f : files) {
            if (f == null || f.isEmpty()) continue;
            var stored = storage.store(f);
            attachmentRepo.save(MailAttachment.builder()
                    .mailId(saved.getId())
                    .fileName(stored.originalName())
                    .contentType(stored.contentType())
                    .sizeBytes(stored.size())
                    .storedName(stored.storedName())
                    .inlinePart(false)
                    .build());
        }
        return saved;
    }

    private MailAccountsProperties.Account pickAccount(String email) {
        List<MailAccountsProperties.Account> usable = props.usableAccounts();
        if (usable.isEmpty()) throw new ToolsException("Chưa cấu hình tài khoản gửi thư.");
        if (email == null || email.isBlank()) return usable.get(0);
        return usable.stream()
                .filter(a -> email.trim().equalsIgnoreCase(a.getEmail()))
                .findFirst()
                .orElseThrow(() -> new ToolsException("Địa chỉ gửi không có trong cấu hình."));
    }

    private Properties smtpProps() {
        Properties p = new Properties();
        p.put("mail.smtp.auth", "true");
        p.put("mail.smtp.starttls.enable", "true");
        p.put("mail.smtp.starttls.required", "true");
        p.put("mail.smtp.host", props.getSmtpHost());
        p.put("mail.smtp.port", String.valueOf(props.getSmtpPort()));
        p.put("mail.smtp.connectiontimeout", "20000");
        p.put("mail.smtp.timeout", "30000");
        p.put("mail.smtp.writetimeout", "30000");
        return p;
    }

    /** References của thư trả lời = References của thư gốc + Message-ID của nó. */
    private String referencesOf(MailMessage parent) {
        if (parent == null) return "";
        List<String> ids = new ArrayList<>(MailThreadKey.parseRefs(parent.getRefIds()));
        if (parent.getMessageId() != null && !ids.contains(parent.getMessageId())) {
            ids.add(parent.getMessageId());
        }
        return String.join(" ", ids);
    }

    private List<InternetAddress> parse(List<String> raw) {
        List<InternetAddress> out = new ArrayList<>();
        if (raw == null) return out;
        for (String s : raw) {
            if (s == null || s.isBlank()) continue;
            try {
                for (InternetAddress a : InternetAddress.parse(s.trim(), false)) out.add(a);
            } catch (Exception e) {
                throw new ToolsException("Địa chỉ không hợp lệ: " + s);
            }
        }
        return out;
    }

    private static String join(List<InternetAddress> list) {
        if (list == null || list.isEmpty()) return null;
        return list.stream().map(InternetAddress::toUnicodeString).reduce((a, b) -> a + ", " + b).orElse(null);
    }

    private static String displayName(MailAccountsProperties.Account acc) {
        return acc.getLabel() == null || acc.getLabel().isBlank() ? acc.getEmail() : acc.getLabel();
    }

    private static String domainOf(String email) {
        int at = email == null ? -1 : email.indexOf('@');
        return at > 0 ? email.substring(at + 1) : "localhost";
    }

    private static String snippet(String html) {
        if (html == null) return null;
        String text = html.replaceAll("(?is)<br\\s*/?>", " ")
                .replaceAll("(?is)<[^>]+>", " ")
                .replaceAll("&nbsp;", " ")
                .replaceAll("\\s+", " ")
                .trim();
        return text.length() > 300 ? text.substring(0, 300) : text;
    }

    private static String rootMessage(Throwable e) {
        Throwable t = e;
        while (t.getCause() != null) t = t.getCause();
        return t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage();
    }
}
