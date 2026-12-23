// src/main/java/vn/cungbay247/vmb/mail/service/MailSyncService.java
package vn.cungbay247.vmb.mail.service;

import vn.cungbay247.vmb.mail.config.MailAccountsProperties;
import vn.cungbay247.vmb.mail.dto.MailDtos;
import vn.cungbay247.vmb.mail.entity.MailAttachment;
import vn.cungbay247.vmb.mail.entity.MailFolderState;
import vn.cungbay247.vmb.mail.entity.MailMessage;
import vn.cungbay247.vmb.mail.repository.MailAttachmentRepository;
import vn.cungbay247.vmb.mail.repository.MailBlockedSenderRepository;
import vn.cungbay247.vmb.mail.repository.MailFolderStateRepository;
import vn.cungbay247.vmb.mail.repository.MailMessageRepository;
import vn.cungbay247.vmb.service.VmbStorageService;
import jakarta.annotation.PreDestroy;
import jakarta.mail.*;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeUtility;
import jakarta.mail.search.ComparisonTerm;
import jakarta.mail.search.ReceivedDateTerm;
import lombok.RequiredArgsConstructor;
import lombok.extern.log4j.Log4j2;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Kéo thư từ Gmail qua IMAP về database.
 *
 * ── Vì sao IMAP + App Password ─────────────────────────────────────────
 * Google đã tắt basic auth cho IMAP/POP/SMTP, nhưng App Password vẫn là
 * ngoại lệ được hỗ trợ (yêu cầu bật 2-Step Verification). So với Gmail API
 * OAuth2 thì không phải tạo project Google Cloud, không phải quản refresh
 * token — phù hợp khi chỉ đồng bộ vài hộp thư cố định của chính mình.
 * Nếu sau này tài khoản là Workspace và admin chặn App Password, chỉ cần
 * thay lớp này bằng bản gọi Gmail API, phần còn lại giữ nguyên.
 *
 * ── Chống trùng ───────────────────────────────────────────────────────
 * Mỗi vòng chỉ tìm thư có ngày nhận >= mốc mới nhất đã lưu của hộp đó
 * (lần đầu: {@code initial-days} ngày gần đây). IMAP search theo ngày chỉ
 * chính xác tới NGÀY nên vẫn có thư cũ lọt vào — chặn lần hai bằng unique
 * (account_email, message_id) và kiểm tra tồn tại trước khi ghi.
 *
 * ── Chặn rác ──────────────────────────────────────────────────────────
 * Địa chỉ nằm trong vmb_mail_blocked thì bỏ qua, KHÔNG ghi vào DB.
 */
@Service
@RequiredArgsConstructor
@Log4j2
public class MailSyncService {

    private final MailAccountsProperties props;
    private final MailMessageRepository mailRepo;
    private final MailAttachmentRepository attachmentRepo;
    private final MailBlockedSenderRepository blockedRepo;
    private final MailFolderStateRepository folderStateRepo;
    private final VmbStorageService storage;
    private final MailService mailService;
    private final SimpMessagingTemplate ws;

    /** Chặn 2 vòng fetch chồng nhau khi hộp thư lớn / mạng chậm. */
    private final AtomicBoolean running = new AtomicBoolean(false);

    private volatile long runningSince = 0L;
    private long lockSeq = 0L;

    /**
     * Quá mốc này mà lượt trước chưa trả khoá thì coi như nó treo ở một lệnh
     * IMAP không bao giờ trả lời. Giữ nguyên khoá nghĩa là hộp thư đứng im
     * tới khi khởi động lại máy chủ, nên thu hồi khoá, đóng kết nối cũ rồi
     * cho lượt mới chạy. Lượt treo tỉnh dậy sẽ thấy số hiệu khoá đã khác và
     * không chạm vào khoá nữa.
     */
    private static final long STUCK_AFTER_MS = 150_000L;

    /** Quét hộp Đã gửi mỗi bấy nhiêu vòng nền, các vòng còn lại chỉ cần INBOX. */
    private static final int SENT_EVERY = 5;

    private final java.util.concurrent.atomic.AtomicLong roundNo =
            new java.util.concurrent.atomic.AtomicLong();

    /** Chỉ cảnh báo thiếu cấu hình 1 lần, không spam log mỗi phút. */
    private final AtomicBoolean warnedNoAccount = new AtomicBoolean(false);
    private final AtomicBoolean warnedSkipped = new AtomicBoolean(false);
    private final AtomicBoolean firstRound = new AtomicBoolean(true);

    /** Luồng vá dữ liệu cũ — chỉ cho phép một lượt chạy. */
    private final AtomicBoolean backfilling = new AtomicBoolean(false);

    /** Tiến độ lượt vá đang chạy, cho GET /backfill/status. */
    private volatile String bfFolder = "";
    private volatile int bfScanned = 0;
    private volatile int bfTotal = 0;
    private volatile int bfAdded = 0;
    private volatile int bfUpdated = 0;

    private final Map<String, Conn> conns = new ConcurrentHashMap<>();
    private final Map<String, String> sentFolderNames = new ConcurrentHashMap<>();
    private final Map<String, Folder> openFolders = new ConcurrentHashMap<>();

    private static final Pattern SPF    = Pattern.compile("spf=(\\w+)",   Pattern.CASE_INSENSITIVE);
    private static final Pattern DKIM   = Pattern.compile("dkim=(\\w+)",  Pattern.CASE_INSENSITIVE);
    private static final Pattern DMARC  = Pattern.compile("dmarc=(\\w+)", Pattern.CASE_INSENSITIVE);
    private static final Pattern TLS    = Pattern.compile("\\(version=([^\\s;)]+)\\s+cipher=([^\\s;)]+)",
            Pattern.CASE_INSENSITIVE);

