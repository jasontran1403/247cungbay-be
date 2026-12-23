package vn.cungbay247.vmb.service;

import vn.cungbay247.tools.ToolsException;
import vn.cungbay247.vmb.entity.*;
import vn.cungbay247.vmb.repository.*;
import lombok.RequiredArgsConstructor;
import lombok.extern.log4j.Log4j2;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import jakarta.annotation.PostConstruct;
import java.util.*;

/**
 * Service tài chính — quản lý 5 tài khoản (Cash, HD, VCB, HNH_DEBT, VJ_DEPOSIT)
 * và các giao dịch thu/chi, cũng như auto-posting khi xuất vé.
 *
 * ── Quy tắc xuất vé ─────────────────────────────────────────
 *   • Vé có airlineCode = "VJ" → cộng vào công nợ ký quỹ bằng cách TRỪ
 *     tài khoản VJ_DEPOSIT (user đã ký quỹ trước đó).
 *   • Các vé khác → TRỪ HNH_DEBT (nợ HNH tăng → số dư âm hơn).
 *   • Số tiền tính: basePrice + collectionFee + issuanceFee (phần HNH trả nhà cung cấp).
 *
 * ── Chi phiếu ───────────────────────────────────────────────
 *   • User chi từ CASH/HD/VCB → tạo EXPENSE ở tài khoản nguồn.
 *   • Nếu beneficiary là "VJ_DEPOSIT" → tạo EXPENSE đối ứng ở VJ_DEPOSIT theo
 *     kiểu "cộng ngược" → số dư VJ_DEPOSIT tăng (user đã nạp thêm).
 *   • Nếu beneficiary là "HNH_DEBT" → tạo EXPENSE đối ứng ở HNH_DEBT theo
 *     kiểu "trừ công nợ" → số dư HNH_DEBT tăng về 0.
 *   • Beneficiary dạng free-text (chi ra ngoài) → không có txn đối ứng.
 */
@Service
@RequiredArgsConstructor
@Log4j2
public class FinanceService {

    public static final String CASH       = "CASH";
    public static final String HD         = "HD";
    public static final String VCB        = "VCB";
    public static final String HNH_DEBT   = "HNH_DEBT";
    public static final String VJ_DEPOSIT = "VJ_DEPOSIT";

    private static final Set<String> SPENDABLE = Set.of(CASH, HD, VCB);
    private static final Set<String> VIRTUAL   = Set.of(HNH_DEBT, VJ_DEPOSIT);

    private final FinanceAccountRepository accountRepo;
    private final FinanceTransactionRepository txRepo;

    @PostConstruct
    @Transactional
    public void seed() {
        long now = System.currentTimeMillis();
        ensure(CASH,       "Tiền mặt",              false, now);
        ensure(HD,         "Tài khoản HD",          false, now);
        ensure(VCB,        "Tài khoản Vietcombank", false, now);
        ensure(HNH_DEBT,   "Công nợ HNH",           true,  now);
        ensure(VJ_DEPOSIT, "Tài khoản ký quỹ VJ",   true,  now);
    }

    private void ensure(String code, String name, boolean virtual, long now) {
        if (accountRepo.findByCode(code).isPresent()) return;
        accountRepo.save(FinanceAccount.builder()
                .code(code).name(name).balance("0").isVirtual(virtual)
                .createdAt(now).updatedAt(now).build());
    }

    @Transactional(readOnly = true)
    public List<FinanceAccount> listAccounts() {
        return accountRepo.findAllByOrderByIdAsc();
    }

    @Transactional(readOnly = true)
    public List<FinanceTransaction> history(Long accountId) {
        // 2026-11-19: Nếu tài khoản đã đồng bộ → chỉ trả lịch sử TỪ mốc đồng bộ.
        FinanceAccount acc = accountRepo.findById(accountId).orElse(null);
        Long sync = acc != null ? acc.getSyncedAt() : null;
        if (sync != null) {
            return txRepo.findByAccountIdAndCreatedAtGreaterThanEqualOrderByCreatedAtDescIdDesc(accountId, sync);
        }
        return txRepo.findByAccountIdOrderByCreatedAtDescIdDesc(accountId);
    }

