package com.sunhood.service;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import com.sunhood.config.SolanaScanProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.RestTemplate;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Solana USDT(SPL) 入賬查詢服務：通過 JSON-RPC 查詢指定錢包 ATA 的 USDT 轉入記錄。
 * Solana USDT(SPL) incoming-transfer query service: queries USDT transfers into a wallet's ATA via JSON-RPC.
 * <p>
 * 與波場的差異：USDT 是 SPL 代幣，轉賬發生在 Token Account（ATA）上，需由 owner 錢包地址本地推導 ATA；
 * getSignaturesForAddress 按簽名翻頁（無時間窗接口），掃描游標是簽名；一筆交易可含多筆 USDT 轉賬，按 owner 聚合淨增額度。
 * Difference vs Tron: USDT is an SPL token; transfers happen on Token Accounts (ATA) derived from the owner wallet;
 * getSignaturesForAddress pages by signature (no time-window API), so the scan cursor is a signature;
 * a transaction may contain multiple USDT transfers aggregated by owner.
 */
@Slf4j
@Service
public class SolanaService {

    private final SolanaScanProperties properties;

    private static final int USDT_DECIMALS = 6;

    /**
     * PDA 派生哈希後綴（Solana 規範）。
     * PDA derivation hash suffix (Solana spec).
     */
    private static final byte[] PDA_MARKER = "ProgramDerivedAddress".getBytes(StandardCharsets.UTF_8);

    /**
     * 批量 RPC：簽名查詢單批最大條目數。
     * Batch RPC: max signatures-query items per batch.
     */
    private static final int SIG_BATCH_MAX_ITEMS = 50;

    /**
     * 批量 RPC：交易詳情單批最大條目數。
     * Batch RPC: max transaction-detail items per batch.
     */
    private static final int TX_BATCH_MAX_ITEMS = 20;

    /**
     * 普通 429 瞬時限流退避時長。
     * Transient 429 backoff duration.
     */
    private static final long RATE_LIMIT_BACKOFF_MS = 15 * 1000L;

    /**
     * Base58 編碼字符表。
     * Base58 alphabet.
     */
    private static final String BASE58_ALPHABET = "123456789ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz";

    // ed25519 曲線參數：p = 2^255 - 19，d = -121665/121666 mod p。
    // ed25519 curve parameters.
    private static final BigInteger ED25519_P = BigInteger.TWO.pow(255).subtract(BigInteger.valueOf(19));
    private static final BigInteger ED25519_D = BigInteger.valueOf(-121665)
            .multiply(BigInteger.valueOf(121666).modInverse(ED25519_P)).mod(ED25519_P);

    private final RestTemplate restTemplate;

    /**
     * 429 分類狀態：瞬時退避截止時間（毫秒），0=正常。
     * Transient backoff deadline (ms), 0 = normal.
     */
    private volatile long rateLimitedUntil = 0;

    /**
     * 429 分類狀態：免費檔 credits 耗盡標誌（請求被拒直到額度重置，持續重試無意義）。
     * Credits-exhausted flag.
     */
    private volatile boolean creditsExhausted = false;

    public SolanaService(SolanaScanProperties properties) {
        this.properties = properties;
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(10_000);
        factory.setReadTimeout(10_000);
        this.restTemplate = new RestTemplate(factory);
    }

    /**
     * 瞬時限流中（掃描任務應跳過本輪，不動游標）。
     * In transient rate-limit (scan task should skip this round).
     */
    public boolean isRateLimited() {
        return System.currentTimeMillis() < rateLimitedUntil;
    }

    /**
     * credits 耗盡（掃描任務應全局暫停；一次成功調用後自動恢復）。
     * Credits exhausted (scan should pause globally; recovers on success).
     */
    public boolean isCreditsExhausted() {
        return creditsExhausted;
    }

