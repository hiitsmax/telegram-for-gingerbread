package com.mx.gingergram.mtproto;

import java.math.BigInteger;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;

/** Small, allocation-bounded primitives for the MTProto auth-key handshake. */
public final class MtProtoAuth {
    private static final BigInteger TWO = BigInteger.valueOf(2);
    private static final SecureRandom RANDOM = new SecureRandom();

    private MtProtoAuth() { }

    /** Factors Telegram's 64-bit pq using Pollard rho (one handshake, not a hot path). */
    public static BigInteger[] factorPq(BigInteger pq) {
        if (pq == null || pq.signum() <= 0 || pq.bitLength() > 64) throw new IllegalArgumentException("pq");
        if (pq.mod(TWO).signum() == 0) return new BigInteger[] { TWO, pq.divide(TWO) };
        if (pq.isProbablePrime(20)) throw new IllegalArgumentException("pq is prime");
        BigInteger factor = pq.bitLength() < 63 ? BigInteger.valueOf(rho(pq.longValue())) : rho(pq);
        BigInteger other = pq.divide(factor);
        return factor.compareTo(other) < 0 ? new BigInteger[] { factor, other } : new BigInteger[] { other, factor };
    }

    public static byte[] randomNonce(int length) {
        byte[] nonce = new byte[length];
        RANDOM.nextBytes(nonce);
        return nonce;
    }

    public static byte[] rsaEncrypt(byte[] plaintext, BigInteger modulus, BigInteger exponent) {
        BigInteger message = new BigInteger(1, plaintext);
        if (message.compareTo(modulus) >= 0) throw new IllegalArgumentException("RSA message too large");
        return fixedUnsigned(message.modPow(exponent, modulus), (modulus.bitLength() + 7) / 8);
    }

    public static byte[] computeAuthKey(BigInteger g, BigInteger gA, BigInteger b, BigInteger dhPrime) {
        return fixedUnsigned(gA.modPow(b, dhPrime), (dhPrime.bitLength() + 7) / 8);
    }

    public static byte[] authKeyId(byte[] authKey) {
        byte[] hash = digest("SHA-1", authKey);
        byte[] result = new byte[8];
        System.arraycopy(hash, 12, result, 0, 8);
        return result;
    }

    public static byte[] sha1(byte[] value) { return digest("SHA-1", value); }

    public static byte[] sha256(byte[] value) { return digest("SHA-256", value); }

    public static byte[] newNonceHash1(byte[] newNonce, byte[] authKey) {
        byte[] aux = sha1(authKey);
        byte[] input = new byte[newNonce.length + 1 + 8];
        System.arraycopy(newNonce, 0, input, 0, newNonce.length); input[newNonce.length] = 1;
        System.arraycopy(aux, 0, input, newNonce.length + 1, 8);
        byte[] hash = sha1(input); byte[] result = new byte[16]; System.arraycopy(hash, 4, result, 0, 16); return result;
    }

    public static long messageId(long unixMillis) {
        long seconds = unixMillis / 1000L;
        long millis = unixMillis % 1000L;
        return ((seconds << 32) + ((millis << 32) / 1000L)) & ~3L;
    }

    public static long messageTimeMillis(long messageId) {
        return (messageId >>> 32) * 1000L + ((messageId & 0xffffffffL) * 1000L >>> 32);
    }

    private static BigInteger rho(BigInteger n) {
        for (int attempt = 1; ; attempt++) {
            BigInteger c = BigInteger.valueOf(attempt);
            BigInteger x = BigInteger.valueOf(2);
            BigInteger y = x;
            BigInteger d = BigInteger.ONE;
            while (d.equals(BigInteger.ONE)) {
                x = x.multiply(x).add(c).mod(n);
                y = y.multiply(y).add(c).mod(n);
                y = y.multiply(y).add(c).mod(n);
                d = x.subtract(y).abs().gcd(n);
            }
            if (!d.equals(n)) return d;
        }
    }

    private static long rho(long n) {
        for (long c = 1; ; c++) {
            long x = 2, y = 2, d = 1;
            while (d == 1) {
                x = addMod(mulMod(x, x, n), c % n, n);
                y = addMod(mulMod(y, y, n), c % n, n);
                y = addMod(mulMod(y, y, n), c % n, n);
                d = gcd(x >= y ? x - y : y - x, n);
            }
            if (d != n) return d;
        }
    }

    private static long mulMod(long a, long b, long n) {
        long result = 0;
        while (b != 0) {
            if ((b & 1) != 0) result = addMod(result, a, n);
            b >>>= 1;
            if (b != 0) a = addMod(a, a, n);
        }
        return result;
    }

    private static long addMod(long a, long b, long n) { return a >= n - b ? a - (n - b) : a + b; }

    private static long gcd(long a, long b) {
        while (b != 0) { long next = a % b; a = b; b = next; }
        return a;
    }

    private static byte[] fixedUnsigned(BigInteger value, int length) {
        byte[] source = value.toByteArray();
        int start = source.length > 1 && source[0] == 0 ? 1 : 0;
        int count = source.length - start;
        if (count > length) throw new IllegalArgumentException("integer does not fit");
        byte[] result = new byte[length];
        System.arraycopy(source, start, result, length - count, count);
        return result;
    }

    private static byte[] digest(String algorithm, byte[] value) {
        try { return MessageDigest.getInstance(algorithm).digest(value); }
        catch (GeneralSecurityException e) { throw new IllegalStateException(algorithm + " unavailable", e); }
    }
}