    @org.springframework.context.event.EventListener(ApplicationReadyEvent.class)
    public void logConfigAtStartup() {
        if (!props.isEnabled()) {
            return;
        }
        List<MailAccountsProperties.Account> all = props.getAccounts();
        if (all == null || all.isEmpty()) {
            return;
        }

        if (props.hasUsableAccount()) {
            Thread t = new Thread(() -> warmUp(false), "vmb-mail-warmup");
            t.setDaemon(true);
            t.start();
        }
    }

    @Scheduled(fixedDelayString = "${tools.vmb.mail.fetch-interval-ms:15000}", initialDelay = 15_000L)
    public void scheduled() {
        if (!props.isEnabled()) return;
        if (noUsableAccount()) return;
        // Đêm không ai dùng, không cần gõ cửa Gmail mỗi 15 giây. Bấm "Lấy thư
        // mới" trên UI vẫn chạy bình thường vì đó là đường /sync thủ công.
        if (props.inQuietHours()) return;
        try {
            // Hộp Đã gửi chỉ cần cho đủ chuỗi hội thoại, không phải thư đến,
            // nên mỗi 5 vòng mới ghé một lần. Vòng 15 giây vì thế chỉ còn đúng
            // một lệnh UID FETCH trên INBOX.
            syncAll(roundNo.getAndIncrement() % SENT_EVERY == 0);
        } catch (Exception e) {
            log.warn("[VMB-MAIL] Vòng đồng bộ lỗi: {}", e.getMessage());
        }
    }

    /** Có ít nhất 1 hộp đủ email + app password hay không. */
    public boolean isConfigured() {
        return props.hasUsableAccount();
    }

    private boolean noUsableAccount() {
        if (props.hasUsableAccount()) {
            warnedNoAccount.set(false);
            return false;
        }
        if (warnedNoAccount.compareAndSet(false, true)) {
            log.warn("[VMB-MAIL] Chưa hộp thư nào có đủ email + app password — không mở IMAP, "
                    + "không truy vấn DB. Điền tools.vmb.mail.accounts[].app-password rồi khởi động lại.");
        }
        return true;
    }

    /**
     * @return 0 nếu lượt khác đang chạy; khác 0 là số hiệu khoá, trả lại bằng
     *         {@link #release(long)}.
     */
    private long acquire(String who) {
        long token;
        long held;
        synchronized (this) {
            long now = System.currentTimeMillis();
            if (running.compareAndSet(false, true)) {
                runningSince = now;
                return ++lockSeq;
            }
            held = now - runningSince;
            if (held < STUCK_AFTER_MS) return 0L;
            runningSince = now;
            token = ++lockSeq;
        }
        dropAllStores();
        return token;
    }

    private synchronized void release(long token) {
        if (token != lockSeq) return;   // lượt bị thu hồi khoá thì không trả nữa
        running.set(false);
        runningSince = 0L;
    }

    /**
     * Quên hết kết nối đang nhớ. Lệnh đóng gửi lên Gmail có thể nằm chờ hết
     * timeout — mà đây lại đúng là lúc nghi kết nối đã chết — nên gỡ khỏi bản
     * đồ ngay rồi đóng ở luồng nền, lượt mới không phải đợi.
     */
    private void dropAllStores() {
        List<Conn> dead = new ArrayList<>();
        for (String email : new ArrayList<>(conns.keySet())) {
            Conn c = conns.remove(email);
            if (c != null) dead.add(c);
            String prefix = email + "\u0000";
            for (String key : new ArrayList<>(openFolders.keySet())) {
                if (key.startsWith(prefix)) openFolders.remove(key);
            }
        }
        if (dead.isEmpty()) return;
        Thread t = new Thread(() -> dead.forEach(this::closeQuietly), "vmb-mail-drop");
        t.setDaemon(true);
        t.start();
    }

    /** @return số thư mới đã lưu. */
    public int syncAll() {
        return syncAll(true);
    }

    /** Kết quả một lượt đồng bộ: ran=false nghĩa là lượt trước còn đang chạy. */
    public record SyncResult(boolean ran, int added) { }

    public SyncResult sync(boolean withSent) {
        if (noUsableAccount()) return new SyncResult(true, 0);
        long token = acquire("thủ công");
        if (token == 0L) return new SyncResult(false, 0);
        try {
            return new SyncResult(true, syncLocked(withSent));
        } finally {
            release(token);
        }
    }

    /**
     * @param withSent có quét hộp Đã gửi hay không. Nút "Lấy thư mới" chỉ cần
     *                 INBOX nên bỏ qua, vòng nền mỗi phút vẫn quét đủ cả hai.
     * @return số thư mới đã lưu.
     */
    public int syncAll(boolean withSent) {
        if (noUsableAccount()) return 0;
        long token = acquire("nền");
        if (token == 0L) {
            return 0;
        }
        try {
            return syncLocked(withSent);
        } finally {
            release(token);
        }
    }