    /**
     * ── 2026-11-19: Đồng bộ sổ cái ─────────────────────────────
     * Chốt lại số dư của các tài khoản theo CODE (CASH/VCB/HD/HNH_DEBT/VJ_DEPOSIT).
     * Mỗi tài khoản được set balance mới + mốc syncedAt = now; ghi 1 txn SYNC làm
     * dòng mở đầu. Lịch sử trước mốc sẽ không hiển thị nữa (history() đã lọc).
     *
     * {@code balancesByCode} chỉ cần chứa các code muốn cập nhật; code không có
     * trong map vẫn được chốt mốc syncedAt với số dư HIỆN TẠI (giữ nguyên) để
     * toàn sổ cùng mốc.
     */
    @Transactional
    public List<FinanceAccount> syncLedger(Map<String, String> balancesByCode, String username) {
        long now = System.currentTimeMillis();
        List<FinanceAccount> all = accountRepo.findAllByOrderByIdAsc();
        for (FinanceAccount acc : all) {
            String raw = balancesByCode == null ? null : balancesByCode.get(acc.getCode());
            double newBal = (raw != null && !raw.isBlank()) ? parse(raw) : parse(acc.getBalance());
            acc.setBalance(fmtMoney(newBal));
            acc.setSyncedAt(now);
            acc.setUpdatedAt(now);
            accountRepo.save(acc);

            txRepo.save(FinanceTransaction.builder()
                    .accountId(acc.getId()).kind("SYNC")
                    .amount(fmtMoney(newBal))
                    .note("Đồng bộ sổ cái — chốt số dư")
                    .createdAt(now).createdBy(username)
                    .build());
        }
        return all;
    }

    /** User set số dư đầu kỳ (overwrite). Ghi 1 txn INIT để audit. */
    @Transactional
    public FinanceAccount setInitialBalance(Long accountId, String amount, String username) {
        FinanceAccount acc = accountRepo.findById(accountId)
                .orElseThrow(() -> new ToolsException("Không tìm thấy tài khoản."));
        double amt = parse(amount);
        long now = System.currentTimeMillis();
        acc.setBalance(fmtMoney(amt));
        acc.setUpdatedAt(now);
        accountRepo.save(acc);

        txRepo.save(FinanceTransaction.builder()
                .accountId(acc.getId()).kind("INIT")
                .amount(fmtMoney(amt))
                .note("Khởi tạo số dư đầu kỳ")
                .createdAt(now).createdBy(username)
                .build());
        return acc;
    }

    /**
     * Thu tiền vào 1 tài khoản (CASH/HD/VCB). Gọi từ PaymentService khi
     * record payment của 1 hóa đơn.
     */
    @Transactional
    public FinanceTransaction income(String accountCode, String amount, String note,
                                     Long bookingId, String username) {
        return income(accountCode, amount, note, bookingId, username, null);
    }

    /**
     * ── 2026-11-17 ─────────────────────────────────────────────
     * Thu tiền vào tài khoản. {@code amount} PHẢI là số VNĐ đã quy đổi (caller
     * tự quy đổi theo tỷ giá booking). {@code paymentId} gắn phiếu thu để sau
     * này xoá phiếu thu thì hoàn trả đúng số.
     */
    @Transactional
    public FinanceTransaction income(String accountCode, String amount, String note,
                                     Long bookingId, String username, Long paymentId) {
        if (!SPENDABLE.contains(accountCode)) {
            throw new ToolsException("Tài khoản không hỗ trợ thu: " + accountCode);
        }
        FinanceAccount acc = accountRepo.findByCode(accountCode)
                .orElseThrow(() -> new ToolsException("Không tìm thấy tài khoản."));
        double amt = parse(amount);
        if (!(amt > 0)) throw new ToolsException("Số tiền thu phải > 0.");

        long now = System.currentTimeMillis();
        acc.setBalance(fmtMoney(parse(acc.getBalance()) + amt));
        acc.setUpdatedAt(now);
        accountRepo.save(acc);

        return txRepo.save(FinanceTransaction.builder()
                .accountId(acc.getId()).kind("INCOME")
                .amount(fmtMoney(amt))
                .note(note)
                .bookingId(bookingId)
                .paymentId(paymentId)
                .createdAt(now).createdBy(username)
                .build());
    }