    /**
     * 單筆交易查詢結果。
     * Single transaction query result.
     */
    public static class TxQueryResult {
        public JSONObject tx;
        public boolean rpcFailed;
    }

    /**
     * 查詢某個地址（ATA）的新增簽名。
     * getSignaturesForAddress 返回按 slot 倒序（最新在前）。
     * Query new signatures for an address (ATA). getSignaturesForAddress returns newest-first.
     *
     * @param untilSig  只返回比該簽名更新的交易（游標）；null 表示從鏈頭開始。
     * Only newer than this signature; null = from head.
     * @param beforeSig 從該簽名向更舊方向搜索（翻頁用）；null 表示不限。
     * Search older from this signature; null = unlimited.
     * @return 簽名條目列表（newest first）；null 表示 RPC 失敗。
     * Signature items (newest first); null = RPC failure.
     */
    public List<JSONObject> getSignaturesForAddress(String address, String untilSig, String beforeSig, int limit) {
        JSONObject config = new JSONObject();
        config.put("commitment", "finalized");
        config.put("limit", limit);
        if (untilSig != null && !untilSig.isEmpty()) {
            config.put("until", untilSig);
        }
        if (beforeSig != null && !beforeSig.isEmpty()) {
            config.put("before", beforeSig);
        }
        JSONArray params = new JSONArray();
        params.add(address);
        params.add(config);

        JSONObject resp = rpcCall("getSignaturesForAddress", params);
        if (resp == null || resp.get("error") != null) {
            log.error("getSignaturesForAddress failed, address=" + address);
            return null;
        }
        return extractSignatureItems(resp.getJSONArray("result"));
    }

    /**
     * 查詢單筆交易詳情（jsonParsed 編碼）。
     * Query a single transaction detail (jsonParsed).
     */
    public TxQueryResult getTransaction(String signature) {
        TxQueryResult result = new TxQueryResult();
        JSONObject config = new JSONObject();
        config.put("encoding", "jsonParsed");
        config.put("maxSupportedTransactionVersion", 0);
        config.put("commitment", "finalized");
        JSONArray params = new JSONArray();
        params.add(signature);
        params.add(config);

        JSONObject resp = rpcCall("getTransaction", params);
        if (resp == null || resp.get("error") != null) {
            result.rpcFailed = true;
            return result;
        }
        result.tx = resp.getJSONObject("result");
        return result;
    }

    /**
     * 批量查詢多個 ATA 的新增簽名（JSON-RPC batch）。
     * Query new signatures for multiple ATAs in a JSON-RPC batch.
     *
     * @return ATA -> 簽名條目（newest first）；key 缺失表示該條目查詢失敗；
     * 整體返回 null 表示 batch HTTP 失敗（調用方應降級逐個查詢）。
     * null = batch HTTP failure (fall back to per-ATA).
     */
    public Map<String, List<JSONObject>> getSignaturesForAddressBatch(Map<String, String> ataUntilMap, int limit) {
        Map<String, List<JSONObject>> result = new HashMap<>();
        List<String> atas = new ArrayList<>(ataUntilMap.keySet());
        for (int start = 0; start < atas.size(); start += SIG_BATCH_MAX_ITEMS) {
            List<String> chunk = atas.subList(start, Math.min(start + SIG_BATCH_MAX_ITEMS, atas.size()));
            JSONArray bodies = new JSONArray();
            Map<Integer, String> idToKey = new HashMap<>();
            int id = 0;
            for (String ata : chunk) {
                JSONObject config = new JSONObject();
                config.put("commitment", "finalized");
                config.put("limit", limit);
                String until = ataUntilMap.get(ata);
                if (until != null && !until.isEmpty()) {
                    config.put("until", until);
                }
                JSONArray params = new JSONArray();
                params.add(ata);
                params.add(config);
                JSONObject body = new JSONObject();
                body.put("jsonrpc", "2.0");
                body.put("id", id);
                body.put("method", "getSignaturesForAddress");
                body.put("params", params);
                bodies.add(body);
                idToKey.put(id, ata);
                id++;
            }
            Map<Integer, JSONObject> responses = rpcBatchCall(bodies);
            if (responses == null) {
                return null;
            }
            for (Map.Entry<Integer, String> entry : idToKey.entrySet()) {
                JSONObject resp = responses.get(entry.getKey());
                if (resp == null || resp.get("error") != null) {
                    continue;
                }
                result.put(entry.getValue(), extractSignatureItems(resp.getJSONArray("result")));
            }
        }
        return result;
    }

