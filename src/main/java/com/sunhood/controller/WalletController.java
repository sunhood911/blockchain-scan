package com.sunhood.controller;

import com.sunhood.model.Chain;
import com.sunhood.model.TransferEvent;
import com.sunhood.store.TransferRecordStore;
import com.sunhood.wallet.InMemoryWatchWalletProvider;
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
 * 錢包相關接口：按鏈新增錢包地址、按鏈查詢錢包收款流水。
 * Wallet REST API: add wallet addresses per chain, and query collection flow records per chain.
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
     * 往指定鏈的錢包地址集合中新增（set）需要核銷的錢包地址。
     * Adds (sets) wallet addresses into the given chain's wallet address collection.
     * <p>
     * 請求體：{"chain":"TRON","wallets":["TAddr1","TAddr2"]}，chain 取值 TRON / BSC / SOLANA。
     * Request body: {"chain":"TRON","wallets":["TAddr1","TAddr2"]}, where chain is TRON / BSC / SOLANA.
     */
    @PostMapping("/wallets")
    public Map<String, Object> addWallets(@RequestBody AddWalletsRequest request) {
        Chain chain = request.chain();
        watchWalletProvider.addWallets(chain, request.wallets());
        Map<String, Object> resp = new LinkedHashMap<>();
        resp.put("code", 0);
        resp.put("message", "ok");
        resp.put("chain", chain);
        resp.put("wallets", watchWalletProvider.getWatchWallets(chain));
        return resp;
    }

    /**
     * 查詢錢包收款流水信息（可按鏈、按收款錢包地址過濾，均可選）。
     * Queries wallet collection (incoming-transfer) flow records (optional chain and/or wallet filter).
     *
     * @param chain  可選：鏈類型 TRON / BSC / SOLANA。Optional: chain type.
     * @param wallet 可選：收款錢包地址（需與入庫時的歸一格式一致）。Optional: recipient wallet address (normalized form).
     */
    @GetMapping("/transfers")
    public Map<String, Object> queryTransfers(@RequestParam(value = "chain", required = false) Chain chain,
                                              @RequestParam(value = "wallet", required = false) String wallet) {
        String w = (wallet == null || wallet.isBlank()) ? null : wallet.trim();
        List<TransferEvent> records = transferRecordStore.list(chain, w);
        Map<String, Object> resp = new LinkedHashMap<>();
        resp.put("code", 0);
        resp.put("message", "ok");
        resp.put("count", records.size());
        resp.put("transfers", records);
        return resp;
    }
}
