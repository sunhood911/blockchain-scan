package com.sunhood.task;

import com.sunhood.config.TronScanProperties;
import com.sunhood.listener.TransferListener;
import com.sunhood.model.Chain;
import com.sunhood.model.TransferEvent;
import com.sunhood.service.TronGridService;
import com.sunhood.store.TransferRecordStore;
import com.sunhood.util.TronAddressUtil;
import com.sunhood.wallet.WatchWalletProvider;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 波場全鏈掃描任務（時間窗追趕版）：
 * 每 3 秒按時間窗拉取 USDT(TRC20) 合約的 Transfer 事件，
 * 將收款方為 {@code tron.watch-wallets} 中地址的入賬回調給所有 {@link TransferListener}。
 * <p>
 * Tron full-chain scan task (time-window catch-up version):
 * every 3 seconds it pulls USDT(TRC20) contract Transfer events by time window and dispatches,
 * to every {@link TransferListener}, the incoming transfers whose recipient is in {@code tron.watch-wallets}.
 * <p>
 * 掃描進度（內存中的 lastEventTs）語義為「已處理事件的鏈上時間戳(毫秒)」，
 * 依靠 min_block_timestamp + fingerprint 翻頁，單次請求可覆蓋大量區塊；
 * 進度落後超過 {@code tron.back-scan-minutes} 時，本輪窗口下界截斷到 safeTs-窗口，
 * 只掃窗口內（跳過窗口外的歷史積壓，快速追平）。
 * <p>
 * The scan progress (in-memory lastEventTs) means "the on-chain timestamp (ms) of the last processed event";
 * min_block_timestamp + fingerprint paging lets a single request cover many blocks. When the progress falls
 * behind by more than {@code tron.back-scan-minutes}, the current window's lower bound is clamped to safeTs-window,
 * scanning only within the window (skipping historical backlog outside it to catch up quickly).
 */
@Slf4j
@Component
public class TronScanTask {

    /**
     * 單輪最大翻頁數（每頁 200 條），限制單輪請求量與配額。
     * Max pages per round (200/page), capping per-round request volume and quota.
     */
    private static final int MAX_EVENT_PAGES_PER_ROUND = 10;

    /**
     * 空閒降頻間隔：追平（無積壓）時降低輪詢頻率，節省「每輪至少 1 次請求」的固定開銷。
     * Idle slow-down interval: lowers the polling frequency when caught up (no backlog), saving the fixed "at least one request per round" cost.
     */
    private static final long IDLE_SCAN_INTERVAL_MS = 10 * 1000L;

    /**
     * 安全滯後：進度只推進到「當前時間 - 該值」。
     * Safety lag: progress only advances to "now - this value".
     * only_confirmed=true 後事件需固化（約 19 塊 ≈ 57s）才可見，80s = 固化 57s + 約 23s 索引延遲緩衝；
     * 不可低於固化時間，否則窗口推進會越過尚未可見的事件導致永久漏掃。
     * With only_confirmed=true events become visible only after finalization (~19 blocks ≈ 57s); 80s = 57s finalization
     * + ~23s index-latency buffer. It must not be below the finalization time, otherwise the window would advance past
     * not-yet-visible events and miss them permanently.
     */
    private static final long SAFETY_LAG_MS = 80 * 1000L;

    private final TronGridService tronGridService;
    private final TronScanProperties properties;
    private final List<TransferListener> transferListeners;
    private final WatchWalletProvider watchWalletProvider;
    private final TransferRecordStore transferRecordStore;

    /**
     * 內存中的掃描進度：已處理事件的鏈上時間戳毫秒（-1 表示未初始化）。
     * In-memory scan progress: on-chain timestamp ms of the last processed event (-1 = uninitialized).
     */
    private volatile long lastEventTs = -1;

    /**
     * 上一輪是否處於「進度過舊截斷」狀態：跳過區間只在截斷開始時告警一次。
     * Whether last round was in the "progress-too-stale clamp" state: warn only once when clamping begins.
     */
    private volatile boolean progressClamped = false;

    /**
     * 任務創建時間：進度尚未初始化期間的停擺計時原點。
     * Task creation time: the stall-timing origin while progress is not yet initialized.
     */
    private final long taskCreatedAt = System.currentTimeMillis();

