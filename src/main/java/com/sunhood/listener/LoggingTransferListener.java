package com.sunhood.listener;

import com.sunhood.model.TransferEvent;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;

/**
 * {@link TransferListener} 的默認實現：方法內只打印流水信息。
 * Default {@link TransferListener} implementation: the method only prints the flow/transaction info.
 * <p>
 * 這是開源演示的「空實現」，方便接入方替換為自己的業務處理。
 * This is a "no-op" implementation for the open-source demo, meant to be replaced by your own business logic.
 */
@Slf4j
@Component
public class LoggingTransferListener implements TransferListener {

    private static final DateTimeFormatter TIME_FORMATTER =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(ZoneId.of("Asia/Taipei"));

    /**
     * 錢包金額有變動後（收到監聽地址的 USDT 入賬）會回調到此方法。
     * 在此方法中編寫你的業務邏輯處理：檢驗金額、處理訂單等等。
     * After the wallet balance changes (a watched address receives a USDT incoming transfer), this method is called.
     * Write your business logic here: validate the amount, process orders, and so on.
     */
    @Override
    public void onTransfer(TransferEvent event) {
        // 默認只打印流水信息；在此替換為你的業務邏輯處理。
        // By default only prints the flow info; replace it with your own business logic here.
        log.info("[USDT incoming transfer] from={} to={} amount={} USDT txHash={} chainTime={}",
                event.getFrom(),
                event.getTo(),
                event.getAmount().toPlainString(),
                event.getTxHash(),
                event.getTimestamp() == null ? "N/A" : TIME_FORMATTER.format(Instant.ofEpochMilli(event.getTimestamp())));
    }
}
