package com.sunhood.controller;

import com.sunhood.model.Chain;
import com.sunhood.model.TransferEvent;
import com.sunhood.store.TransferRecordStore;
import com.sunhood.util.TronAddressUtil;
import com.sunhood.wallet.InMemoryWatchWalletProvider;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 錢包相關接口：一次請求批量新增不同鏈的多個錢包、批量查詢不同鏈的多個錢包收款流水。
 * Wallet REST API: batch-add multiple wallets across chains, and batch-query their incoming-transfer records.
 */
@RestController
@RequestMapping("/api")
public class WalletController {

    private final InMemoryWatchWalletProvider watchWalletProvider;
    private final TransferRecordStore transferRecordStore;

    public WalletController(InMemoryWatchWalletProvider watchWalletProvider,
                            TransferRecordStore transferRecordStore) {
        this.watchWalletProvider = watchWalletProvider;
        this.transferRecordStore = transferRecordStore;
    }

    /**
     * 一次請求批量新增不同鏈的多個錢包地址。
     * Batch-add multiple wallet addresses across different chains in one request.
     * <p>
     * 請求體：{"chains":{"TRON":["TAddr1","TAddr2"],"BSC":["0x..."],"SOLANA":["..."]}}
     * Request body: {"chains":{"TRON":["TAddr1","TAddr2"],"BSC":["0x..."],"SOLANA":["..."]}}
     */
    @PostMapping("/wallets")
    public Map<String, Object> addWallets(@RequestBody ChainWalletsRequest request) {
        if (request != null && request.chains() != null) {
            request.chains().forEach((chain, addresses) -> {
                if (chain != null && addresses != null) {
                    watchWalletProvider.addWallets(chain, addresses);
                }
            });
        }
        Map<String, Object> resp = new LinkedHashMap<>();
        resp.put("code", 0);
        resp.put("message", "ok");
        resp.put("wallets", walletSnapshot());
        return resp;
    }

    /**
     * 一次請求批量查詢不同鏈的多個錢包收款流水（請求體為空則返回全部）。
     * Batch-query incoming-transfer records for multiple wallets across chains (empty body returns all).
     * <p>
     * 請求體：{"chains":{"TRON":["TAddr1"],"BSC":["0x..."]}}
     * Request body: {"chains":{"TRON":["TAddr1"],"BSC":["0x..."]}}
     */
    @PostMapping("/transfers/query")
    public Map<String, Object> queryTransfers(@RequestBody(required = false) ChainWalletsRequest request) {
        Map<Chain, List<String>> filters = normalizeFilters(request == null ? null : request.chains());
        List<TransferEvent> records = transferRecordStore.listByChainWallets(filters);
        Map<String, Object> resp = new LinkedHashMap<>();
        resp.put("code", 0);
        resp.put("message", "ok");
        resp.put("count", records.size());
        resp.put("transfers", records);
        return resp;
    }

    /**
     * 各鏈當前監聽錢包快照。
     * Snapshot of watched wallets per chain.
     */
    private Map<String, Object> walletSnapshot() {
        Map<String, Object> snapshot = new LinkedHashMap<>();
        for (Chain chain : Chain.values()) {
            snapshot.put(chain.name(), watchWalletProvider.getWatchWallets(chain));
        }
        return snapshot;
    }

    /**
     * 按各鏈格式歸一查詢錢包，便於與入庫的收款地址精確匹配。
     * Normalize query wallets per chain for exact matching.
     */
    private Map<Chain, List<String>> normalizeFilters(Map<Chain, List<String>> chains) {
        Map<Chain, List<String>> normalized = new LinkedHashMap<>();
        if (chains == null) {
            return normalized;
        }
        chains.forEach((chain, addresses) -> {
            if (chain == null || addresses == null) {
                return;
            }
            List<String> list = new ArrayList<>();
            for (String address : addresses) {
                String n = normalizeForChain(chain, address);
                if (n != null && !n.isEmpty()) {
                    list.add(n);
                }
            }
            normalized.put(chain, list);
        });
        return normalized;
    }

    private String normalizeForChain(Chain chain, String address) {
        if (address == null) {
            return null;
        }
        return switch (chain) {
            case TRON -> TronAddressUtil.normalizeAddress(address);
            case BSC -> address.trim().toLowerCase();
            case SOLANA -> address.trim();
        };
    }
}
