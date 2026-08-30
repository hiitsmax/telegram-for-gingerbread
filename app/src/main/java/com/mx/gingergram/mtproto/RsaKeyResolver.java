package com.mx.gingergram.mtproto;

import java.math.BigInteger;

public interface RsaKeyResolver {
    RsaKey resolve(long fingerprint);
    final class RsaKey {
        public final BigInteger modulus;
        public final BigInteger exponent;
        public RsaKey(BigInteger modulus, BigInteger exponent) {
            if (modulus == null || exponent == null || modulus.signum() <= 0 || exponent.signum() <= 0)
                throw new IllegalArgumentException("RSA key");
            this.modulus = modulus; this.exponent = exponent;
        }
    }
}