    /**
     * 下一輪允許掃描的時間（毫秒）；0=立即可掃（追趕中或未初始化）。
     * Earliest time the next round may scan (ms); 0 = scan immediately (catching up or uninitialized).
     */
    private volatile long nextScanNotBefore = 0;

    /**
     * 已處理交易哈希（進度回退/邊界重疊時避免重複回調）。
     * Processed tx hashes (avoids duplicate callbacks on progress rollback / boundary overlap).
     */
    private final Set<String> processedTxHashes = ConcurrentHashMap.newKeySet();

    public TronScanTask(TronGridService tronGridService,
                        TronScanProperties properties,
                        List<TransferListener> transferListeners,
                        WatchWalletProvider watchWalletProvider,
                        TransferRecordStore transferRecordStore) {
        this.tronGridService = tronGridService;
        this.properties = properties;
        this.transferListeners = transferListeners;
        this.watchWalletProvider = watchWalletProvider;
        this.transferRecordStore = transferRecordStore;
    }

    /**
     * 每 3 秒觸發：查詢進度之後的全鏈 USDT Transfer 事件，過濾本系統錢包入賬並回調監聽器。
     * Runs every 3 seconds: queries full-chain USDT Transfer events after the progress point, filters
     * incoming transfers to watched wallets, and calls the listeners.
     */
    @Scheduled(fixedDelay = 3000)
    public void scanTronBlockchain() {
        // 空閒降頻：未到下一輪時間則跳過（追趕中 nextScanNotBefore=0，立即可掃）。
        // Idle slow-down: skip if the next-round time has not arrived (when catching up, nextScanNotBefore=0 so it scans immediately).
        if (System.currentTimeMillis() < nextScanNotBefore) {
            return;
        }
        try {
            // 1. 安全邊界：進度只推進到「當前時間 - SAFETY_LAG_MS」，容忍事件固化與索引延遲。
            // 1. Safety boundary: progress only advances to "now - SAFETY_LAG_MS", tolerating finalization and index latency.
            long safeTs = System.currentTimeMillis() - SAFETY_LAG_MS;

            // 2. 掃描進度：< 0 表示未初始化，首次運行回溯掃描最近 N 分鐘。
            // 2. Scan progress: < 0 means uninitialized; the first run back-scans the last N minutes.
            long last = lastEventTs;
            if (last < 0) {
                last = safeTs - backScanMs();
                lastEventTs = last;
                log.info("TronScan initialized, backscan {}min, from ts={}", properties.getBackScanMinutes(), last);
            }

            // 3. 異常防禦：進度晚於安全邊界（時鐘回撥/未來值）→ 回退為回溯初始化。
            // 3. Anomaly guard: progress later than the safety boundary (clock rollback / future value) -> fall back to back-scan init.
            if (last > safeTs) {
                log.error("TronScan progress anomaly, last={} > safeTs={}, reset to backscan", last, safeTs);
                lastEventTs = safeTs - backScanMs();
                return;
            }

            // 4. 已追平安全邊界：本輪無事。
            // 4. Already caught up to the safety boundary: nothing to do this round.
            if (last >= safeTs) {
                return;
            }

            // 4.5 掃描窗口下界截斷：進度落後超過回溯窗口時只從 safeTs-窗口 起掃，不追窗口外歷史。
            // 4.5 Window lower-bound clamp: when progress lags beyond the back-scan window, only scan from safeTs-window, skipping history outside it.
            long windowStart = last;
            long clampStart = safeTs - backScanMs();
            if (last < clampStart) {
                windowStart = clampStart;
                if (!progressClamped) {
                    progressClamped = true;
                    log.warn("TRON_PROGRESS_SKIP progress is {} min behind (exceeds the {} min backscan window), skipping historical transfers {} ~ {}",
                            (safeTs - last) / 60000, properties.getBackScanMinutes(), last, clampStart);
                }
            } else {
                progressClamped = false;
            }

            // 5. 監聽錢包地址（配置可能隨時變更，每輪刷新並歸一為 base58）。
            // 5. Watch wallet addresses (config may change anytime; refresh every round and normalize to base58).
            List<String> wallets = watchWallets();
            if (wallets.isEmpty()) {
                log.warn("No watch wallets configured (tron.watch-wallets), skip this round");
                lastEventTs = safeTs;
                nextScanNotBefore = System.currentTimeMillis() + IDLE_SCAN_INTERVAL_MS;
                return;
            }

            // 6. 時間窗查詢 [windowStart, safeTs]（閉區間，升序），自動翻頁；失敗保留進度，下輪重掃。
            // 6. Query the time window [windowStart, safeTs] (inclusive, ascending) with auto-paging; on failure keep progress and rescan next round.
            TronGridService.TransferEventsResult result =
                    tronGridService.queryTransferEventsSince(windowStart, safeTs, MAX_EVENT_PAGES_PER_ROUND);
            if (result == null) {
                log.error("Scan events failed, since ts={}, keep progress and retry later", windowStart);
                return;
            }

            // 7. 過濾收款方為監聽地址的入賬，逐條回調 TransferListener（tx_hash 去重）。
            // 7. Filter incoming transfers whose recipient is a watched address and call TransferListener one by one (dedup by tx_hash).
            int matched = 0;
            for (TransferEvent event : result.events) {
                if (event.getTo() != null && wallets.contains(event.getTo())) {
                    if (event.getTxHash() != null && processedTxHashes.add(event.getTxHash())) {
                        // 記錄收款流水（供查詢接口使用）。
                        // Record the collection flow (for the query API).
                        transferRecordStore.add(event);
                        notifyListeners(event);
                        matched++;
                    }
                }
            }

            // 8. 推進進度：仍有後續 → 從已拉取的最大時間戳繼續；已拉完 → 推進到安全邊界。
            // 8. Advance progress: more remain -> continue from the max fetched timestamp; all fetched -> advance to the safety boundary.
            long nextTs;
            if (result.hasMore) {
                // 同一毫秒內事件數超過翻頁上限的極端情況：至少推進 1 毫秒，避免原地打轉。
                // Extreme case where events in the same millisecond exceed the paging limit: advance at least 1ms to avoid spinning in place.
                nextTs = Math.max(result.maxTimestamp, last + 1);
            } else {
                nextTs = safeTs;
            }
            if (nextTs > last) {
                lastEventTs = nextTs;
            }
            // 空閒降頻判定：窗口已拉完（無積壓）→ 等下一間隔再掃；仍有積壓 → 下輪立即全速續追。
            // Idle slow-down decision: window fully fetched (no backlog) -> wait until the next interval; backlog remains -> catch up at full speed next round.
            nextScanNotBefore = result.hasMore ? 0 : System.currentTimeMillis() + IDLE_SCAN_INTERVAL_MS;

            log.debug("TronScan round: window=[{}, {}], wallets={}, pages={}, events={}, matched={}, hasMore={}, nextTs={}",
                    windowStart, safeTs, wallets.size(), result.pages, result.events.size(), matched, result.hasMore, nextTs);
        } catch (Exception e) {
            log.error("scanTronBlockchain error: " + e.getMessage(), e);
        }
    }

