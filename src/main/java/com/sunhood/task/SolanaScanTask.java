package com.sunhood.task;

import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import com.sunhood.config.SolanaScanProperties;
import com.sunhood.listener.TransferListener;
import com.sunhood.model.Chain;
import com.sunhood.model.TransferEvent;
import com.sunhood.service.SolanaService;
import com.sunhood.store.TransferRecordStore;
import com.sunhood.wallet.WatchWalletProvider;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Solana 掃描任務（簽名游標 + 批量 JSON-RPC 版）：每 30 秒一輪，掃描監聽錢包的 ATA 新增簽名，解析 USDT(SPL) 入賬。
 * Solana scan task (signature cursor + batch JSON-RPC): every 30 seconds scans new signatures of watched wallets' ATAs and parses USDT(SPL) inflows.
 * <p>
 * 先將目標 ATA 的游標查詢合併為 batch 請求拉取新增簽名，再將新簽名合併為 batch 請求拉取交易詳情；
 * 整批 HTTP 失敗降級為逐個查詢；首頁拉滿（可能有積壓）降級單查翻頁並計入熔斷觀察。
 * It batches signature queries and transaction-detail queries; falls back to per-wallet on batch failure;
 * a full first page (possible backlog) falls back to single-query paging and feeds the fuse observer.
 * <p>
 * 搬幣錢包熔斷：連續 K 輪首頁拉滿 → 冷卻期內退出輪詢；429 分類：瞬時限流短退避、credits 耗盡全局暫停。
 * High-frequency wallet fuse: K consecutive full pages -> skip polling during cooldown; 429: transient backoff / credits-exhausted global pause.
 * <p>
 * 游標為「每個 ATA 最近一次已處理的交易簽名」，僅存內存（重啟後靠 tx_hash 去重兜底）。
 * The cursor is "the last processed transaction signature per ATA", in-memory only (tx_hash dedup covers restarts).
 */
@Slf4j
@Component
public class SolanaScanTask {

    private final SolanaScanProperties solanaScanProperties;

    private static final int SIG_PAGE_LIMIT = 100;
    private static final int MAX_SIG_PAGES_PER_ROUND = 10;
    private static final long CREDITS_ALARM_INTERVAL_MS = 60 * 1000L;

    private final SolanaService solanaService;
    private final WatchWalletProvider watchWalletProvider;
    private final TransferRecordStore transferRecordStore;
    private final List<TransferListener> transferListeners;

    /**
     * ATA → 最近一次已處理的簽名游標。
     * ATA -> last processed signature cursor.
     */
    private final Map<String, String> cursorCache = new ConcurrentHashMap<>();

    /**
     * 錢包級運行時狀態（熔斷用）。
     * Per-wallet runtime state (for fusing).
     */
    private final Map<String, WalletRuntime> runtimeMap = new HashMap<>();

    /**
     * 已處理交易簽名（去重）。
     * Processed signatures (dedup).
     */
    private final Set<String> processedTxHashes = ConcurrentHashMap.newKeySet();

    private volatile long lastCreditsAlarmAt = 0;

    public SolanaScanTask(SolanaService solanaService,
                          SolanaScanProperties solanaScanProperties,
                          WatchWalletProvider watchWalletProvider,
                          TransferRecordStore transferRecordStore,
                          List<TransferListener> transferListeners) {
        this.solanaService = solanaService;
        this.solanaScanProperties = solanaScanProperties;
        this.watchWalletProvider = watchWalletProvider;
        this.transferRecordStore = transferRecordStore;
        this.transferListeners = transferListeners;
    }

