package com.sunhood.util;

import java.math.BigInteger;
import java.security.MessageDigest;

/**
 * 波場地址工具：把 TronGrid 可能返回的 hex 地址（0x41.../41...）歸一為 base58（T...）格式，
 * 以便與配置的監聽錢包地址統一比較。
 * Tron address utility: normalizes hex addresses (0x41.../41...) that TronGrid may return into
 * base58 (T...) format, so they can be compared uniformly with the configured watch wallets.
 */
public final class TronAddressUtil {

    /**
     * Base58 編碼字符表。
     * Base58 encoding alphabet.
     */
    private static final String BASE58_ALPHABET = "123456789ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz";

    private TronAddressUtil() {
    }

    /**
     * 地址歸一化：base58（T 開頭）直接返回；hex 格式轉為 base58；無法識別時原樣返回。
     * Address normalization: returns base58 (starting with T) as-is; converts hex format to base58;
     * returns the input unchanged when it cannot be recognized.
     */
    public static String normalizeAddress(String address) {
        if (address == null || address.trim().isEmpty()) {
            return null;
        }
        String addr = address.trim();
        if (addr.startsWith("T")) {
            return addr;
        }
        String hex = (addr.startsWith("0x") || addr.startsWith("0X")) ? addr.substring(2) : addr;
        if (!hex.matches("[0-9a-fA-F]{40,42}")) {
            return addr;
        }
        if (hex.length() == 40) {
            hex = "41" + hex;
        }
        String base58 = tronHexToBase58(hex);
        return base58 != null ? base58 : addr;
    }

    /**
     * 波場 hex 地址（41 開頭 21 字節）轉 base58check（T...）地址。
     * Converts a Tron hex address (21 bytes starting with 41) to a base58check (T...) address.
     * 算法：payload + sha256(sha256(payload))[0..4] 校驗和 → base58 編碼。
     * Algorithm: payload + sha256(sha256(payload))[0..4] checksum → base58 encoding.
     */
    private static String tronHexToBase58(String hexAddr) {
        try {
            byte[] payload = hexToBytes(hexAddr);
            byte[] first = MessageDigest.getInstance("SHA-256").digest(payload);
            byte[] second = MessageDigest.getInstance("SHA-256").digest(first);
            byte[] addressBytes = new byte[payload.length + 4];
            System.arraycopy(payload, 0, addressBytes, 0, payload.length);
            System.arraycopy(second, 0, addressBytes, payload.length, 4);
            return base58Encode(addressBytes);
        } catch (Exception e) {
            return null;
        }
    }

    private static byte[] hexToBytes(String hex) {
        int len = hex.length();
        byte[] data = new byte[len / 2];
        for (int i = 0; i < len; i += 2) {
            data[i / 2] = (byte) ((Character.digit(hex.charAt(i), 16) << 4)
                    + Character.digit(hex.charAt(i + 1), 16));
        }
        return data;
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
        // 前導零字節對應字符 '1'。
        // Leading zero bytes map to the character '1'.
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
