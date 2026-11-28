package com.sunhood.service;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import com.sunhood.config.TronScanProperties;
import com.sunhood.model.Chain;
import com.sunhood.model.TransferEvent;
import com.sunhood.util.TronAddressUtil;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestTemplate;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * TronGrid 客戶端：按時間窗拉取 USDT(TRC20) 合約的 Transfer 事件並解析。
 * TronGrid client: fetches and parses USDT(TRC20) contract Transfer events within a time window.
 */
@Slf4j
@Service
public class TronGridService {

    /**
     * USDT 小數位（TRC20）。
     * USDT decimals (TRC20).
     */
    private static final int USDT_DECIMALS = 6;

    /**
     * 事件單頁最大條數（TronGrid 上限 200）。
     * Max events per page (TronGrid limit is 200).
     */
    private static final int EVENTS_PAGE_LIMIT = 200;

    /**
     * 事件查詢 IO 異常（讀超時等）單頁最大嘗試次數。
     * Max attempts per page for IO errors (read timeout, etc.).
     */
    private static final int EVENT_QUERY_MAX_ATTEMPTS = 3;

    /**
     * 事件查詢 IO 異常重試間隔（毫秒）。
     * Retry interval in milliseconds for event-query IO errors.
     */
    private static final long EVENT_QUERY_RETRY_DELAY_MS = 2_000L;

    private final RestTemplate restTemplate;
    private final TronScanProperties properties;

    public TronGridService(TronScanProperties properties) {
        this.properties = properties;
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(10_000);
        // 事件翻頁查詢響應體較大，TronGrid（尤其 Nile 測試網）偶發慢響應，10s 讀超時易觸發 SocketTimeoutException。
        // Event paging responses can be large and TronGrid (especially the Nile testnet) is occasionally slow,
        // so a 10s read timeout can easily trigger SocketTimeoutException; use a longer read timeout instead.
        factory.setReadTimeout(30_000);
        this.restTemplate = new RestTemplate(factory);
    }

    /**
     * 時間窗事件查詢結果。
     * Time-window event query result.
     */
    public static class TransferEventsResult {
        /**
         * 已拉取的轉賬事件（from/to/amount/txHash/timestamp）。
         * Fetched transfer events (from/to/amount/txHash/timestamp).
         */
        public final List<TransferEvent> events = new ArrayList<>();
        /**
         * true=達到翻頁上限且可能仍有更多事件（調用方應從 maxTimestamp 繼續）。
         * true=paging limit reached and more events may remain (caller should continue from maxTimestamp).
         */
        public boolean hasMore;
        /**
         * 已拉取事件中的最大 block_timestamp；無事件時等於傳入的 minTimestamp。
         * Max block_timestamp among fetched events; equals the given minTimestamp when there are none.
         */
        public long maxTimestamp;
        /**
         * 本次調用實際拉取的頁數（每頁上限 200），供掃描側過程日誌/耗時分析。
         * Pages actually fetched in this call (200/page), for scan-side progress logging / latency analysis.
         */
        public int pages;

        private TransferEventsResult(long minTimestamp) {
            this.maxTimestamp = minTimestamp;
        }
    }