    @Scheduled(fixedDelay = 30000)
    public void scanSolanaBlockchain() {
        if (solanaService.isRateLimited()) {
            return;
        }
        if (solanaService.isCreditsExhausted()) {
            long now = System.currentTimeMillis();
            if (now - lastCreditsAlarmAt >= CREDITS_ALARM_INTERVAL_MS) {
                lastCreditsAlarmAt = now;
                log.error("SOLANA_SCAN_PAUSED credits exhausted, Solana scan paused until quota resets");
            }
            return;
        }
        try {
            long now = System.currentTimeMillis();
            // 1. 掃描目標 = 監聽錢包（過濾合法 Solana 地址）。
            // 1. Scan targets = watched wallets (filter valid Solana addresses).
            List<String> systemWallets = watchWalletProvider.getWatchWallets(Chain.SOLANA).stream()
                    .map(solanaService::normalizeAddress)
                    .filter(w -> w != null && solanaService.isValidAddress(w))
                    .distinct()
                    .toList();
            if (systemWallets.isEmpty()) {
                log.warn("No Solana watch wallets configured, skip this round");
                return;
            }

            // 2. 推導 ATA、加載游標，剔除熔斷冷卻中的錢包；首次發現（無游標）走回溯單查。
            // 2. Derive ATA, load cursor, skip fused wallets; first discovery (no cursor) goes sequential back-scan.
            int totalRelated = 0;
            int totalMatched = 0;
            boolean hasMore = false;
            int failed = 0;
            int skipped = 0;
            int sigCount = 0;
            List<WalletCtx> batchTargets = new ArrayList<>();
            List<WalletCtx> sequentialTargets = new ArrayList<>();
            for (String wallet : systemWallets) {
                try {
                    String ata = solanaService.deriveAta(wallet);
                    if (ata == null) {
                        log.warn("SolanaScan skip invalid wallet: " + wallet);
                        continue;
                    }
                    WalletRuntime rt = runtimeMap.computeIfAbsent(ata, k -> new WalletRuntime());
                    if (rt.cooldownUntil > now) {
                        skipped++;
                        continue;
                    }
                    String cursor = cursorCache.getOrDefault(ata, "");
                    if (cursor.isEmpty()) {
                        sequentialTargets.add(new WalletCtx(wallet, ata, cursor, rt));
                    } else {
                        batchTargets.add(new WalletCtx(wallet, ata, cursor, rt));
                    }
                } catch (Exception e) {
                    failed++;
                    log.error("SolanaScan wallet prepare error, wallet=" + wallet + ": " + e.getMessage(), e);
                }
            }

            // 3. 批量拉取到期 ATA 游標之後的新簽名；整批失敗全部降級單查。
            // 3. Batch-query new signatures; on whole-batch failure fall back to per-ATA.
            Map<String, List<JSONObject>> batchEntries = new HashMap<>();
            List<WalletCtx> batchWallets = new ArrayList<>();
            List<WalletCtx> fallbackWallets = new ArrayList<>(sequentialTargets);
            if (!batchTargets.isEmpty()) {
                Map<String, String> ataUntil = new LinkedHashMap<>();
                for (WalletCtx ctx : batchTargets) {
                    ataUntil.putIfAbsent(ctx.ata, ctx.cursor);
                }
                Map<String, List<JSONObject>> resp = solanaService.getSignaturesForAddressBatch(ataUntil, SIG_PAGE_LIMIT);
                if (resp == null || resp.isEmpty()) {
                    log.error("SolanaScan batch signature query failed, fallback to sequential, count=" + batchTargets.size());
                    fallbackWallets.addAll(batchTargets);
                } else {
                    batchEntries = resp;
                    for (WalletCtx ctx : batchTargets) {
                        List<JSONObject> entries = batchEntries.get(ctx.ata);
                        if (entries == null) {
                            fallbackWallets.add(ctx);
                        } else if (entries.isEmpty()) {
                            ctx.runtime.fullRounds = 0;
                        } else if (entries.size() >= SIG_PAGE_LIMIT) {
                            fallbackWallets.add(ctx);
                        } else {
                            ctx.runtime.fullRounds = 0;
                            batchWallets.add(ctx);
                        }
                    }
                }
            }

            // 4. 匯總待查簽名（跨錢包去重；失敗交易不產生轉賬，無需查詢）。
            // 4. Collect signatures to query (dedup across wallets; failed txs produce no transfer).
            Set<String> signatures = new LinkedHashSet<>();
            for (WalletCtx ctx : batchWallets) {
                for (JSONObject entry : batchEntries.get(ctx.ata)) {
                    String sig = entry.getString("signature");
                    if (sig != null && !sig.isEmpty() && entry.get("err") == null) {
                        signatures.add(sig);
                    }
                }
            }
            sigCount = signatures.size();

            // 5. 批量拉取交易詳情；整批失敗時降級為逐筆查詢。
            // 5. Batch-query transaction details; on failure fall back to per-tx.
            Map<String, SolanaService.TxQueryResult> txMap = null;
            if (!signatures.isEmpty()) {
                txMap = solanaService.getTransactionBatch(signatures);
                if (txMap == null || txMap.isEmpty()) {
                    log.error("SolanaScan batch tx query failed, fallback to per-tx, sigs=" + signatures.size());
                }
            }

            // 6. 逐錢包解析入賬：降級錢包走單錢包路徑；批量錢包復用預取詳情。
            // 6. Parse per wallet: fallback wallets use the single-wallet path; batch wallets reuse prefetched details.
            for (WalletCtx ctx : fallbackWallets) {
                if (solanaService.isRateLimited()) {
                    break;
                }
                ScanResult r = scanOneAta(ctx.wallet, ctx.ata);
                if (r.failed) {
                    failed++;
                    continue;
                }
                if (r.hasMore || r.pageFull) {
                    recordFullRound(ctx);
                } else {
                    ctx.runtime.fullRounds = 0;
                }
                totalRelated += r.related;
                totalMatched += r.matched;
                hasMore = hasMore || r.hasMore;
            }
            for (WalletCtx ctx : batchWallets) {
                ScanResult r = processEntries(ctx.wallet, ctx.ata, ctx.cursor, batchEntries.get(ctx.ata), txMap);
                if (r.failed) {
                    failed++;
                    continue;
                }
                ctx.runtime.fullRounds = 0;
                totalRelated += r.related;
                totalMatched += r.matched;
                hasMore = hasMore || r.hasMore;
            }

            log.debug("SolanaScan round: wallets={}, batch={}, sequential={}, sigs={}, related={}, matched={}, hasMore={}, failed={}, skipped={}",
                    systemWallets.size(), batchWallets.size(), fallbackWallets.size(), sigCount,
                    totalRelated, totalMatched, hasMore, failed, skipped);
        } catch (Exception e) {
            log.error("scanSolanaBlockchain error: " + e.getMessage(), e);
        }
    }