    /** Thân một lượt đồng bộ, gọi khi đã cầm khoá. */
    private int syncLocked(boolean withSent) {
        warnSkippedOnce();
        boolean verbose = firstRound.compareAndSet(true, false);
        long t0 = System.currentTimeMillis();

        Set<String> blocked = new HashSet<>();
        blockedRepo.findAll().forEach(b -> blocked.add(b.getEmail().toLowerCase(Locale.ROOT)));

        List<MailAccountsProperties.Account> accounts = props.usableAccounts();
        int added = accounts.size() > 1
                ? syncParallel(accounts, blocked, verbose, withSent)
                : syncSerial(accounts, blocked, verbose, withSent);

        if (added > 0) {
            mailService.regroupThreads();
            // Badge đếm theo CHUỖI, giống hệt số dòng in đậm ngoài danh sách.
            long unread = mailRepo.countUnreadThreads();
            ws.convertAndSend("/topic/vmb/mail", MailDtos.MailEvent.builder()
                    .type("NEW_MAIL").added(added).unread(unread).build());
        }
        long took = System.currentTimeMillis() - t0;

        return added;
    }

    private int syncSerial(List<MailAccountsProperties.Account> accounts, Set<String> blocked,
                           boolean verbose, boolean withSent) {
        int added = 0;
        for (MailAccountsProperties.Account acc : accounts) {
            added += syncOneSafely(acc, blocked, verbose, withSent);
        }
        return added;
    }

    /**
     * Mỗi hộp thư là một kết nối IMAP riêng, chờ mạng là chính, nên chạy song
     * song thì tổng thời gian bằng hộp chậm nhất thay vì cộng dồn.
     */
    private int syncParallel(List<MailAccountsProperties.Account> accounts, Set<String> blocked,
                             boolean verbose, boolean withSent) {
        ExecutorService pool = Executors.newFixedThreadPool(accounts.size(), r -> {
            Thread t = new Thread(r, "vmb-mail-sync");
            t.setDaemon(true);
            return t;
        });
        try {
            List<Future<Integer>> futures = new ArrayList<>();
            for (MailAccountsProperties.Account acc : accounts) {
                futures.add(pool.submit(() -> syncOneSafely(acc, blocked, verbose, withSent)));
            }
            int added = 0;
            for (Future<Integer> f : futures) {
                try {
                    added += f.get();
                } catch (Exception e) {
                    log.error("[VMB-MAIL] Lỗi đồng bộ song song: {}", e.toString());
                }
            }
            return added;
        } finally {
            pool.shutdown();
        }
    }

    private int syncOneSafely(MailAccountsProperties.Account acc, Set<String> blocked,
                              boolean verbose, boolean withSent) {
        try {
            return syncAccount(acc, blocked, verbose, withSent);
        } catch (Exception e) {
            log.error("[VMB-MAIL] Lỗi đồng bộ hộp {}: {}", acc.getEmail(), e.toString());
            return 0;
        }
    }

    private void warnSkippedOnce() {
        if (!warnedSkipped.compareAndSet(false, true)) return;
        List<String> skipped = props.unusableLabels();
    }

    /**
     * Kết nối cũ được dùng thẳng, không NOOP kiểm tra trước: một lệnh thừa là
     * thêm một vòng mạng tới Gmail. Nếu kết nối đã chết thì lệnh thật sẽ ném
     * lỗi, lúc đó mới bỏ kết nối và đăng nhập lại rồi chạy lại một lần.
     */
    private int syncAccount(MailAccountsProperties.Account acc, Set<String> blocked,
                            boolean verbose, boolean withSent) throws Exception {
        try {
            return syncAccountOnce(acc, blocked, verbose, withSent, false);
        } catch (Exception e) {
            dropStore(acc.getEmail());
            log.error("[VMB-MAIL] {} — kết nối cũ không dùng được ({}), đăng nhập lại.",
                    acc.getEmail(), e.toString());
            return syncAccountOnce(acc, blocked, verbose, withSent, true);
        }
    }

    private int syncAccountOnce(MailAccountsProperties.Account acc, Set<String> blocked,
                                boolean verbose, boolean withSent, boolean verify) throws Exception {
        int added = 0;
        long t0 = System.currentTimeMillis();
        Store store = storeFor(acc, false, verify);
        long tConnected = System.currentTimeMillis();

        Folder inbox = folderFor(store, acc, "INBOX");
        if (inbox != null) added += syncFolder(acc, inbox, false, blocked, verbose);
        long tInbox = System.currentTimeMillis();

        long tSent = tInbox;
        if (withSent) {
            String sentName = sentFolderName(store, acc);
            if (sentName != null) {
                Folder sent = folderFor(store, acc, sentName);
                if (sent != null) added += syncFolder(acc, sent, true, blocked, verbose);
            }
            tSent = System.currentTimeMillis();
        }

        return added;
    }

    /**
     * Folder được SELECT một lần rồi giữ mở. SELECT trên hộp thư lớn của Gmail
     * tốn hàng trăm ms, mà vòng sau cũng chỉ cần đúng một lệnh UID FETCH.
     * Folder chết thì mở lại ở vòng kế tiếp.
     */
    private Folder folderFor(Store store, MailAccountsProperties.Account acc, String name) {
        return folderFor(store, acc, name, false);
    }

    /**
     * @param verify có gọi isOpen() hay không. isOpen() của JavaMail gửi NOOP
     *               lên server nên tốn trọn một vòng mạng; vòng đồng bộ dùng
     *               thẳng folder đang nhớ, hỏng thì lệnh thật sẽ ném lỗi và
     *               {@link #syncAccount} đăng nhập lại.
     */
    private Folder folderFor(Store store, MailAccountsProperties.Account acc, String name,
                             boolean verify) {
        String key = acc.getEmail() + "\u0000" + name;
        Folder cached = openFolders.get(key);
        if (cached != null) {
            if (!verify) return cached;
            try {
                if (cached.isOpen()) return cached;
            } catch (Exception ignore) { }
            closeQuietly(openFolders.remove(key));
        }
        try {
            Folder f = store.getFolder(name);
            if (f == null || !f.exists()) return null;
            long t0 = System.currentTimeMillis();
            f.open(Folder.READ_ONLY);
            openFolders.put(key, f);

            return f;
        } catch (Exception e) {
            log.error("[VMB-MAIL] Không mở được folder {} của {}: {}", name, acc.getEmail(), e.getMessage());
            return null;
        }
    }

