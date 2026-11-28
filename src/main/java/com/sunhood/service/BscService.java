package com.sunhood.service;

import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import com.sunhood.config.BscScanProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestTemplate;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * BSC USDT(BEP-20) 入賬查詢服務：通過標準 EVM JSON-RPC（eth_getLogs / eth_blockNumber / eth_getBlockByNumber）查詢入賬。
 * BSC USDT(BEP-20) incoming-transfer query service: queries via standard EVM JSON-RPC (eth_getLogs / eth_blockNumber / eth_getBlockByNumber).
 * <p>
 * 與波場/Solana 的差異：eth_getLogs 支持 topics[2]（收款地址）數組過濾，一次請求覆蓋全部監聽錢包；
 * 進度模型為區塊高度游標（log 無鏈上時間戳，需按 blockNumber 反查區塊頭，帶 LRU 緩存）；
 * USDT(BEP-20) 為 18 位小數；EVM 地址大小寫無關，統一 toLowerCase 歸一。
 * Difference vs Tron/Solana: eth_getLogs supports topics[2] (recipient) array filtering so one request covers all watched wallets;
 * progress is a block-height cursor (logs have no on-chain timestamp, so block headers are looked up, with an LRU cache);
 * USDT(BEP-20) has 18 decimals; EVM addresses are case-insensitive and normalized to lower-case.
 */
@Slf4j
@Service
public class BscService {

    private final BscScanProperties properties;

    /**
     * USDT(BEP-20) 小數位：18（不同於 TRON/SPL 的 6）。
     * USDT(BEP-20) decimals: 18 (unlike 6 for TRON/SPL).
     */
    private static final int USDT_DECIMALS = 18;

    /**
     * Transfer(address indexed from, address indexed to, uint256 value) 事件話題 0。
     * Transfer event topic0.
     */
    private static final String TOPIC0_TRANSFER = "0xddf252ad1be2c89b69c2b068fc378daa952ba7f163c4a11628f55a4df523b3ef";

    /**
     * EVM 地址格式：0x + 40 位十六進制。
     * EVM address format: 0x + 40 hex chars.
     */
    private static final Pattern ADDRESS_PATTERN = Pattern.compile("^0x[0-9a-fA-F]{40}$");

    /**
     * 瞬時退避基礎時長（期內掃描任務本輪直接跳過）。
     * Transient backoff base duration (scan task skips the round during it).
     */
    private static final long RATE_LIMIT_BACKOFF_MS = 15 * 1000L;

    /**
     * 退避時長上限：端點持續不可用時最多每 10 分鐘重試並打一條日誌，避免刷屏。
     * Backoff cap: at most one retry per 10 min when the endpoint stays down.
     */
    private static final long RATE_LIMIT_BACKOFF_MAX_MS = 10 * 60 * 1000L;

    /**
     * 退避翻倍的最大移位。
     * Max shift for backoff doubling.
     */
    private static final int MAX_BACKOFF_SHIFT = 6;

    /**
     * 區塊頭緩存容量（blockNumber → 鏈上時間戳）。
     * Block header cache capacity (blockNumber -> on-chain timestamp).
     */
    private static final int BLOCK_TS_CACHE_SIZE = 512;

    /**
     * eth_getLogs topics[2] 單次請求的地址數上限。
     * Max addresses per eth_getLogs topics[2] request.
     */
    private static final int TOPIC_ADDRESS_CHUNK_SIZE = 50;

    private final RestTemplate restTemplate;

    /**
     * 瞬時退避截止時間（毫秒），0=正常。
     * Transient backoff deadline (ms), 0 = normal.
     */
    private volatile long rateLimitedUntil = 0;

    /**
     * 連續退避次數，用於逐次拉長退避間隔；任意一次成功響應即歸零。
     * Consecutive backoff count; reset on any success.
     */
    private volatile int backoffLevel = 0;