    /**
     * 批量查詢交易詳情（JSON-RPC batch，jsonParsed 編碼）。
     * Query transaction details in a batch.
     */
    public Map<String, TxQueryResult> getTransactionBatch(Collection<String> signatures) {
        List<String> sigList = new ArrayList<>(signatures);
        Map<String, TxQueryResult> result = new HashMap<>();
        for (int start = 0; start < sigList.size(); start += TX_BATCH_MAX_ITEMS) {
            List<String> chunk = sigList.subList(start, Math.min(start + TX_BATCH_MAX_ITEMS, sigList.size()));
            JSONArray bodies = new JSONArray();
            Map<Integer, String> idToSig = new HashMap<>();
            int id = 0;
            for (String sig : chunk) {
                JSONObject config = new JSONObject();
                config.put("encoding", "jsonParsed");
                config.put("maxSupportedTransactionVersion", 0);
                config.put("commitment", "finalized");
                JSONArray params = new JSONArray();
                params.add(sig);
                params.add(config);
                JSONObject body = new JSONObject();
                body.put("jsonrpc", "2.0");
                body.put("id", id);
                body.put("method", "getTransaction");
                body.put("params", params);
                bodies.add(body);
                idToSig.put(id, sig);
                id++;
            }
            Map<Integer, JSONObject> responses = rpcBatchCall(bodies);
            if (responses == null) {
                return null;
            }
            for (Map.Entry<Integer, String> entry : idToSig.entrySet()) {
                TxQueryResult r = new TxQueryResult();
                JSONObject resp = responses.get(entry.getKey());
                if (resp == null || resp.get("error") != null) {
                    r.rpcFailed = true;
                } else {
                    r.tx = resp.getJSONObject("result");
                }
                result.put(entry.getValue(), r);
            }
        }
        return result;
    }

    /**
     * 解析一筆交易中指定錢包的 USDT 淨增額度（按 pre/postTokenBalances 差值聚合）。
     * Parse the net USDT inflow for a wallet in a transaction (aggregated from pre/postTokenBalances deltas).
     *
     * @return 淨增金額（6 位小數）；無淨增返回 null。
     * Net amount (6 decimals); null if none.
     */
    public BigDecimal parseIncomingUsdt(JSONObject txResult, String wallet) {
        if (txResult == null || wallet == null) {
            return null;
        }
        JSONObject meta = txResult.getJSONObject("meta");
        if (meta == null || meta.get("err") != null) {
            return null;
        }
        JSONArray postArr = meta.getJSONArray("postTokenBalances");
        if (postArr == null || postArr.isEmpty()) {
            return null;
        }
        Map<Integer, BigInteger> preMap = indexTokenAmounts(meta.getJSONArray("preTokenBalances"));
        BigInteger sum = BigInteger.ZERO;
        int decimals = USDT_DECIMALS;
        for (int i = 0; i < postArr.size(); i++) {
            JSONObject item = postArr.getJSONObject(i);
            if (item == null || !properties.getUsdtMint().equals(item.getString("mint"))) {
                continue;
            }
            if (!wallet.equals(item.getString("owner"))) {
                continue;
            }
            JSONObject ui = item.getJSONObject("uiTokenAmount");
            if (ui == null || ui.getString("amount") == null) {
                continue;
            }
            BigInteger after;
            try {
                after = new BigInteger(ui.getString("amount"));
            } catch (Exception e) {
                continue;
            }
            BigInteger before = preMap.getOrDefault(item.getIntValue("accountIndex"), BigInteger.ZERO);
            BigInteger delta = after.subtract(before);
            if (delta.signum() > 0) {
                sum = sum.add(delta);
            }
            if (ui.get("decimals") != null) {
                decimals = ui.getIntValue("decimals");
            }
        }
        if (sum.signum() <= 0) {
            return null;
        }
        return new BigDecimal(sum).divide(BigDecimal.TEN.pow(decimals), decimals, RoundingMode.DOWN);
    }