    private void closeFolders(String email) {
        String prefix = email + "\u0000";
        for (String key : new ArrayList<>(openFolders.keySet())) {
            if (key.startsWith(prefix)) closeQuietly(openFolders.remove(key));
        }
    }

    private void closeQuietly(Folder f) {
        if (f == null) return;
        try { if (f.isOpen()) f.close(false); } catch (Exception ignore) { }
    }

    /**
     * Kết nối IMAP dùng chung giữa các vòng. Bắt tay TLS + LOGIN vào Gmail
     * mất vài giây, nên mở một lần rồi giữ lại; chết thì mở lại.
     *
     * @param allowRefresh cho phép thay kết nối đã quá tuổi bằng kết nối mới.
     *                     Chỉ luồng nền bật cờ này — lần bấm "Lấy thư mới"
     *                     luôn dùng kết nối đang có nên không phải chờ đăng nhập.
     */
    private Store storeFor(MailAccountsProperties.Account acc, boolean allowRefresh)
            throws MessagingException {
        return storeFor(acc, allowRefresh, true);
    }

    /**
     * @param verify có gọi isConnected() hay không. isConnected() của JavaMail
     *               gửi NOOP lên server nên tốn trọn một vòng mạng; vòng đồng
     *               bộ thường bỏ qua và chấp nhận thử lại khi kết nối chết.
     */
    private Store storeFor(MailAccountsProperties.Account acc, boolean allowRefresh, boolean verify)
            throws MessagingException {
        Conn cached = conns.get(acc.getEmail());
        long age = cached == null ? 0L : System.currentTimeMillis() - cached.since;
        boolean aging = cached != null && allowRefresh && age > props.getConnectionMaxAgeMs();

        if (cached != null && !aging) {
            if (!verify) return cached.store;
            try {
                if (cached.store.isConnected()) return cached.store;
            } catch (Exception ignore) { }
        }

        // Folder đang nhớ thuộc về kết nối cũ. Bỏ quên chúng ở đây là vòng sau
        // gọi isOpen() trên một Folder đã chết — lệnh đó gửi NOOP lên Gmail và
        // nằm chờ hết `mail.imaps.timeout`, đủ để cả lượt đồng bộ treo hàng phút.
        closeFolders(acc.getEmail());
        Store fresh = openStore(acc);
        closeQuietly(conns.put(acc.getEmail(), new Conn(fresh)));
        return fresh;
    }

    private Store openStore(MailAccountsProperties.Account acc) throws MessagingException {
        Properties p = new Properties();
        p.put("mail.store.protocol", "imaps");
        p.put("mail.imaps.host", props.getHost());
        p.put("mail.imaps.port", String.valueOf(props.getPort()));
        p.put("mail.imaps.ssl.enable", "true");
        p.put("mail.imaps.connectiontimeout", "15000");
        p.put("mail.imaps.timeout", "25000");
        p.put("mail.imaps.partialfetch", "false");

        long t0 = System.currentTimeMillis();
        Store store = Session.getInstance(p).getStore("imaps");
        store.connect(props.getHost(), acc.getEmail(), acc.getAppPassword());

        return store;
    }

    /**
     * Mở sẵn kết nối ngay khi service khởi động, ở luồng nền, và soi lại mỗi
     * 4 phút: kết nối chết thì mở lại, gần hết tuổi thì đăng nhập lại trước.
     * Nhờ vậy lần bấm "Lấy thư mới" chỉ còn phần quét thư.
     */
    private void warmUp(boolean allowRefresh) {
        for (MailAccountsProperties.Account acc : props.usableAccounts()) {
            try {
                Store store = storeFor(acc, allowRefresh);
                folderFor(store, acc, "INBOX", true);
                String sentName = sentFolderName(store, acc);
                if (sentName != null) folderFor(store, acc, sentName, true);
            } catch (Exception e) {
                log.error("[VMB-MAIL] Chưa mở được kết nối tới {}: {}", acc.getEmail(), e.getMessage());
            }
        }
    }

    @Scheduled(fixedDelay = 240_000L, initialDelay = 240_000L)
    public void keepAlive() {
        if (!props.isEnabled() || !props.hasUsableAccount()) return;
        if (props.inQuietHours()) return;
        long token = acquire("giữ kết nối");
        if (token == 0L) return;
        try {
            warmUp(true);
        } finally {
            release(token);
        }
    }

    private void dropStore(String email) {
        closeFolders(email);
        closeQuietly(conns.remove(email));
    }

    private void closeQuietly(Conn c) {
        if (c == null) return;
        try { c.store.close(); } catch (Exception ignore) { }
    }

    @PreDestroy
    public void closeStores() {
        new ArrayList<>(conns.keySet()).forEach(this::dropStore);
    }

    private static final class Conn {
        private final Store store;
        private final long since;

        private Conn(Store store) {
            this.store = store;
            this.since = System.currentTimeMillis();
        }
    }

    /** Tên hộp Đã gửi được nhớ lại, khỏi dò 6 lần LIST mỗi vòng. */
    private String sentFolderName(Store store, MailAccountsProperties.Account acc) {
        String cached = sentFolderNames.get(acc.getEmail());
        if (cached != null) return cached;
        Folder found = findSentFolder(store);
        if (found == null) return null;
        String name = found.getFullName();
        sentFolderNames.put(acc.getEmail(), name);
        return name;
    }