    /**
     * ── 2026-11-17: Hoàn trả khi XOÁ phiếu thu ─────────────────
     * Với mỗi giao dịch INCOME gắn {@code paymentId}: trừ lại đúng số tiền đã
     * cộng khỏi tài khoản và ghi 1 giao dịch REFUND (hoàn trả) để lưu lịch sử.
     * Giao dịch INCOME gốc được GIỮ LẠI (audit); số dư = INCOME − REFUND = 0.
     */
    @Transactional
    public void reversePaymentCredit(Long paymentId, String username) {
        if (paymentId == null) return;
        List<FinanceTransaction> incomes = txRepo.findByPaymentIdAndKind(paymentId, "INCOME");
        long now = System.currentTimeMillis();
        for (FinanceTransaction inc : incomes) {
            // Nếu đã hoàn trả rồi thì bỏ qua (tránh trừ 2 lần).
            if (!txRepo.findByPaymentIdAndKind(paymentId, "REFUND").isEmpty()) break;

            FinanceAccount acc = accountRepo.findById(inc.getAccountId()).orElse(null);
            if (acc == null) continue;
            double amt = parse(inc.getAmount());
            acc.setBalance(fmtMoney(parse(acc.getBalance()) - amt));
            acc.setUpdatedAt(now);
            accountRepo.save(acc);

            txRepo.save(FinanceTransaction.builder()
                    .accountId(acc.getId()).kind("REFUND")
                    .amount(fmtMoney(amt))
                    .note("Hoàn trả do xoá phiếu thu"
                            + (inc.getNote() != null ? " · " + inc.getNote() : ""))
                    .bookingId(inc.getBookingId())
                    .paymentId(paymentId)
                    .createdAt(now).createdBy(username)
                    .build());
        }
    }

    /**
     * ĐẢO NGƯỢC {@link #reversePaymentCredit}: cộng lại tiền khách vào quỹ và xoá
     * txn REFUND đã tạo. Dùng khi BỎ đánh dấu "hãng đã hoàn" (cần trả tiền khách
     * lại vào quỹ). Idempotent: không có txn REFUND → không làm gì.
     */
    @Transactional
    public void restorePaymentCredit(Long paymentId, String username) {
        if (paymentId == null) return;
        long now = System.currentTimeMillis();
        for (FinanceTransaction ref : txRepo.findByPaymentIdAndKind(paymentId, "REFUND")) {
            FinanceAccount acc = accountRepo.findById(ref.getAccountId()).orElse(null);
            if (acc != null) {
                acc.setBalance(fmtMoney(parse(acc.getBalance()) + parse(ref.getAmount())));
                acc.setUpdatedAt(now);
                accountRepo.save(acc);
            }
            txRepo.delete(ref);
        }
    }

    /**
     * Chi tiền. amount > 0. Validate theo loại tài khoản đích (beneficiaryCode):
     *   • null hoặc "" → chi tay (free-text beneficiary). Tài khoản nguồn trừ.
     *   • "VJ_DEPOSIT" → nguồn trừ, VJ_DEPOSIT cộng.
     *   • "HNH_DEBT"   → nguồn trừ, HNH_DEBT cộng (giảm công nợ, về dần 0).
     */
    @Transactional
    public FinanceTransaction expense(String sourceCode, String amount, String beneficiary,
                                      String beneficiaryCode, String note, String username) {
        if (!SPENDABLE.contains(sourceCode)) {
            throw new ToolsException("Tài khoản nguồn không chi được: " + sourceCode);
        }
        FinanceAccount src = accountRepo.findByCode(sourceCode)
                .orElseThrow(() -> new ToolsException("Không tìm thấy tài khoản nguồn."));
        double amt = parse(amount);
        if (!(amt > 0)) throw new ToolsException("Số tiền chi phải > 0.");

        long now = System.currentTimeMillis();

        double srcBal = parse(src.getBalance());
        src.setBalance(fmtMoney(srcBal - amt));
        src.setUpdatedAt(now);
        accountRepo.save(src);

        FinanceTransaction tx = FinanceTransaction.builder()
                .accountId(src.getId()).kind("EXPENSE")
                .amount(fmtMoney(amt))
                .beneficiary(beneficiary)
                .note(note)
                .createdAt(now).createdBy(username)
                .build();

        // Đối ứng ở tài khoản ảo
        FinanceTransaction counter = null;
        if (beneficiaryCode != null && VIRTUAL.contains(beneficiaryCode)) {
            FinanceAccount vacc = accountRepo.findByCode(beneficiaryCode)
                    .orElseThrow(() -> new ToolsException("Không tìm thấy tài khoản ảo."));
            double vBal = parse(vacc.getBalance());
            if (HNH_DEBT.equals(beneficiaryCode)) {
                // Trả bớt công nợ HNH → số dư (âm) tăng dần về 0
                vacc.setBalance(fmtMoney(vBal + amt));
            } else { // VJ_DEPOSIT
                // Nạp thêm ký quỹ VJ → số dư tăng
                vacc.setBalance(fmtMoney(vBal + amt));
            }
            vacc.setUpdatedAt(now);
            accountRepo.save(vacc);

            counter = FinanceTransaction.builder()
                    .accountId(vacc.getId()).kind("EXPENSE")
                    .amount(fmtMoney(amt))
                    .beneficiary(beneficiary)
                    .note("Phiếu chi đối ứng: " + (note == null ? "" : note))
                    .counterAccountId(src.getId())
                    .createdAt(now).createdBy(username)
                    .build();
            counter = txRepo.save(counter);
            tx.setCounterAccountId(vacc.getId());
            tx.setCounterTxId(counter.getId());
        }

        tx = txRepo.save(tx);
        if (counter != null) {
            counter.setCounterTxId(tx.getId());
            txRepo.save(counter);
        }
        return tx;
    }