    /**
     * 由 owner 錢包地址推導 USDT 的 ATA 地址（findProgramAddress，本地推導）。
     * Derive the USDT ATA address from an owner wallet (findProgramAddress, local derivation).
     */
    public String deriveAta(String walletAddress) {
        if (walletAddress == null) {
            return null;
        }
        String wallet = walletAddress.trim();
        byte[] owner = base58Decode(wallet);
        byte[] mint = base58Decode(properties.getUsdtMint());
        byte[] tokenProgram = base58Decode(properties.getTokenProgramId());
        byte[] ataProgram = base58Decode(properties.getAtaProgramId());
        if (owner == null || owner.length != 32 || mint == null || mint.length != 32
                || tokenProgram == null || ataProgram == null) {
            return null;
        }
        try {
            MessageDigest sha256 = MessageDigest.getInstance("SHA-256");
            for (int bump = 255; bump >= 0; bump--) {
                sha256.reset();
                sha256.update(owner);
                sha256.update(tokenProgram);
                sha256.update(mint);
                sha256.update((byte) bump);
                sha256.update(ataProgram);
                byte[] hash = sha256.digest(PDA_MARKER);
                if (!isOnCurve(hash)) {
                    return base58Encode(hash);
                }
            }
        } catch (Exception e) {
            log.error("deriveAta error, wallet=" + wallet + ": " + e.getMessage(), e);
        }
        return null;
    }

    /**
     * 校驗 Solana 地址（base58 解碼後 32 字節公鑰）。
     * Validate Solana address (32-byte public key after base58 decode).
     */
    public boolean isValidAddress(String address) {
        if (address == null) {
            return false;
        }
        String addr = address.trim();
        if (addr.length() < 32 || addr.length() > 44) {
            return false;
        }
        byte[] decoded = base58Decode(addr);
        return decoded != null && decoded.length == 32;
    }

    /**
     * 地址歸一化：Solana 地址大小寫敏感，僅 trim。
     * Normalize address: Solana is case-sensitive, trim only.
     */
    public String normalizeAddress(String address) {
        if (address == null || address.trim().isEmpty()) {
            return null;
        }
        return address.trim();
    }

    // ==================== 內部方法 / Internal methods ====================

    /**
     * 429 響應分類：含額度關鍵字判為 credits 耗盡（全局停掃），否則普通限流短退避。
     * Classify 429 responses.
     */
    private void onRateLimited(String body) {
        if (body != null && (body.toLowerCase().contains("credit") || body.contains("quota"))) {
            if (!creditsExhausted) {
                creditsExhausted = true;
                log.error("SOLANA_RPC_CREDITS_EXHAUSTED Helius credits exhausted, RPC will keep being rejected until reset. body={}", body);
            }
        } else {
            rateLimitedUntil = System.currentTimeMillis() + RATE_LIMIT_BACKOFF_MS;
            log.warn("Solana RPC rate limited (429), backoff {}ms", RATE_LIMIT_BACKOFF_MS);
        }
    }