    private int syncFolder(MailAccountsProperties.Account acc, Folder folder, boolean outgoing,
                           Set<String> blocked, boolean verbose) throws Exception {
        int added = 0;
        String folderName = folder.getFullName();
        UIDFolder uf = (folder instanceof UIDFolder u) ? u : null;
        long validity = uf != null ? uf.getUIDValidity() : 0L;

        MailFolderState state = folderStateRepo
                .findByAccountEmailAndFolderName(acc.getEmail(), folderName)
                .orElse(null);

        boolean byUid = uf != null && state != null
                && state.getLastUid() != null
                && state.getUidValidity() != null
                && state.getUidValidity() == validity;

        // getMessageCount() trên folder đang mở cũng là một lệnh NOOP lên
        // server, chỉ gọi khi thật sự cần tới con số đó.
        int total = (byUid && !verbose) ? -1 : folder.getMessageCount();

        Message[] msgs;
        long sinceMs = 0L;
        long lastUid = byUid ? state.getLastUid() : 0L;

        if (byUid) {
            Message[] raw = uf.getMessagesByUID(lastUid + 1, UIDFolder.LASTUID);
            List<Message> keep = new ArrayList<>();
            for (Message m : raw) {
                if (uf.getUID(m) > lastUid) keep.add(m);
            }
            msgs = keep.toArray(new Message[0]);

        } else {
            Long maxSent = mailRepo.maxSentAt(acc.getEmail(), outgoing);
            sinceMs = maxSent != null
                    ? maxSent - 60_000L
                    : System.currentTimeMillis() - props.getInitialDays() * 86_400_000L;
            msgs = folder.search(new ReceivedDateTerm(ComparisonTerm.GE, new Date(sinceMs)));

        }

        if (msgs.length > 0) prefetch(folder, msgs);

        long maxUid = lastUid;
        for (Message msg : msgs) {
            try {
                if (saveOrUpdate(acc, msg, blocked, sinceMs, outgoing, false) == 1) added++;
            } catch (Exception e) {
                log.error("[VMB-MAIL] Bỏ qua 1 thư của {}: {}", acc.getEmail(), e.toString());
            }
            if (uf != null) {
                try {
                    maxUid = Math.max(maxUid, uf.getUID(msg));
                } catch (Exception ignore) { }
            }
        }

        if (uf != null) {
            if (!byUid && msgs.length == 0 && total > 0) {
                try {
                    maxUid = Math.max(maxUid, uf.getUID(folder.getMessage(total)));
                } catch (Exception ignore) { }
            }
            saveFolderState(state, acc.getEmail(), folderName, validity, maxUid);
        }

        return added;
    }

    private void saveFolderState(MailFolderState state, String accountEmail, String folderName,
                                 long validity, long lastUid) {
        MailFolderState entity = state != null ? state : MailFolderState.builder()
                .accountEmail(accountEmail)
                .folderName(folderName)
                .build();
        entity.setUidValidity(validity);
        entity.setLastUid(lastUid);
        entity.setUpdatedAt(System.currentTimeMillis());
        folderStateRepo.save(entity);
    }

    private static void prefetch(Folder folder, Message[] msgs) {
        try {
            FetchProfile fp = new FetchProfile();
            fp.add(FetchProfile.Item.ENVELOPE);
            fp.add(UIDFolder.FetchProfileItem.UID);
            fp.add("Message-ID");
            fp.add("References");
            fp.add("In-Reply-To");
            fp.add("Content-ID");
            fp.add("Authentication-Results");
            fp.add("Received");
            folder.fetch(msgs, fp);
        } catch (Exception ignore) { }
    }

    private Folder findSentFolder(Store store) {
        String[] names = {
                "[Gmail]/Sent Mail", "[Gmail]/Thư đã gửi", "[Gmail]/Thư Đã Gửi",
                "Sent Mail", "Sent", "Sent Items",
        };
        for (String n : names) {
            try {
                Folder f = store.getFolder(n);
                if (f != null && f.exists()) return f;
            } catch (Exception ignore) { }
        }
        try {
            for (Folder f : store.getDefaultFolder().list("*")) {
                String n = f.getFullName().toLowerCase(Locale.ROOT);
                if (n.contains("sent") || n.contains("đã gửi")) return f;
            }
        } catch (Exception ignore) { }
        return null;
    }