    /**
     * 區塊號 → 區塊時間戳（秒）LRU 緩存。
     * blockNumber -> block timestamp (seconds) LRU cache.
     */
    private final LinkedHashMap<Long, Long> blockTsCache = new LinkedHashMap<>(64, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<Long, Long> eldest) {
            return size() > BLOCK_TS_CACHE_SIZE;
        }
    };

    public BscService(BscScanProperties properties) {
        this.properties = properties;
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(10_000);
        factory.setReadTimeout(15_000);
        this.restTemplate = new RestTemplate(factory);
    }

    /**
     * 瞬時退避中（掃描任務應跳過本輪，不動游標）。
     * In transient backoff (scan task should skip this round).
     */
    public boolean isRateLimited() {
        return System.currentTimeMillis() < rateLimitedUntil;
    }

    /**
     * 單條 BSC 轉賬日誌解析結果。
     * A single parsed BSC transfer log.
     */
    public static class BscTransferLog {
        public String from;
        public String to;
        public String amount;
        public String txHash;
        public long blockNumber;
    }

    /**
     * 獲取鏈頭區塊高度（eth_blockNumber）。
     * Get latest block number (eth_blockNumber).
     */
    public long getLatestBlockNumber() {
        JSONObject resp = rpcCall("eth_blockNumber", new JSONArray());
        if (resp == null) {
            return -1;
        }
        if (resp.get("error") != null) {
            reportRpcError("eth_blockNumber", resp.get("error"), "");
            return -1;
        }
        long latest = parseHexLong(resp.getString("result"));
        if (latest < 0) {
            log.error("bsc eth_blockNumber unexpected result: " + resp.get("result"));
        }
        return latest;
    }

    /**
     * 批量查詢多個錢包在 (fromBlock, toBlock] 區間內收到的 USDT 轉賬（eth_getLogs topics[2] 地址數組 OR 過濾）。
     * Query incoming USDT transfers for multiple wallets in (fromBlock, toBlock] (eth_getLogs topics[2] OR filter).
     *
     * @return 轉賬日誌列表（跨分片合併）；null 表示任一分片 RPC 失敗（調用方保留游標整體重試）。
     *         Transfer log list (merged across chunks); null if any chunk fails (caller keeps cursor and retries).
     */
    public List<BscTransferLog> queryIncomingTransfersBatch(List<String> walletAddresses, long fromBlock, long toBlock) {
        List<String> wallets = normalizeWallets(walletAddresses);
        if (wallets.isEmpty()) {
            return new ArrayList<>();
        }
        List<BscTransferLog> result = new ArrayList<>();
        for (int i = 0; i < wallets.size(); i += TOPIC_ADDRESS_CHUNK_SIZE) {
            List<String> chunk = wallets.subList(i, Math.min(i + TOPIC_ADDRESS_CHUNK_SIZE, wallets.size()));
            List<BscTransferLog> logs = queryIncomingTransfersChunk(chunk, fromBlock, toBlock);
            if (logs == null) {
                return null;
            }
            result.addAll(logs);
        }
        return result;
    }

    /**
     * 查詢指定區塊的鏈上時間戳（秒，eth_getBlockByNumber，帶 LRU 緩存）。
     * Get a block's on-chain timestamp (seconds, with LRU cache).
     */
    public Long getBlockTimestamp(long blockNumber) {
        Long cached;
        synchronized (blockTsCache) {
            cached = blockTsCache.get(blockNumber);
        }
        if (cached != null) {
            return cached;
        }
        JSONArray params = new JSONArray();
        params.add("0x" + Long.toHexString(blockNumber));
        params.add(false);
        JSONObject resp = rpcCall("eth_getBlockByNumber", params);
        if (resp == null) {
            return null;
        }
        if (resp.get("error") != null) {
            reportRpcError("eth_getBlockByNumber", resp.get("error"), "block=" + blockNumber);
            return null;
        }
        JSONObject block = resp.getJSONObject("result");
        if (block == null) {
            return null;
        }
        Long ts = parseHexLongOrNull(block.getString("timestamp"));
        if (ts == null) {
            return null;
        }
        synchronized (blockTsCache) {
            blockTsCache.put(blockNumber, ts);
        }
        return ts;
    }

    /**
     * 校驗 BSC 地址格式（0x + 40 hex）。
     * Validate BSC address format.
     */
    public boolean isValidAddress(String address) {
        return address != null && ADDRESS_PATTERN.matcher(address.trim()).matches();
    }

    /**
     * 地址歸一化：trim + toLowerCase。
     * Normalize address: trim + toLowerCase.
     */
    public String normalizeAddress(String address) {
        if (address == null || address.trim().isEmpty()) {
            return null;
        }
        return address.trim().toLowerCase();
    }

    // ==================== 內部方法 / Internal methods ====================

    private List<BscTransferLog> queryIncomingTransfersChunk(List<String> wallets, long fromBlock, long toBlock) {
        JSONObject filter = new JSONObject();
        filter.put("address", properties.getUsdtContract());
        JSONArray topics = new JSONArray();
        topics.add(TOPIC0_TRANSFER);
        topics.add(null); // from 任意 / any from
        JSONArray toTopics = new JSONArray();
        for (String wallet : wallets) {
            toTopics.add(padAddressToTopic(wallet));
        }
        topics.add(toTopics);
        filter.put("topics", topics);
        filter.put("fromBlock", "0x" + Long.toHexString(fromBlock + 1));
        filter.put("toBlock", "0x" + Long.toHexString(toBlock));

        JSONArray params = new JSONArray();
        params.add(filter);
        JSONObject resp = rpcCall("eth_getLogs", params);
        if (resp == null) {
            return null;
        }
        if (resp.get("error") != null) {
            reportRpcError("eth_getLogs", resp.get("error"),
                    "wallets=" + wallets.size() + ", range=(" + fromBlock + "," + toBlock + "]");
            return null;
        }
        List<BscTransferLog> result = new ArrayList<>();
        JSONArray logs = resp.getJSONArray("result");
        if (logs == null || logs.isEmpty()) {
            return result;
        }
        for (int i = 0; i < logs.size(); i++) {
            BscTransferLog transfer = parseLog(logs.getJSONObject(i));
            if (transfer != null) {
                result.add(transfer);
            }
        }
        return result;
    }

    private List<String> normalizeWallets(List<String> walletAddresses) {
        List<String> wallets = new ArrayList<>();
        if (walletAddresses == null) {
            return wallets;
        }
        for (String address : walletAddresses) {
            String wallet = normalizeAddress(address);
            if (wallet == null || !ADDRESS_PATTERN.matcher(wallet).matches()) {
                log.warn("bsc queryIncomingTransfersBatch skip invalid wallet: " + address);
                continue;
            }
            if (!wallets.contains(wallet)) {
                wallets.add(wallet);
            }
        }
        return wallets;
    }

    /**
     * 解析單條 Transfer 日誌。
     * Parse a single Transfer log.
     */
    private BscTransferLog parseLog(JSONObject logItem) {
        try {
            if (logItem == null || Boolean.TRUE.equals(logItem.getBoolean("removed"))) {
                return null;
            }
            String txHash = logItem.getString("transactionHash");
            Long blockNumber = parseHexLongOrNull(logItem.getString("blockNumber"));
            String data = logItem.getString("data");
            JSONArray topics = logItem.getJSONArray("topics");
            if (txHash == null || blockNumber == null || data == null || topics == null || topics.size() < 3) {
                return null;
            }
            String from = topicToAddress(topics.getString(1));
            String to = topicToAddress(topics.getString(2));
            if (to == null) {
                return null;
            }
            BigInteger raw = new BigInteger(data.substring(2), 16);
            if (raw.signum() <= 0) {
                return null;
            }
            BigDecimal amount = new BigDecimal(raw)
                    .divide(BigDecimal.TEN.pow(USDT_DECIMALS), USDT_DECIMALS, RoundingMode.DOWN);

            BscTransferLog transfer = new BscTransferLog();
            transfer.from = from;
            transfer.to = to;
            transfer.amount = amount.toPlainString();
            transfer.txHash = txHash;
            transfer.blockNumber = blockNumber;
            return transfer;
        } catch (Exception e) {
            log.warn("Parse bsc transfer log error: " + e.getMessage());
            return null;
        }
    }

    /**
     * JSON-RPC 調用（transport/HTTP 層失敗返回 null；協議層 error 由調用方判斷）。
     * JSON-RPC call (transport failure returns null; protocol error handled by caller).
     */
    private JSONObject rpcCall(String method, JSONArray params) {
        JSONObject body = new JSONObject();
        body.put("jsonrpc", "2.0");
        body.put("id", 1);
        body.put("method", method);
        body.put("params", params);

        HttpHeaders headers = new HttpHeaders();
        headers.set("Content-Type", "application/json");
        HttpEntity<String> entity = new HttpEntity<>(body.toJSONString(), headers);
        try {
            ResponseEntity<String> response = restTemplate.exchange(properties.getRpcUrl(), HttpMethod.POST, entity, String.class);
            if (!response.getStatusCode().is2xxSuccessful() || response.getBody() == null) {
                markLimited("BSC RPC failed, method=" + method + ", code=" + response.getStatusCode().value());
                return null;
            }
            JSONObject json = JSONObject.parseObject(response.getBody());
            // HTTP 200 但 body 帶 JSON-RPC error 不算恢復（如公共端點對 eth_getLogs 的 -32005 limit exceeded）。
            // HTTP 200 with a JSON-RPC error is not a recovery (e.g. public nodes' -32005 limit exceeded for eth_getLogs).
            if (json != null && json.get("error") == null) {
                onRpcSuccess();
            }
            return json;
        } catch (HttpStatusCodeException e) {
            markLimited("BSC RPC http error, method=" + method + ", code=" + e.getStatusCode().value());
            return null;
        } catch (ResourceAccessException e) {
            markLimited("BSC RPC unreachable, method=" + method + ": " + e.getMessage());
            return null;
        } catch (Exception e) {
            markLimited("BSC RPC exception, method=" + method + ": " + e.getMessage());
            return null;
        }
    }

    /**
     * 任意一次成功響應即認為限流狀態已恢復。
     * Any successful response resets the rate-limit state.
     */
    private void onRpcSuccess() {
        rateLimitedUntil = 0;
        backoffLevel = 0;
    }

    /**
     * 進入並加深瞬時退避：15s → 30s → 60s …… 封頂 {@link #RATE_LIMIT_BACKOFF_MAX_MS}。
     * Enter/deepen transient backoff up to the cap.
     */
    private void markLimited(String message) {
        long backoffMs = Math.min(RATE_LIMIT_BACKOFF_MS << Math.min(backoffLevel, MAX_BACKOFF_SHIFT),
                RATE_LIMIT_BACKOFF_MAX_MS);
        backoffLevel++;
        rateLimitedUntil = System.currentTimeMillis() + backoffMs;
        log.warn(message + ", backoff " + backoffMs + "ms");
    }

    /**
     * 記錄 JSON-RPC 協議層錯誤（HTTP 200 但響應體帶 error）。
     * Report a JSON-RPC protocol-level error.
     */
    private void reportRpcError(String method, Object error, String context) {
        String where = context == null || context.isEmpty() ? "" : ", " + context;
        markLimited("bsc " + method + (isLimitError(error) ? " limited" : " failed")
                + where + ", error=" + error);
    }

    /**
     * 是否屬於「重試無用、需要退避」的限額類錯誤。
     * Whether the error is a "retry useless, need backoff" limit-class error.
     */
    private static boolean isLimitError(Object error) {
        if (error == null) {
            return false;
        }
        try {
            JSONObject obj = error instanceof JSONObject ? (JSONObject) error
                    : JSONObject.parseObject(String.valueOf(error));
            if (obj == null) {
                return false;
            }
            Integer code = obj.getInteger("code");
            if (code != null && (code == -32005 || code == -32004)) {
                return true;
            }
            String msg = obj.getString("message");
            if (msg == null) {
                return false;
            }
            String lower = msg.toLowerCase();
            return lower.contains("limit") || lower.contains("rate") || lower.contains("exceed")
                    || lower.contains("too large") || lower.contains("range");
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * 地址左補 0 填充為 32 字節 topic 值（小寫）。
     * Left-pad an address to a 32-byte topic value (lower-case).
     */
    private static String padAddressToTopic(String address) {
        return "0x" + "0".repeat(24) + address.substring(2);
    }

    /**
     * topics 值（32 字節 hex）取後 40 位還原為地址（小寫）。
     * Recover the address from the last 40 hex chars of a topic.
     */
    private static String topicToAddress(String topic) {
        if (topic == null || topic.length() < 40) {
            return null;
        }
        return "0x" + topic.substring(topic.length() - 40).toLowerCase();
    }

    private static long parseHexLong(String hex) {
        Long v = parseHexLongOrNull(hex);
        return v == null ? -1L : v;
    }

    private static Long parseHexLongOrNull(String hex) {
        if (hex == null || !hex.startsWith("0x") || hex.length() < 3) {
            return null;
        }
        try {
            return Long.parseLong(hex.substring(2), 16);
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
