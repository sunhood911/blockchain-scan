package com.sunhood.listener;

import com.sunhood.model.TransferEvent;

/**
 * 鏈上賬號變動監聽器。
 * On-chain account-change listener.
 * <p>
 * 當 {@code tron.watch-wallets} 中配置的地址收到 USDT(TRC20) 入賬時，
 * 掃描任務會對每一條命中的入賬回調 {@link #onTransfer(TransferEvent)}。
 * <p>
 * When an address configured in {@code tron.watch-wallets} receives a USDT(TRC20) incoming transfer,
 * the scan task calls {@link #onTransfer(TransferEvent)} for every matched transfer.
 * <p>
 * 接入方只需新增一個實現本接口的 Spring Bean，即可在回調裡做真實的業務處理
 * （如通知、落庫、HTTP 回調等）。默認實現見 {@link LoggingTransferListener}。
 * <p>
 * To plug in real business logic (notification, persistence, HTTP callback, etc.), simply add a new
 * Spring bean implementing this interface. See {@link LoggingTransferListener} for the default impl.
 */
@FunctionalInterface
public interface TransferListener {

    /**
     * 收到一筆監聽地址的 USDT 入賬。
     * Called when a watched address receives a USDT incoming transfer.
     *
     * @param event 已解析的轉賬事件（金額為 USDT 數量，地址為 base58 格式）。
     *              The parsed transfer event (amount in USDT units, addresses in base58 format).
     */
    void onTransfer(TransferEvent event);
}