    /**
     * Ghi thư vào DB.
     *
     * @param repair thư đã có trong DB thì ghi đè nội dung thay vì bỏ qua —
     *               dùng khi vá dữ liệu cũ (thiếu thread_key, chưa đổi cid:).
     *               Trạng thái đã đọc và gắn sao được giữ nguyên.
     * @return 0 bỏ qua · 1 thư mới · 2 đã cập nhật thư cũ.
     */
    private int saveOrUpdate(MailAccountsProperties.Account acc, Message msg, Set<String> blocked,
                             long sinceMs, boolean outgoing, boolean repair) throws Exception {
        String messageId = firstHeader(msg, "Message-ID");
        if (messageId == null || messageId.isBlank()) {
            // Không có Message-ID (hiếm) → tự dựng khóa từ ngày + subject.
            messageId = "no-id:" + sentMillis(msg) + ":" + Objects.toString(msg.getSubject(), "");
        }
        if (messageId.length() > 500) messageId = messageId.substring(0, 500);

        MailMessage existing = mailRepo
                .findByAccountEmailAndMessageId(acc.getEmail(), messageId)
                .orElse(null);
        if (existing != null && !repair) return 0;
        if (existing != null && !needsRepair(existing)) return 0;

        Address[] fromArr = msg.getFrom();
        InternetAddress from = (fromArr != null && fromArr.length > 0 && fromArr[0] instanceof InternetAddress ia)
                ? ia : null;
        String fromEmail = from != null && from.getAddress() != null
                ? from.getAddress().toLowerCase(Locale.ROOT) : "unknown";
        if (!outgoing && blocked.contains(fromEmail)) return 0;

        long sentAt = sentMillis(msg);
        if (sinceMs > 0 && sentAt < sinceMs - 86_400_000L) return 0;   // IMAP trả dư ngày biên

        String fromName = from != null ? decode(from.getPersonal()) : null;

        Body body = new Body();
        extract(msg, body);

        for (Attach a : body.attachments) {
            a.stored = storage.storeBytes(a.bytes, a.fileName, a.contentType);
        }

        String html = truncate(rewriteCids(body.html.toString(), body.attachments),
                props.getMaxBodyChars());
        String text = truncate(body.text.toString(), props.getMaxBodyChars());
        boolean hasRealAttachment = body.attachments.stream().anyMatch(a -> !a.inline);

        MailMessage entity = existing != null ? existing : MailMessage.builder()
                .accountEmail(acc.getEmail())
                .messageId(messageId)
                .seen(outgoing)
                .build();

        entity.setAccountLabel(acc.getLabel() != null ? acc.getLabel() : acc.getEmail());
        entity.setFromName(fromName);
        entity.setFromEmail(fromEmail);
        entity.setToList(addresses(msg.getRecipients(Message.RecipientType.TO)));
        entity.setCcList(addresses(msg.getRecipients(Message.RecipientType.CC)));
        entity.setBccList(addresses(msg.getRecipients(Message.RecipientType.BCC)));
        entity.setSubject(truncate(decode(msg.getSubject()), 1000));
        entity.setSnippet(snippetOf(text, html));
        entity.setBodyHtml(html.isBlank() ? null : html);
        entity.setBodyText(text.isBlank() ? null : text);
        entity.setSentAt(sentAt);
        entity.setFetchedAt(System.currentTimeMillis());
        entity.setOutgoing(outgoing);
        entity.setRefIds(refIdsOf(msg));
        entity.setThreadKey(threadKeyOf(msg, messageId));
        entity.setHasAttachment(hasRealAttachment);
        entity.setEncryption(encryptionOf(msg));
        entity.setSecurity(securityOf(msg));
        entity.setAuthentication(authenticationOf(msg));

        if (existing != null) {
            // deleteAll() tự mở transaction của nó; câu deleteBy… dẫn xuất thì không,
            // mà luồng vá không nằm trong transaction nào.
            List<MailAttachment> old = attachmentRepo.findByMailIdIn(List.of(existing.getId()));
            for (MailAttachment a : old) storage.delete(a.getStoredName());
            attachmentRepo.deleteAll(old);
        }

        MailMessage saved = mailRepo.save(entity);

        for (Attach a : body.attachments) {
            attachmentRepo.save(MailAttachment.builder()
                    .mailId(saved.getId())
                    .fileName(a.fileName)
                    .contentType(a.contentType)
                    .sizeBytes((long) a.bytes.length)
                    .storedName(a.stored.storedName())
                    .contentId(a.contentId)
                    .inlinePart(a.inline)
                    .build());
        }
        return existing != null ? 2 : 1;
    }

    /** Thư cũ thiếu chuỗi hội thoại hoặc còn cid: chưa đổi thì mới cần tải lại. */
    private static boolean needsRepair(MailMessage m) {
        if (m.getThreadKey() == null || m.getThreadKey().isBlank()) return true;
        if (m.getRefIds() == null) return true;
        String html = m.getBodyHtml();
        return html != null && html.contains("cid:");
    }

    /**
     * Vá dữ liệu cũ: kéo lại {@code days} ngày gần nhất của cả INBOX và hộp
     * Đã gửi, ghi đè những thư còn thiếu dữ liệu. Tải lại thân thư và đính
     * kèm nên mỗi thư tốn khoảng một giây — chạy ở luồng nền, xong thì đẩy
     * BACKFILL_DONE qua WebSocket để UI tự nạp lại.
     *
     * @return {@code started} = đã khởi động hay chưa.
     */
    public Map<String, Object> backfill(int days) {
        Map<String, Object> res = new LinkedHashMap<>();
        if (noUsableAccount()) {
            res.put("started", false);
            return res;
        }
        if (!backfilling.compareAndSet(false, true)) {
            res.put("started", false);
            res.put("busy", true);
            return res;
        }
        Thread t = new Thread(() -> {
            try {
                runBackfill(days);
            } catch (Exception e) {
                log.error("[VMB-MAIL] Vá dữ liệu lỗi: {}", e.toString());
            } finally {
                backfilling.set(false);
            }
        }, "vmb-mail-backfill");
        t.setDaemon(true);
        t.start();

        res.put("started", true);
        return res;
    }

