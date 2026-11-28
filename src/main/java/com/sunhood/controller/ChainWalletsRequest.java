package com.sunhood.controller;

import com.sunhood.model.Chain;

import java.util.List;
import java.util.Map;

/**
 * 多鏈錢包請求體：鏈 → 錢包地址列表（新增與查詢通用）。
 * Multi-chain wallet request body: chain -> wallet addresses (shared by add and query).
 * <p>
 * 示例 / Example: {"chains":{"TRON":["TAddr1","TAddr2"],"BSC":["0x..."],"SOLANA":["..."]}}
 */
public record ChainWalletsRequest(Map<Chain, List<String>> chains) {
}