    /**
     * Gọi khi 1 vé được tạo/xuất: trừ ký quỹ VJ (airline=VJ) hoặc tăng công nợ HNH.
     * Idempotent — không gọi 2 lần cho cùng ticket; caller phải check.
     * Số tiền = basePrice + collectionFee + issuanceFee.
     */
    @Transactional
    public void postTicketIssue(Ticket t, String airlineCode, String username) {
        if (t == null || t.getId() == null) return;
        // Nếu đã có txn TICKET cho vé → bỏ qua
        if (!txRepo.findByTicketIdAndKind(t.getId(), "TICKET").isEmpty()) return;

        double cost = vndTicketCost(t);   // quy về VNĐ (USD × tỷ giá booking)
        if (cost <= 0.5) return;

        String targetCode = "VJ".equalsIgnoreCase(airlineCode) ? VJ_DEPOSIT : HNH_DEBT;
        FinanceAccount acc = accountRepo.findByCode(targetCode).orElse(null);
        if (acc == null) return;

        long now = System.currentTimeMillis();
        double bal = parse(acc.getBalance());
        if (VJ_DEPOSIT.equals(targetCode)) {
            acc.setBalance(fmtMoney(bal - cost));   // trừ ký quỹ
        } else {
            acc.setBalance(fmtMoney(bal - cost));   // tăng công nợ → số dư âm hơn
        }
        acc.setUpdatedAt(now);
        accountRepo.save(acc);

        txRepo.save(FinanceTransaction.builder()
                .accountId(acc.getId()).kind("TICKET")
                .amount(fmtMoney(cost))
                .note("Xuất vé " + (t.getTicketNumber() == null ? "" : t.getTicketNumber())
                        + " · " + (t.getPassengerName() == null ? "" : t.getPassengerName()))
                .bookingId(t.getBooking() != null ? t.getBooking().getId() : null)
                .ticketId(t.getId())
                .createdAt(now).createdBy(username)
                .build());
    }

    /** Khi xóa vé → đảo ngược txn TICKET. */
    @Transactional
    public void revertTicketIssue(Ticket t) {
        if (t == null || t.getId() == null) return;
        List<FinanceTransaction> txs = txRepo.findByTicketIdAndKind(t.getId(), "TICKET");
        long now = System.currentTimeMillis();
        for (FinanceTransaction tx : txs) {
            FinanceAccount acc = accountRepo.findById(tx.getAccountId()).orElse(null);
            if (acc == null) continue;
            double amt = parse(tx.getAmount());
            double bal = parse(acc.getBalance());
            if (VJ_DEPOSIT.equals(acc.getCode())) {
                acc.setBalance(fmtMoney(bal + amt));
            } else if (HNH_DEBT.equals(acc.getCode())) {
                acc.setBalance(fmtMoney(bal + amt));
            }
            acc.setUpdatedAt(now);
            accountRepo.save(acc);
            txRepo.delete(tx);
        }
    }