    private void runBackfill(int days) {
        // Giữ luôn lượt đồng bộ suốt quá trình vá: hai luồng dùng chung
        // Folder đang mở nên không được chạy chồng nhau.
        long token = 0L;
        for (int i = 0; i < 60 && token == 0L; i++) {
            token = acquire("vá dữ liệu");
            if (token == 0L) {
                try {
                    Thread.sleep(1000L);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        }
        if (token == 0L) {
            log.error("[VMB-MAIL] Vòng đồng bộ bận quá lâu, bỏ lượt vá.");
            return;
        }

        int added = 0;
        int updated = 0;
        bfAdded = 0;
        bfUpdated = 0;
        long t0 = System.currentTimeMillis();
        try {
            Set<String> blocked = new HashSet<>();
            blockedRepo.findAll().forEach(b -> blocked.add(b.getEmail().toLowerCase(Locale.ROOT)));
            long since = System.currentTimeMillis() - Math.max(1, days) * 86_400_000L;

            for (MailAccountsProperties.Account acc : props.usableAccounts()) {
                try {
                    Store store = storeFor(acc, false);

                    int[] in = backfillFolder(acc, folderFor(store, acc, "INBOX"), false, blocked, since);
                    added += in[0];
                    updated += in[1];

                    String sentName = sentFolderName(store, acc);
                    if (sentName != null) {
                        int[] out = backfillFolder(acc, folderFor(store, acc, sentName), true, blocked, since);
                        added += out[0];
                        updated += out[1];
                    }
                } catch (Exception e) {
                    dropStore(acc.getEmail());
                    log.error("[VMB-MAIL] Vá dữ liệu hộp {} lỗi: {}", acc.getEmail(), e.toString());
                }
            }
        } finally {
            release(token);
        }

        mailService.regroupThreads();
        bfAdded = added;
        bfUpdated = updated;
        long unread = mailRepo.countUnreadThreads();

        ws.convertAndSend("/topic/vmb/mail", MailDtos.MailEvent.builder()
                .type("BACKFILL_DONE").added(added).unread(unread).build());
    }

    private int[] backfillFolder(MailAccountsProperties.Account acc, Folder folder, boolean outgoing,
                                 Set<String> blocked, long since) throws Exception {
        if (folder == null) return new int[]{0, 0};

        bfFolder = folder.getFullName();
        bfScanned = 0;
        bfTotal = 0;

        Message[] msgs = folder.search(new ReceivedDateTerm(ComparisonTerm.GE, new Date(since)));
        bfTotal = msgs.length;

        if (msgs.length > 0) prefetch(folder, msgs);

        int added = 0;
        int updated = 0;
        for (Message msg : msgs) {
            try {
                int r = saveOrUpdate(acc, msg, blocked, 0L, outgoing, true);
                if (r == 1) added++;
                else if (r == 2) updated++;
            } catch (Exception e) {
                log.error("[VMB-MAIL] Vá bỏ qua 1 thư của {}: {}", acc.getEmail(), e.toString());
            }
            bfScanned++;
            bfAdded = added;
            bfUpdated = updated;

        }

        return new int[]{added, updated};
    }

    /** Tiến độ lượt vá cho UI hỏi mỗi vài giây. */
    public Map<String, Object> backfillStatus() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("running", backfilling.get());
        m.put("folder", bfFolder);
        m.put("scanned", bfScanned);
        m.put("total", bfTotal);
        m.put("added", bfAdded);
        m.put("updated", bfUpdated);
        return m;
    }

    private static String threadKeyOf(Message msg, String messageId) {
        return MailThreadKey.provisional(messageId);
    }

    /**
     * Gom Message-ID của chuỗi trả lời. Thư không trả lời ai thì lưu chuỗi
     * rỗng chứ không để null — null là dấu hiệu bản ghi cũ cần vá lại.
     */
    private static String refIdsOf(Message msg) {
        List<String> ids = new ArrayList<>();
        for (String header : new String[] { "References", "In-Reply-To" }) {
            try {
                String[] raw = msg.getHeader(header);
                if (raw == null) continue;
                for (String one : raw) {
                    for (String id : MailThreadKey.parseRefs(one)) {
                        if (!ids.contains(id)) ids.add(id);
                    }
                }
            } catch (Exception ignore) { }
        }
        String joined = MailThreadKey.joinRefs(ids);
        return joined == null ? "" : joined;
    }

    private static String cut(String s, int max) {
        if (s == null) return null;
        return s.length() <= max ? s : s.substring(0, max);
    }

    private static String rewriteCids(String html, List<Attach> atts) {
        if (html == null || html.isBlank()) return html == null ? "" : html;
        String out = html;
        for (Attach a : atts) {
            if (a.contentId == null || a.contentId.isBlank() || a.stored == null) continue;
            String token = "cid:" + a.contentId;
            if (out.contains(token)) {
                out = out.replace(token, "/vmb-files/" + a.stored.storedName());
                a.inline = true;
            }
        }

        return out;
    }

    // ── Bóc nội dung ───────────────────────────────────────────────

    private static class Attach {
        String fileName; String contentType; byte[] bytes;
        String contentId; boolean inline;
        VmbStorageService.Stored stored;
    }

    private static class Body {
        final StringBuilder html = new StringBuilder();
        final StringBuilder text = new StringBuilder();
        final List<Attach> attachments = new ArrayList<>();
    }

    /** Duyệt đệ quy multipart: gom text/html, text/plain và file đính kèm. */
    private void extract(Part part, Body out) throws Exception {
        String disposition = part.getDisposition();
        String fileName = decode(part.getFileName());

        boolean isAttachment = !part.isMimeType("multipart/*")
                && (Part.ATTACHMENT.equalsIgnoreCase(disposition)
                || (fileName != null && !fileName.isBlank()));

        if (isAttachment && fileName != null && !fileName.isBlank()) {
            try (InputStream in = part.getInputStream()) {
                Attach a = new Attach();
                a.fileName = fileName;
                a.contentType = part.getContentType() != null
                        ? part.getContentType().split(";")[0].trim() : "application/octet-stream";
                a.contentId = contentIdOf(part);
                a.inline = a.contentId != null && Part.INLINE.equalsIgnoreCase(disposition);
                a.bytes = readAll(in);
                if (a.bytes.length > 0) out.attachments.add(a);
            }
            return;
        }

        Object content = part.getContent();
        if (content instanceof Multipart mp) {
            for (int i = 0; i < mp.getCount(); i++) extract(mp.getBodyPart(i), out);
            return;
        }
        if (content instanceof Part nested) {      // thư được forward dạng message/rfc822
            extract(nested, out);
            return;
        }
        if (content instanceof String s) {
            if (part.isMimeType("text/html")) out.html.append(s);
            else if (part.isMimeType("text/plain")) out.text.append(s);
            return;
        }
        if (content instanceof InputStream in) {
            try (in) {
                if (fileName != null && !fileName.isBlank()) {
                    Attach a = new Attach();
                    a.fileName = fileName;
                    a.contentType = part.getContentType() != null
                            ? part.getContentType().split(";")[0].trim() : "application/octet-stream";
                    a.contentId = contentIdOf(part);
                    a.inline = a.contentId != null && Part.INLINE.equalsIgnoreCase(disposition);
                    a.bytes = readAll(in);
                    if (a.bytes.length > 0) out.attachments.add(a);
                }
            }
        }
    }

    private static String contentIdOf(Part part) {
        String raw = firstHeader(part, "Content-ID");
        if (raw == null || raw.isBlank()) return null;
        String v = raw.trim();
        if (v.startsWith("<")) v = v.substring(1);
        if (v.endsWith(">")) v = v.substring(0, v.length() - 1);
        return v.isBlank() ? null : cut(v, 300);
    }

    private static byte[] readAll(InputStream in) throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
        return bos.toByteArray();
    }

