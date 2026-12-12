package app.dering;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/** Same sealing as pair.py: HMAC-SHA256 counter-mode stream, then HMAC-SHA256 over box + nonce + ciphertext. Plain Java, no Android. */
public final class Seal {
    private Seal() {}

    private static byte[] hmac(byte[] key, byte[]... parts) throws GeneralSecurityException {
        Mac m = Mac.getInstance("HmacSHA256");
        m.init(new SecretKeySpec(key, "HmacSHA256"));
        for (byte[] p : parts) m.update(p);
        return m.doFinal();
    }

    private static byte[] stream(byte[] ke, byte[] nonce, byte[] data) throws GeneralSecurityException {
        byte[] out = new byte[data.length];
        for (int i = 0; i * 32 < data.length; i++) {
            byte[] block = hmac(ke, nonce, new byte[]{(byte) (i >>> 24), (byte) (i >>> 16), (byte) (i >>> 8), (byte) i});
            for (int j = 0; j < 32 && i * 32 + j < data.length; j++) out[i * 32 + j] = (byte) (data[i * 32 + j] ^ block[j]);
        }
        return out;
    }

    static String b64e(byte[] b) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(b);
    }

    public static String seal(String key, String box, byte[] data, byte[] nonce) throws GeneralSecurityException {
        byte[] k = Base64.getUrlDecoder().decode(key);
        byte[] ke = hmac(k, "enc".getBytes(StandardCharsets.US_ASCII)), km = hmac(k, "mac".getBytes(StandardCharsets.US_ASCII));
        if (nonce == null) { nonce = new byte[16]; new SecureRandom().nextBytes(nonce); }
        byte[] ct = stream(ke, nonce, data);
        byte[] tag = hmac(km, box.getBytes(StandardCharsets.UTF_8), new byte[]{0}, nonce, ct);
        byte[] all = new byte[16 + ct.length + 32];
        System.arraycopy(nonce, 0, all, 0, 16);
        System.arraycopy(ct, 0, all, 16, ct.length);
        System.arraycopy(tag, 0, all, 16 + ct.length, 32);
        return b64e(all);
    }

    /** Throws if the message was not sealed with this key for this box. */
    public static byte[] unseal(String key, String box, String text) throws GeneralSecurityException {
        byte[] k = Base64.getUrlDecoder().decode(key), raw = Base64.getUrlDecoder().decode(text);
        if (raw.length < 48) throw new GeneralSecurityException("too short");
        byte[] ke = hmac(k, "enc".getBytes(StandardCharsets.US_ASCII)), km = hmac(k, "mac".getBytes(StandardCharsets.US_ASCII));
        byte[] nonce = Arrays.copyOfRange(raw, 0, 16), ct = Arrays.copyOfRange(raw, 16, raw.length - 32);
        byte[] tag = Arrays.copyOfRange(raw, raw.length - 32, raw.length);
        if (!MessageDigest.isEqual(tag, hmac(km, box.getBytes(StandardCharsets.UTF_8), new byte[]{0}, nonce, ct)))
            throw new GeneralSecurityException("bad seal");
        return stream(ke, nonce, ct);
    }

    /** Run by the GitHub build: must match the vector pinned in test_relay.py. */
    public static void main(String[] a) throws Exception {
        byte[] k1 = new byte[32], n = new byte[16];
        Arrays.fill(k1, (byte) 1);
        Arrays.fill(n, (byte) 3);
        String key = b64e(k1), v = seal(key, "laptop", "{\"x\":1}".getBytes(StandardCharsets.UTF_8), n);
        String want = "AwMDAwMDAwMDAwMDAwMDAwcClRmupx0pupOyjReamWFUJicZoRZDQP6bD9__bSNbPwyy4ioPmA";
        if (!v.equals(want)) throw new AssertionError("Seal.java differs from pair.py: " + v);
        if (!new String(unseal(key, "laptop", want), StandardCharsets.UTF_8).equals("{\"x\":1}")) throw new AssertionError("unseal");
        System.out.println("seal ok");
    }
}