    private void notifyListeners(TransferEvent event) {
        if (transferListeners == null) {
            return;
        }
        for (TransferListener listener : transferListeners) {
            try {
                listener.onTransfer(event);
            } catch (Exception e) {
                log.error("TransferListener {} error: {}", listener.getClass().getSimpleName(), e.getMessage(), e);
            }
        }
    }

    private List<String> watchWallets() {
        return watchWalletProvider.getWatchWallets(Chain.TRON).stream()
                .map(TronAddressUtil::normalizeAddress)
                .filter(Objects::nonNull)
                .distinct()
                .toList();
    }

    /**
     * 掃描停擺時長（毫秒）：健康進度應貼著安全邊界推進；
     * TronGrid 持續失敗時進度凍結，該值隨停擺增長；進度未初始化時自任務創建時間起算。
     * Scan stall duration (ms): healthy progress should advance right against the safety boundary;
     * when TronGrid keeps failing the progress freezes and this value grows with the stall; while
     * progress is uninitialized it is measured from the task creation time.
     */
    public long getStallMs() {
        long last = lastEventTs;
        if (last < 0) {
            return System.currentTimeMillis() - taskCreatedAt;
        }
        return Math.max(0, System.currentTimeMillis() - SAFETY_LAG_MS - last);
    }

    /**
     * 回溯/截斷窗口（毫秒）。
     * Back-scan / clamp window (ms).
     */
    private long backScanMs() {
        return properties.getBackScanMinutes() * 60 * 1000L;
    }
}
