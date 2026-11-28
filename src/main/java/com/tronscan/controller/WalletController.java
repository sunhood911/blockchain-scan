package com.tronscan.controller;

import com.tronscan.model.TransferEvent;
import com.tronscan.store.TransferRecordStore;
import com.tronscan.util.TronAddressUtil;
import com.tronscan.wallet.InMemoryWatchWalletProvider;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 錢包相關接口：往錢包地址集合中新增地址、查詢錢包收款流水。
 * Wallet REST API: add addresses to the wallet address collection, and query wallet collection flow records.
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
     * 往錢包地址集合中新增（set）需要核銷的錢包地址。
     * Adds (sets) wallet addresses to be watched into the wallet address collection.
     * <p>
     * 請求體為 JSON 字符串數組，例如 ["TAddr1", "TAddr2"]。
     * Request body is a JSON string array, e.g. ["TAddr1", "TAddr2"].
     */
    @PostMapping("/wallets")
    public Map<String, Object> addWallets(@RequestBody List<String> wallets) {
        watchWalletProvider.addWallets(wallets);
        Map<String, Object> resp = new LinkedHashMap<>();
        resp.put("code", 0);
        resp.put("message", "ok");
        resp.put("wallets", watchWalletProvider.getWatchWallets());
        return resp;
    }

    /**
     * 查詢錢包收款流水信息（可選按收款錢包地址過濾）。
     * Queries wallet collection (incoming-transfer) flow records (optionally filtered by wallet address).
     *
     * @param wallet 可選：收款錢包地址（base58 或 hex）。Optional: recipient wallet address (base58 or hex).
     */
    @GetMapping("/transfers")
    public Map<String, Object> queryTransfers(@RequestParam(value = "wallet", required = false) String wallet) {
        String normalized = TronAddressUtil.normalizeAddress(wallet);
        List<TransferEvent> records = (normalized == null || normalized.isEmpty())
                ? transferRecordStore.listAll()
                : transferRecordStore.listByWallet(normalized);
        Map<String, Object> resp = new LinkedHashMap<>();
        resp.put("code", 0);
        resp.put("message", "ok");
        resp.put("count", records.size());
        resp.put("transfers", records);
        return resp;
    }
}