    /**
     * HOÀN SỔ SÁCH khi HÃNG ĐÃ HOÀN (hủy vé):
     *   • VJ  → cộng lại KÝ QUỸ (VJ_DEPOSIT += cost).
     *   • khác → giảm CÔNG NỢ HNH (HNH_DEBT += cost, số dư về 0 hơn).
     * Tính THẲNG theo giá vốn vé (basePrice + collectionFee + issuanceFee) — KHÔNG phụ
     * thuộc txn TICKET gốc, nên vé cũ (chưa từng hạch toán xuất vé) vẫn hoàn đúng.
     * Ghi 1 txn log kind "DEPOSIT_RESTORE" (VJ) / "TICKET_CANCEL" (HNH), GIỮ txn gốc nếu có.
     * Idempotent: đã có txn log cho vé → bỏ qua.
     */
    @Transactional
    public void restoreAccountOnRefund(Ticket t, String airlineCode, String note) {
        if (t == null || t.getId() == null) return;
        boolean isVj   = "VJ".equalsIgnoreCase(airlineCode);
        String  code   = isVj ? VJ_DEPOSIT : HNH_DEBT;
        String  kind   = isVj ? "DEPOSIT_RESTORE" : "TICKET_CANCEL";
        if (!txRepo.findByTicketIdAndKind(t.getId(), kind).isEmpty()) return;  // idempotent

        double cost = vndTicketCost(t);   // quy về VNĐ (USD × tỷ giá booking)
        if (cost <= 0.5) return;

        FinanceAccount acc = accountRepo.findByCode(code).orElse(null);
        if (acc == null) return;

        long now = System.currentTimeMillis();
        acc.setBalance(fmtMoney(parse(acc.getBalance()) + cost));   // VJ: ký quỹ +, HNH: giảm nợ (+)
        acc.setUpdatedAt(now);
        accountRepo.save(acc);

        txRepo.save(FinanceTransaction.builder()
                .accountId(acc.getId()).kind(kind)
                .amount(fmtMoney(cost))
                .note(note)
                .bookingId(t.getBooking() != null ? t.getBooking().getId() : null)
                .ticketId(t.getId())
                .createdAt(now)
                .build());
    }

    /** Đảo ngược {@link #restoreAccountOnRefund} khi BỎ đánh dấu "hãng đã hoàn". */
    @Transactional
    public void revertAccountRestore(Ticket t, String airlineCode) {
        if (t == null || t.getId() == null) return;
        boolean isVj = "VJ".equalsIgnoreCase(airlineCode);
        String  kind = isVj ? "DEPOSIT_RESTORE" : "TICKET_CANCEL";
        long now = System.currentTimeMillis();
        for (FinanceTransaction c : txRepo.findByTicketIdAndKind(t.getId(), kind)) {
            FinanceAccount acc = accountRepo.findById(c.getAccountId()).orElse(null);
            if (acc != null) {
                acc.setBalance(fmtMoney(parse(acc.getBalance()) - parse(c.getAmount())));
                acc.setUpdatedAt(now);
                accountRepo.save(acc);
            }
            txRepo.delete(c);
        }
    }