    private Map<Integer, BigInteger> indexTokenAmounts(JSONArray balances) {
        Map<Integer, BigInteger> map = new HashMap<>();
        if (balances == null) {
            return map;
        }
        for (int i = 0; i < balances.size(); i++) {
            JSONObject item = balances.getJSONObject(i);
            if (item == null) {
                continue;
            }
            JSONObject ui = item.getJSONObject("uiTokenAmount");
            if (ui == null || ui.getString("amount") == null) {
                continue;
            }
            try {
                map.put(item.getIntValue("accountIndex"), new BigInteger(ui.getString("amount")));
            } catch (Exception ignore) {
                // 單個條目異常不影響整體解析。
                // A single bad entry does not affect the whole parse.
            }
        }
        return map;
    }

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
                log.error("Solana RPC failed, method=" + method + ", code=" + response.getStatusCode().value());
                return null;
            }
            onRpcSuccess();
            return JSON.parseObject(response.getBody());
        } catch (HttpStatusCodeException e) {
            if (e.getStatusCode().value() == 429) {
                onRateLimited(e.getResponseBodyAsString());
            } else {
                log.error("Solana RPC http error, method=" + method + ", code=" + e.getStatusCode().value());
            }
            return null;
        } catch (Exception e) {
            log.error("Solana RPC exception, method=" + method + ": " + e.getMessage());
            return null;
        }
    }

    /**
     * 任意一次成功響應即認為限流/額度狀態已恢復。
     * Any success resets rate-limit/credits state.
     */
    private void onRpcSuccess() {
        rateLimitedUntil = 0;
        if (creditsExhausted) {
            creditsExhausted = false;
            log.info("Solana RPC recovered from credits-exhausted state");
        }
    }

    /**
     * JSON-RPC batch 調用：請求體為數組，響應可能亂序，按 id 對齊。
     * JSON-RPC batch call: aligns responses by id.
     */
    private Map<Integer, JSONObject> rpcBatchCall(JSONArray bodies) {
        if (bodies == null || bodies.isEmpty()) {
            return new HashMap<>();
        }
        HttpHeaders headers = new HttpHeaders();
        headers.set("Content-Type", "application/json");
        HttpEntity<String> entity = new HttpEntity<>(bodies.toJSONString(), headers);
        try {
            ResponseEntity<String> response = restTemplate.exchange(properties.getRpcUrl(), HttpMethod.POST, entity, String.class);
            if (!response.getStatusCode().is2xxSuccessful() || response.getBody() == null) {
                log.error("Solana RPC batch failed, code=" + response.getStatusCode().value() + ", size=" + bodies.size());
                return null;
            }
            onRpcSuccess();
            Object parsed = JSON.parse(response.getBody());
            Map<Integer, JSONObject> map = new HashMap<>();
            if (parsed instanceof JSONArray arr) {
                for (int i = 0; i < arr.size(); i++) {
                    JSONObject item = arr.getJSONObject(i);
                    if (item == null) {
                        continue;
                    }
                    Integer id = item.getInteger("id");
                    if (id != null) {
                        map.put(id, item);
                    }
                }
                return map;
            }
            if (parsed instanceof JSONObject obj) {
                Integer id = obj.getInteger("id");
                if (id != null) {
                    map.put(id, obj);
                    return map;
                }
                log.error("Solana RPC batch rejected (endpoint may not support batch): " + response.getBody());
                return null;
            }
            log.error("Solana RPC batch unexpected response: " + response.getBody());
            return null;
        } catch (HttpStatusCodeException e) {
            if (e.getStatusCode().value() == 429) {
                onRateLimited(e.getResponseBodyAsString());
            } else {
                log.error("Solana RPC batch http error, code=" + e.getStatusCode().value() + ", size=" + bodies.size());
            }
            return null;
        } catch (Exception e) {
            log.error("Solana RPC batch exception, size=" + bodies.size() + ": " + e.getMessage());
            return null;
        }
    }

    private List<JSONObject> extractSignatureItems(JSONArray result) {
        List<JSONObject> list = new ArrayList<>();
        if (result != null) {
            for (int i = 0; i < result.size(); i++) {
                JSONObject item = result.getJSONObject(i);
                if (item != null) {
                    list.add(item);
                }
            }
        }
        return list;
    }

    /**
     * ed25519 曲線點校驗：壓縮公鑰 (y, sign) 能否解出合法 x。
     * ed25519 on-curve check for a compressed public key.
     */
    private static boolean isOnCurve(byte[] key) {
        if (key == null || key.length != 32) {
            return false;
        }
        byte[] yBytes = key.clone();
        yBytes[31] &= (byte) 0x7F; // 清除最高位符號位。Clear the top sign bit.
        byte[] bigEndian = new byte[32];
        for (int i = 0; i < 32; i++) {
            bigEndian[i] = yBytes[31 - i];
        }
        BigInteger y = new BigInteger(1, bigEndian);
        if (y.compareTo(ED25519_P) >= 0) {
            return false;
        }
        BigInteger y2 = y.multiply(y).mod(ED25519_P);
        BigInteger u = y2.subtract(BigInteger.ONE).mod(ED25519_P);
        BigInteger v = ED25519_D.multiply(y2).add(BigInteger.ONE).mod(ED25519_P);
        if (v.signum() == 0) {
            return false;
        }
        BigInteger x2 = u.multiply(v.modInverse(ED25519_P)).mod(ED25519_P);
        return sqrtMod(x2) != null;
    }

    /**
     * 模 p 平方根（p ≡ 5 mod 8）。
     * Modular square root for p ≡ 5 mod 8.
     */
    private static BigInteger sqrtMod(BigInteger a) {
        if (a.signum() == 0) {
            return BigInteger.ZERO;
        }
        BigInteger x = a.modPow(ED25519_P.add(BigInteger.valueOf(3)).shiftRight(3), ED25519_P);
        if (x.multiply(x).mod(ED25519_P).equals(a)) {
            return x;
        }
        BigInteger sqrtMinusOne = BigInteger.TWO.modPow(ED25519_P.subtract(BigInteger.ONE).shiftRight(2), ED25519_P);
        x = x.multiply(sqrtMinusOne).mod(ED25519_P);
        if (x.multiply(x).mod(ED25519_P).equals(a)) {
            return x;
        }
        return null;
    }

    private static byte[] base58Decode(String input) {
        if (input == null || input.isEmpty()) {
            return null;
        }
        BigInteger num = BigInteger.ZERO;
        BigInteger base = BigInteger.valueOf(58);
        for (int i = 0; i < input.length(); i++) {
            int digit = BASE58_ALPHABET.indexOf(input.charAt(i));
            if (digit < 0) {
                return null;
            }
            num = num.multiply(base).add(BigInteger.valueOf(digit));
        }
        byte[] bytes = num.toByteArray();
        int start = (bytes.length > 1 && bytes[0] == 0) ? 1 : 0;
        int leadingZeros = 0;
        while (leadingZeros < input.length() && input.charAt(leadingZeros) == '1') {
            leadingZeros++;
        }
        byte[] result = new byte[leadingZeros + bytes.length - start];
        System.arraycopy(bytes, start, result, leadingZeros, bytes.length - start);
        return result;
    }

    private static String base58Encode(byte[] input) {
        if (input == null || input.length == 0) {
            return "";
        }
        BigInteger num = new BigInteger(1, input);
        BigInteger base = BigInteger.valueOf(58);
        StringBuilder sb = new StringBuilder();
        while (num.compareTo(BigInteger.ZERO) > 0) {
            BigInteger[] divmod = num.divideAndRemainder(base);
            sb.append(BASE58_ALPHABET.charAt(divmod[1].intValue()));
            num = divmod[0];
        }
        for (byte b : input) {
            if (b == 0) {
                sb.append(BASE58_ALPHABET.charAt(0));
            } else {
                break;
            }
        }
        return sb.reverse().toString();
    }
}