    // ── Header ────────────────────────────────────────────────────

    private static String firstHeader(Part part, String name) {
        try {
            String[] v = part.getHeader(name);
            return (v != null && v.length > 0) ? v[0] : null;
        } catch (Exception e) {
            return null;
        }
    }

    private static String allHeaders(Part part, String name) {
        try {
            String[] v = part.getHeader(name);
            return (v == null || v.length == 0) ? "" : String.join(" ", v);
        } catch (Exception e) {
            return "";
        }
    }

    /** "TLS1_3 · ECDHE-RSA-AES128-GCM-SHA256" — lấy từ header Received đầu tiên. */
    private static String encryptionOf(Message msg) {
        String received = allHeaders(msg, "Received");
        Matcher m = TLS.matcher(received);
        if (m.find()) return m.group(1) + " · " + m.group(2);
        return received.toLowerCase(Locale.ROOT).contains("esmtps")
                ? "Có mã hóa TLS" : "Không rõ";
    }

    /** "spf=pass · dmarc=pass". */
    private static String securityOf(Message msg) {
        String ar = allHeaders(msg, "Authentication-Results");
        List<String> parts = new ArrayList<>();
        Matcher spf = SPF.matcher(ar);
        if (spf.find()) parts.add("spf=" + spf.group(1));
        Matcher dmarc = DMARC.matcher(ar);
        if (dmarc.find()) parts.add("dmarc=" + dmarc.group(1));
        return parts.isEmpty() ? "Không rõ" : String.join(" · ", parts);
    }

    /** "dkim=pass". */
    private static String authenticationOf(Message msg) {
        String ar = allHeaders(msg, "Authentication-Results");
        Matcher dkim = DKIM.matcher(ar);
        if (dkim.find()) return "dkim=" + dkim.group(1);
        return firstHeader(msg, "DKIM-Signature") != null ? "Có chữ ký DKIM" : "Không rõ";
    }

    // ── Tiện ích ──────────────────────────────────────────────────

    private static long sentMillis(Message msg) throws MessagingException {
        Date d = msg.getSentDate() != null ? msg.getSentDate() : msg.getReceivedDate();
        return d != null ? d.getTime() : System.currentTimeMillis();
    }

    private static String addresses(Address[] arr) {
        if (arr == null || arr.length == 0) return null;
        List<String> out = new ArrayList<>();
        for (Address a : arr) {
            if (a instanceof InternetAddress ia) {
                String personal = decode(ia.getPersonal());
                out.add(personal != null && !personal.isBlank()
                        ? personal + " <" + ia.getAddress() + ">"
                        : String.valueOf(ia.getAddress()));
            } else {
                out.add(a.toString());
            }
        }
        return String.join(", ", out);
    }

    private static String decode(String raw) {
        if (raw == null) return null;
        try {
            return MimeUtility.decodeText(raw);
        } catch (Exception e) {
            return raw;
        }
    }

    private static String truncate(String s, int max) {
        if (s == null) return "";
        return s.length() <= max ? s : s.substring(0, max);
    }

    /** Vài dòng đầu cho danh sách — ưu tiên bản text, không có thì lột thẻ HTML. */
    private static String snippetOf(String text, String html) {
        String base = (text != null && !text.isBlank()) ? text : stripHtml(html);
        base = base.replaceAll("\\s+", " ").trim();
        return base.length() <= 300 ? base : base.substring(0, 300);
    }

    private static String stripHtml(String html) {
        if (html == null) return "";
        return html.replaceAll("(?is)<(script|style)[^>]*>.*?</\\1>", " ")
                .replaceAll("(?s)<[^>]+>", " ")
                .replace("&nbsp;", " ")
                .replace("&amp;", "&")
                .replace("&lt;", "<")
                .replace("&gt;", ">");
    }
}
