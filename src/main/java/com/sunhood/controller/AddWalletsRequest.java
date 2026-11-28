package com.sunhood.controller;

import com.sunhood.model.Chain;

import java.util.List;

/**
 * 新增錢包地址請求體。Add-wallet-addresses request body.
 */
public record AddWalletsRequest(
        /** 鏈類型。Chain type. */
        Chain chain,
        /** 錢包地址列表。Wallet address list. */
        List<String> wallets) {
}