    /**
     * 時間窗查詢 USDT Transfer 事件（自動按 fingerprint 翻頁到上限）。
     * Queries USDT Transfer events in a time window (auto-pages via fingerprint up to the limit).
     * <p>
     * TronGrid: GET /v1/contracts/{contract}/events?event_name=Transfer
     * &min_block_timestamp=T1&max_block_timestamp=T2&order_by=block_timestamp,asc&only_confirmed=true&limit=200
     * <p>
     * 注意：order_by 必須顯式指定 asc——TronGrid 默認 desc（倒序），否則 fingerprint 翻頁方向與追趕方向相反，會跳過積壓區間。
     * Note: order_by must be explicitly asc — TronGrid defaults to desc; otherwise the fingerprint paging direction
     * is opposite to the catch-up direction and the backlog range would be skipped.
     * min/max_block_timestamp 實測均為閉區間（≥ / ≤）。
     * Both min/max_block_timestamp are inclusive (>= / <=).
     * only_confirmed=true：只取已固化事件（約 19 塊 ≈ 57s），規避未固化交易回滾導致的入賬不一致。
     * only_confirmed=true: only take finalized events (~19 blocks ≈ 57s) to avoid inconsistent credits from reverted txs.
     *
     * @param minTimestamp 起始時間（毫秒，閉區間 ≥）。
     * Start time in ms (inclusive >=).
     * @param maxTimestamp 截止時間（毫秒，閉區間 ≤），一般傳安全邊界（now - SAFETY_LAG）。
     * End time in ms (inclusive <=), usually the safety boundary (now - SAFETY_LAG).
     * @param maxPages     單次調用最多翻頁數（每頁 200 條）。
     * Max pages per call (200 events/page).
     * @return 查詢結果；null 表示查詢失敗（調用方應保留進度重試）。
     * Query result; null means failure (caller should keep progress and retry).
     */
    public TransferEventsResult queryTransferEventsSince(long minTimestamp, long maxTimestamp, int maxPages) {
        TransferEventsResult result = new TransferEventsResult(minTimestamp);
        String baseUrl = properties.getGridUrl() + "/v1/contracts/" + properties.getUsdtContract()
                + "/events?event_name=Transfer"
                + "&min_block_timestamp=" + minTimestamp
                + "&max_block_timestamp=" + maxTimestamp
                + "&order_by=block_timestamp,asc"
                + "&only_confirmed=true"
                + "&limit=" + EVENTS_PAGE_LIMIT;

        HttpHeaders headers = new HttpHeaders();
        headers.set("Accept", "application/json");
        headers.set("TRON-PRO-API-KEY", properties.getApiKey());
        HttpEntity<Void> entity = new HttpEntity<>(headers);

        String fingerprint = null;
        int page = 0;
        try {
            while (true) {
                String url = fingerprint == null ? baseUrl
                        : baseUrl + "&fingerprint=" + URLEncoder.encode(fingerprint, StandardCharsets.UTF_8);
                ResponseEntity<String> response = exchangeGetWithRetry(url, entity);
                if (!response.getStatusCode().is2xxSuccessful() || response.getBody() == null) {
                    log.error("Query events failed, minTs={}, code={}", minTimestamp, response.getStatusCode().value());
                    return null;
                }
                JSONObject json = JSON.parseObject(response.getBody());
                if (!json.getBooleanValue("success")) {
                    log.error("Query events failed, minTs={}, body={}", minTimestamp, response.getBody());
                    return null;
                }
                JSONArray dataArray = json.getJSONArray("data");
                boolean empty = dataArray == null || dataArray.isEmpty();
                result.pages++;
                if (!empty) {
                    for (int i = 0; i < dataArray.size(); i++) {
                        JSONObject event = dataArray.getJSONObject(i);
                        Long tmpTs = event.getLong("block_timestamp");
                        if (tmpTs != null && tmpTs > result.maxTimestamp) {
                            result.maxTimestamp = tmpTs;
                        }
                        TransferEvent record = parseTransferEvent(event);
                        if (record != null) {
                            result.events.add(record);
                        }
                    }
                }

                // fingerprint 翻頁（時間窗內事件數超過單頁上限時繼續拉取）。
                // Paging via fingerprint (keep fetching when the window has more events than one page).
                JSONObject meta = json.getJSONObject("meta");
                String next = meta != null ? meta.getString("fingerprint") : null;
                if (empty || next == null || next.isEmpty()) {
                    return result;
                }
                if (++page >= maxPages) {
                    // 達到單輪上限：標記仍有後續，調用方從 maxTimestamp 繼續。
                    // Reached the per-round limit: mark that more remain, and the caller continues from maxTimestamp.
                    result.hasMore = true;
                    return result;
                }
                fingerprint = next;
            }
        } catch (Exception e) {
            log.error("Query events error, minTs={}: {}", minTimestamp, e.getMessage(), e);
            return null;
        }
    }

    /**
     * GET 請求對 IO 異常（讀超時/連接中斷）做有限重試：
     * 單頁超時不應導致整輪 fingerprint 翻頁作廢，重試若干次仍失敗才向上拋出（由調用方保留進度、下輪重掃）。
     * Retries GET requests on IO errors (read timeout / connection reset) a bounded number of times:
     * a single-page timeout should not invalidate the whole fingerprint paging round; only after several
     * failures does it throw upward (so the caller keeps progress and rescans next round).
     */
    private ResponseEntity<String> exchangeGetWithRetry(String url, HttpEntity<Void> entity) {
        ResourceAccessException lastError = null;
        for (int attempt = 1; attempt <= EVENT_QUERY_MAX_ATTEMPTS; attempt++) {
            try {
                return restTemplate.exchange(url, HttpMethod.GET, entity, String.class);
            } catch (ResourceAccessException e) {
                lastError = e;
                log.warn("TronGrid IO error, attempt={}/{}: {}", attempt, EVENT_QUERY_MAX_ATTEMPTS, e.getMessage());
                if (attempt < EVENT_QUERY_MAX_ATTEMPTS) {
                    try {
                        Thread.sleep(EVENT_QUERY_RETRY_DELAY_MS);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        break;
                    }
                }
            }
        }
        throw lastError;
    }

    /**
     * 解析單條 Transfer 事件。
     * Parses a single Transfer event.
     * TronGrid /v1/contracts/{contract}/events 返回格式。
     * TronGrid /v1/contracts/{contract}/events response format:
     * { "block_number":123, "block_timestamp":1690000000000, "transaction_id":"...",
     *   "result":{ "from":"T...", "to":"T...", "value":"1000000" } }
     */
    private TransferEvent parseTransferEvent(JSONObject event) {
        try {
            JSONObject txResult = event.getJSONObject("result");
            if (txResult == null) {
                return null;
            }

            // 兼容命名鍵與索引鍵兩種格式。
            // Support both named-key and indexed-key formats.
            String from = txResult.getString("from");
            if (from == null) {
                from = txResult.getString("0");
            }
            String to = txResult.getString("to");
            if (to == null) {
                to = txResult.getString("1");
            }
            String rawValue = txResult.getString("value");
            if (rawValue == null) {
                rawValue = txResult.getString("2");
            }
            if (from == null || to == null || rawValue == null) {
                return null;
            }

            BigDecimal amount = new BigDecimal(rawValue)
                    .divide(BigDecimal.TEN.pow(USDT_DECIMALS), USDT_DECIMALS, RoundingMode.DOWN);

            String txHash = event.getString("transaction_id");
            if (txHash == null || txHash.isEmpty()) {
                return null;
            }

            return new TransferEvent(
                    Chain.TRON,
                    TronAddressUtil.normalizeAddress(from),
                    TronAddressUtil.normalizeAddress(to),
                    amount,
                    txHash,
                    event.getLong("block_timestamp"));
        } catch (Exception e) {
            log.warn("Parse transfer event error: {}", e.getMessage());
            return null;
        }
    }
}
