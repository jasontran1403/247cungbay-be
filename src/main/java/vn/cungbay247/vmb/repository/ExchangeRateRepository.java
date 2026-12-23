package vn.cungbay247.vmb.repository;

import vn.cungbay247.vmb.entity.ExchangeRate;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface ExchangeRateRepository extends JpaRepository<ExchangeRate, Long> {

    /** Tỷ giá 1 ngày (mọi tiền tệ). */
    List<ExchangeRate> findByRateDateOrderByCurrencyAsc(String rateDate);

    /** 1 ô (ngày + tiền tệ) để upsert. */
    Optional<ExchangeRate> findByRateDateAndCurrency(String rateDate, String currency);

    /** Tỷ giá gần nhất của 1 tiền tệ (cho lệnh /tygiausd & prefill booking). */
    Optional<ExchangeRate> findTopByCurrencyOrderByRateDateDesc(String currency);

    /** Toàn bộ lịch sử — ngày mới nhất trước, trong ngày sắp theo tiền tệ. */
    List<ExchangeRate> findAllByOrderByRateDateDescCurrencyAsc();
}