    /**
     * 單 ATA 一輪掃描結果。
     * Single-ATA scan result.
     */
    private static class ScanResult {
        int related;
        int matched;
        boolean hasMore;
        boolean pageFull;
        boolean failed;
    }

    /**
     * 一輪掃描中的錢包上下文。
     * Wallet context in a round.
     */
    private static class WalletCtx {
        final String wallet;
        final String ata;
        final String cursor;
        final WalletRuntime runtime;

        WalletCtx(String wallet, String ata, String cursor, WalletRuntime runtime) {
            this.wallet = wallet;
            this.ata = ata;
            this.cursor = cursor;
            this.runtime = runtime;
        }
    }

    /**
     * 錢包級運行時狀態（僅熔斷生效期間影響調度）。
     * Per-wallet runtime state.
     */
    private static class WalletRuntime {
        int fullRounds = 0;
        long cooldownUntil = 0;
    }

    /**
     * 拉滿輪計次：連續達閾值時熔斷，冷卻期內退出輪詢。
     * Count full rounds; fuse when the threshold is hit.
     */
    private void recordFullRound(WalletCtx ctx) {
        SolanaScanProperties.Scan scan = solanaScanProperties.getScan();
        SolanaScanProperties.Fuse fuse = scan.getFuse();
        ctx.runtime.fullRounds++;
        if (fuse.isEnabled() && ctx.runtime.fullRounds >= fuse.getRounds()) {
            ctx.runtime.fullRounds = 0;
            ctx.runtime.cooldownUntil = System.currentTimeMillis() + fuse.getCooldownMinutes() * 60 * 1000L;
            log.error("SOLANA_SCAN_WALLET_FUSED wallet=" + ctx.wallet + ", ata=" + ctx.ata
                    + ", " + fuse.getRounds() + " consecutive full pages, cooldown " + fuse.getCooldownMinutes() + " min (suspected high-frequency wallet)");
        }
    }

    /**
     * 掃描單個 ATA（串行兜底路徑）：拉取游標之後的新簽名（含翻頁/回溯），逐筆查詢並解析入賬。
     * Scan a single ATA (sequential fallback).
     */
    private ScanResult scanOneAta(String wallet, String ata) {
        ScanResult result = new ScanResult();
        String cursor = cursorCache.getOrDefault(ata, "");
        List<JSONObject> entries;
        boolean[] firstPageFull = {false};
        if (cursor.isEmpty()) {
            long minTs = System.currentTimeMillis() - solanaScanProperties.getScan().getBackScanMinutes() * 60 * 1000L;
            entries = fetchBackscanSignatures(ata, minTs);
        } else {
            entries = fetchSignaturesSince(ata, cursor, firstPageFull);
        }
        if (entries == null) {
            result.failed = true;
            return result;
        }
        if (entries.isEmpty()) {
            return result;
        }
        if (entries.size() >= SIG_PAGE_LIMIT * MAX_SIG_PAGES_PER_ROUND) {
            log.error("SolanaScan backlog exceeded cap, skip-forward. ata=" + ata + ", pages=" + MAX_SIG_PAGES_PER_ROUND);
            result.hasMore = true;
            result.pageFull = true;
        } else if (entries.size() >= SIG_PAGE_LIMIT || firstPageFull[0]) {
            result.pageFull = true;
        }
        return processEntries(wallet, ata, cursor, entries, null);
    }