    /**
     * ── 2026-12-09: Hoàn TIỀN KHÁCH cho 1 VÉ bị hủy (hoàn một phần theo vé) ──
     * Trừ khỏi quỹ phần tiền khách đã thu TƯƠNG ỨNG vé bị hủy:
     *   • Số tiền hoàn = TỔNG đã thu của booking × (giá vốn vé / tổng giá vốn mọi vé).
     *     → Hủy TOÀN BỘ (mọi vé) ⇒ tổng hoàn = đúng số đã thu (net 0, không kẹt phí).
     *     → Hủy một phần ⇒ chia theo tỷ trọng giá vé.
     *   • Trừ đúng các TÀI KHOẢN tiền khách đã vào (theo txn INCOME của booking), chia
     *     pro-rata → số dư từng tài khoản luôn khớp.
     * Ghi txn kind "REFUND" gắn ticketId. Idempotent theo (ticketId, REFUND).
     * Chưa thu tiền (không có INCOME) → không làm gì.
     */
    @Transactional
    public void reverseCustomerForTicket(Ticket t) {
        if (t == null || t.getId() == null) return;
        if (!txRepo.findByTicketIdAndKind(t.getId(), "REFUND").isEmpty()) return;  // idempotent
        Booking b = t.getBooking();
        if (b == null) return;
        List<FinanceTransaction> incomes = txRepo.findByBookingIdAndKind(b.getId(), "INCOME");
        double paidTotal = incomes.stream().mapToDouble(x -> parse(x.getAmount())).sum();
        if (paidTotal <= 0.5) return;   // khách chưa thực nộp tiền → không hoàn
        double tCost = vndTicketCost(t);
        double allCost = 0;
        for (Ticket x : b.getTickets()) allCost += vndTicketCost(x);
        if (allCost <= 0.5) return;
        double refundAmt = paidTotal * (tCost / allCost);
        if (refundAmt <= 0.5) return;

        long now = System.currentTimeMillis();
        String note = "Hoàn tiền khách do hủy vé · "
                + (b.getBookingCode() == null ? "" : b.getBookingCode());
        for (FinanceTransaction inc : incomes) {
            double incAmt = parse(inc.getAmount());
            double share = refundAmt * (incAmt / paidTotal);   // chia theo tài khoản tiền đã vào
            if (share <= 0.5) continue;
            FinanceAccount acc = accountRepo.findById(inc.getAccountId()).orElse(null);
            if (acc == null) continue;
            acc.setBalance(fmtMoney(parse(acc.getBalance()) - share));
            acc.setUpdatedAt(now);
            accountRepo.save(acc);
            txRepo.save(FinanceTransaction.builder()
                    .accountId(acc.getId()).kind("REFUND")
                    .amount(fmtMoney(share))
                    .note(note)
                    .bookingId(b.getId())
                    .ticketId(t.getId())
                    .createdAt(now)
                    .build());
        }
    }

    /** Đảo ngược {@link #reverseCustomerForTicket}: cộng lại quỹ + xoá txn REFUND của vé. */
    @Transactional
    public void restoreCustomerForTicket(Ticket t) {
        if (t == null || t.getId() == null) return;
        long now = System.currentTimeMillis();
        for (FinanceTransaction r : txRepo.findByTicketIdAndKind(t.getId(), "REFUND")) {
            FinanceAccount acc = accountRepo.findById(r.getAccountId()).orElse(null);
            if (acc != null) {
                acc.setBalance(fmtMoney(parse(acc.getBalance()) + parse(r.getAmount())));
                acc.setUpdatedAt(now);
                accountRepo.save(acc);
            }
            txRepo.delete(r);
        }
    }

    // ── Helpers ─────────────────────────────────────────

    /**
     * Giá vốn 1 vé QUY VỀ VNĐ để hạch toán quỹ/công nợ (quỹ luôn là VNĐ).
     * basePrice + collectionFee + issuanceFee đều ở ĐƠN VỊ booking → booking USD thì
     * nhân tỷ giá booking; booking VNĐ (hoặc rỗng) giữ nguyên. Tỷ giá thiếu → coi = 1.
     */
    private static double vndTicketCost(Ticket t) {
        double cost = parse(t.getBasePrice()) + parse(t.getCollectionFee()) + parse(t.getIssuanceFee());
        var bk = t.getBooking();
        if (bk != null && bk.getCurrency() != null && !"VND".equalsIgnoreCase(bk.getCurrency())) {
            double rate = parse(bk.getExchangeRate());
            if (rate > 0) cost = cost * rate;
        }
        return cost;
    }

    private static double parse(String s) {
        if (s == null || s.isBlank()) return 0;
        String t = s.trim();
        int lc = t.lastIndexOf(','), ld = t.lastIndexOf('.');
        String n;
        if (lc >= 0) {
            n = (lc > ld) ? t.replace(".", "").replace(",", ".") : t.replace(",", "");
        } else if (ld >= 0) {
            int dc = t.length() - t.replace(".", "").length();
            int ad = t.length() - ld - 1;
            n = (dc > 1 || (ad == 3 && ld > 0)) ? t.replace(".", "") : t;
        } else n = t;
        try { return Double.parseDouble(n); } catch (Exception e) { return 0; }
    }

    private static String fmtMoney(double v) {
        String abs = String.format(Locale.US, "%.0f", Math.abs(v));
        String whole = abs.replaceAll("\\B(?=(\\d{3})+(?!\\d))", ".");
        return v < 0 ? "-" + whole : whole;
    }
}