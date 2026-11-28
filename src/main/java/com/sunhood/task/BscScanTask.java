package com.sunhood.task;

import com.sunhood.config.BscScanProperties;
import com.sunhood.listener.TransferListener;
import com.sunhood.model.Chain;
import com.sunhood.model.TransferEvent;
import com.sunhood.service.BscService;
import com.sunhood.store.TransferRecordStore;
import com.sunhood.wallet.WatchWalletProvider;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * BSC 掃描任務（區塊游標版）：每 3 秒用 eth_getLogs（topics[2] 收款地址過濾）掃描監聽錢包的 USDT(BEP-20) 入賬。
 * BSC scan task (block-cursor version): every 3 seconds scans USDT(BEP-20) incoming transfers for watched wallets via eth_getLogs (topics[2] recipient filter).
 * <p>
 * 游標僅存內存（已掃描區塊高度，含），安全邊界 = 鏈頭 - 確認滯後；落後過舊時窗口下界截斷到 safeBlock-lookback。
 * Cursor is in-memory only (last scanned block, inclusive); safety boundary = chain head - confirm lag;
 * when too far behind, the window lower bound is clamped to safeBlock-lookback.
 */
@Slf4j
@Component
public class BscScanTask {

    private static final long IDLE_SCAN_INTERVAL_MS = 10 * 1000L;

    private final BscScanProperties bscScanProperties;
    private final BscService bscService;
    private final WatchWalletProvider watchWalletProvider;
    private final TransferRecordStore transferRecordStore;
    private final List<TransferListener> transferListeners;

    /**
     * 內存游標：已掃描區塊高度（含）；-1 = 未初始化。
     * In-memory cursor: last scanned block (inclusive); -1 = uninitialized.
     */
    private volatile long cursor = -1;

    /**
     * 下一輪允許掃描的時間（毫秒）；0=立即可掃。
     * Earliest time the next round may scan (ms); 0 = immediately.
     */
    private volatile long nextScanNotBefore = 0;

    /**
     * 已處理交易哈希（去重）。
     * Processed tx hashes (dedup).
     */
    private final Set<String> processedTxHashes = ConcurrentHashMap.newKeySet();

    public BscScanTask(BscService bscService,
                       BscScanProperties bscScanProperties,
                       WatchWalletProvider watchWalletProvider,
                       TransferRecordStore transferRecordStore,
                       List<TransferListener> transferListeners) {
        this.bscService = bscService;
        this.bscScanProperties = bscScanProperties;
        this.watchWalletProvider = watchWalletProvider;
        this.transferRecordStore = transferRecordStore;
        this.transferListeners = transferListeners;
    }

    @Scheduled(fixedDelay = 3000)
    public void scanBscBlockchain() {
        if (System.currentTimeMillis() < nextScanNotBefore) {
            return;
        }
        // RPC 瞬時退避中：本輪跳過不動游標。
        // RPC transient backoff: skip this round without moving the cursor.
        if (bscService.isRateLimited()) {
            return;
        }
        try {
            // 1. 監聽錢包（歸一小寫並過濾非法格式）。
            // 1. Watch wallets (normalize to lower-case and filter invalid format).
            List<String> wallets = watchWalletProvider.getWatchWallets(Chain.BSC).stream()
                    .map(bscService::normalizeAddress)
                    .filter(w -> w != null && bscService.isValidAddress(w))
                    .distinct()
                    .toList();
            if (wallets.isEmpty()) {
                log.warn("No BSC watch wallets configured, skip this round");
                nextScanNotBefore = System.currentTimeMillis() + IDLE_SCAN_INTERVAL_MS;
                return;
            }

            // 2. 安全邊界：鏈頭 - 確認滯後。
            // 2. Safety boundary: chain head - confirm lag.
            long latest = bscService.getLatestBlockNumber();
            if (latest < 0) {
                return;
            }
            long safeBlock = latest - bscScanProperties.getScan().getConfirmLag();
            if (safeBlock <= 0) {
                return;
            }

            // 3. 游標初始化 / 異常防禦。
            // 3. Cursor init / anomaly guard.
            long last = cursor;
            if (last < 0) {
                last = safeBlock - bscScanProperties.getScan().getLookbackBlocks();
                cursor = last;
                log.info("BscScan initialized, from block {}", last);
            }
            if (last > safeBlock) {
                log.error("BscScan cursor anomaly, last={} > safeBlock={}, reset to backscan", last, safeBlock);
                cursor = safeBlock - bscScanProperties.getScan().getLookbackBlocks();
                return;
            }
            if (last >= safeBlock) {
                return;
            }

            // 4. 窗口下界截斷：落後超過回溯窗口時只從 safeBlock-lookback 起掃。
            // 4. Window lower-bound clamp: only scan from safeBlock-lookback when too far behind.
            long from = Math.max(last, safeBlock - bscScanProperties.getScan().getLookbackBlocks());
            long to = Math.min(from + bscScanProperties.getScan().getMaxBlocksPerRound(), safeBlock);

            // 5. 查詢 (from, to] 區間入賬；失敗保留游標。
            // 5. Query transfers in (from, to]; keep cursor on failure.
            List<BscService.BscTransferLog> transfers = bscService.queryIncomingTransfersBatch(wallets, from, to);
            if (transfers == null) {
                log.error("BscScan query failed, keep cursor, from={} to={}", from, to);
                return;
            }

            // 6. 落庫記錄 + 回調監聽器（tx_hash 去重）。
            // 6. Record + notify listeners (dedup by tx_hash).
            int matched = 0;
            for (BscService.BscTransferLog t : transfers) {
                if (t.txHash == null || !processedTxHashes.add(t.txHash)) {
                    continue;
                }
                Long blockTs = bscService.getBlockTimestamp(t.blockNumber);
                TransferEvent event = new TransferEvent(
                        Chain.BSC,
                        t.from,
                        t.to,
                        new BigDecimal(t.amount),
                        t.txHash,
                        blockTs == null ? null : blockTs * 1000L);
                transferRecordStore.add(event);
                notifyListeners(event);
                matched++;
            }

            // 7. 推進游標。
            // 7. Advance cursor.
            cursor = to;
            nextScanNotBefore = (to >= safeBlock)
                    ? System.currentTimeMillis() + IDLE_SCAN_INTERVAL_MS : 0;

            log.debug("BscScan round: wallets={}, from={}, to={}, safeBlock={}, matched={}, next={}",
                    wallets.size(), from, to, safeBlock, matched,
                    (to >= safeBlock) ? "idle" : "immediate");
        } catch (Exception e) {
            log.error("scanBscBlockchain error: " + e.getMessage(), e);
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
}