    /**
     * 從舊到新解析簽名條目：提取 USDT 入賬、記錄並推進游標。
     * txMap 非空時復用批量預取詳情。
     * Parse entries oldest-to-newest.
     */
    private ScanResult processEntries(String wallet, String ata, String cursor,
                                      List<JSONObject> entries, Map<String, SolanaService.TxQueryResult> txMap) {
        ScanResult result = new ScanResult();
        for (int i = entries.size() - 1; i >= 0; i--) {
            JSONObject entry = entries.get(i);
            String sig = entry == null ? null : entry.getString("signature");
            if (sig == null || sig.isEmpty()) {
                continue;
            }
            if (entry.get("err") != null) {
                continue; // 失敗交易不產生轉賬。Failed txs produce no transfer.
            }
            if (!processedTxHashes.add(sig)) {
                continue;
            }
            SolanaService.TxQueryResult txr = txMap != null ? txMap.get(sig) : solanaService.getTransaction(sig);
            if (txr == null || txr.rpcFailed) {
                log.error("SolanaScan getTransaction failed, keep cursor. ata=" + ata + ", sig=" + sig);
                result.failed = true;
                return result; // 保留游標。Keep cursor.
            }
            if (txr.tx == null) {
                continue; // 鏈上不可用，跳過。Unavailable on chain, skip.
            }
            BigDecimal amount = solanaService.parseIncomingUsdt(txr.tx, wallet);
            if (amount == null || amount.signum() <= 0) {
                continue;
            }
            Long chainTs = txr.tx.getLong("blockTime");
            if (chainTs == null) {
                chainTs = entry.getLong("blockTime");
            }
            TransferEvent event = new TransferEvent(
                    Chain.SOLANA,
                    extractFeePayer(txr.tx),
                    wallet,
                    amount,
                    sig,
                    chainTs == null ? null : chainTs * 1000L);
            transferRecordStore.add(event);
            notifyListeners(event);
            result.related++;
            result.matched++;
        }

        String newCursor = entries.get(0).getString("signature");
        if (newCursor != null && !newCursor.isEmpty() && !newCursor.equals(cursor)) {
            cursorCache.put(ata, newCursor);
        }
        return result;
    }

    /**
     * 拉取比游標更新的簽名（newest first 分頁）。
     * Fetch signatures newer than the cursor (newest-first paging).
     */
    private List<JSONObject> fetchSignaturesSince(String ata, String cursor, boolean[] firstPageFull) {
        List<JSONObject> collected = new ArrayList<>();
        String before = null;
        for (int page = 0; page < MAX_SIG_PAGES_PER_ROUND; page++) {
            List<JSONObject> batch = solanaService.getSignaturesForAddress(ata, cursor, before, SIG_PAGE_LIMIT);
            if (batch == null) {
                return null;
            }
            if (batch.isEmpty()) {
                break;
            }
            if (page == 0 && batch.size() >= SIG_PAGE_LIMIT) {
                firstPageFull[0] = true;
            }
            collected.addAll(batch);
            if (batch.size() < SIG_PAGE_LIMIT) {
                break;
            }
            before = batch.get(batch.size() - 1).getString("signature");
        }
        return collected;
    }

    /**
     * 首次掃描：從鏈頭向更舊方向回溯，收集時間 &gt;= minTs 的簽名。
     * First scan: back-scan from head, collect signatures with time >= minTs.
     */
    private List<JSONObject> fetchBackscanSignatures(String ata, long minTs) {
        List<JSONObject> collected = new ArrayList<>();
        String before = null;
        for (int page = 0; page < MAX_SIG_PAGES_PER_ROUND; page++) {
            List<JSONObject> batch = solanaService.getSignaturesForAddress(ata, null, before, SIG_PAGE_LIMIT);
            if (batch == null) {
                return null;
            }
            if (batch.isEmpty()) {
                break;
            }
            for (JSONObject item : batch) {
                if (item == null) {
                    continue;
                }
                Long bt = item.getLong("blockTime");
                if (bt != null && bt * 1000L < minTs) {
                    return collected;
                }
                collected.add(item);
            }
            if (batch.size() < SIG_PAGE_LIMIT) {
                break;
            }
            before = batch.get(batch.size() - 1).getString("signature");
        }
        return collected;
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

    /**
     * 提取手續費支付者（通常即發起轉賬的錢包地址）。
     * Extract the fee payer (usually the sender).
     */
    private String extractFeePayer(JSONObject tx) {
        try {
            JSONArray accountKeys = tx.getJSONObject("transaction")
                    .getJSONObject("message")
                    .getJSONArray("accountKeys");
            if (accountKeys == null || accountKeys.isEmpty()) {
                return null;
            }
            JSONObject first = accountKeys.getJSONObject(0);
            return first != null ? first.getString("pubkey") : null;
        } catch (Exception e) {
            return null;
        }
    }
}
