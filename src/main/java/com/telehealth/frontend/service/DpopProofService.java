package com.telehealth.frontend.service;

import jakarta.servlet.http.HttpSession;
import org.springframework.stereotype.Service;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import tools.jackson.databind.ObjectMapper;

import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.time.Instant;
import java.util.*;

/**
 * BFF DPoP cryptographic proof generator (RFC 9449).
 * Manages an ephemeral ECDSA P-256 key pair within the user's HTTP session
 * and signs each outbound request to the API Gateway.
 */
@Service
public class DpopProofService {

    private static final String SESSION_KEYPAIR_ATTR = "DPOP_EC_KEYPAIR";
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final KeyPair fallbackKeyPair = generateEcP256KeyPair();

    /**
     * Generates a signed DPoP JWT (typ: dpop+jwt, alg: ES256) for a specific HTTP request.
     */
    public String createProof(String httpMethod, String fullUrl, String accessToken) {
        try {
            KeyPair keyPair = resolveSessionKeyPair();
            ECPublicKey publicKey = (ECPublicKey) keyPair.getPublic();

            // 1. Forming a DPoP JWT header
            Map<String, Object> header = new LinkedHashMap<>();
            header.put("typ", "dpop+jwt");
            header.put("alg", "ES256");
            header.put("jwk", toEcJwkMap(publicKey));

            // 2. Forming the payload according to RFC 9449
            String normalizedHtu = normalizeUri(fullUrl);
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("jti", UUID.randomUUID().toString());
            payload.put("htm", httpMethod.toUpperCase(Locale.ROOT));
            payload.put("htu", normalizedHtu);
            payload.put("iat", Instant.now().getEpochSecond());

            if (accessToken != null && !accessToken.isBlank()) {
                payload.put("ath", computeAccessTokenHash(accessToken));
            }

            String encodedHeader = base64UrlEncode(objectMapper.writeValueAsBytes(header));
            String encodedPayload = base64UrlEncode(objectMapper.writeValueAsBytes(payload));
            String signingInput = encodedHeader + "." + encodedPayload;

            // 3. Signing with the private session key (ES256 -> R||S 64 bytes)
            Signature signature = Signature.getInstance("SHA256withECDSA");
            signature.initSign(keyPair.getPrivate());
            signature.update(signingInput.getBytes(StandardCharsets.UTF_8));
            byte[] derSignature = signature.sign();
            byte[] jwsSignature = convertDerToConcat(derSignature);

            return signingInput + "." + base64UrlEncode(jwsSignature);
        } catch (Exception e) {
            throw new IllegalStateException("Failed to generate DPoP proof JWT", e);
        }
    }

    private KeyPair resolveSessionKeyPair() {
        ServletRequestAttributes attrs = (ServletRequestAttributes) RequestContextHolder.getRequestAttributes();
        if (attrs == null) {
            return fallbackKeyPair;
        }
        HttpSession session = attrs.getRequest().getSession(true);
        KeyPair kp = (KeyPair) session.getAttribute(SESSION_KEYPAIR_ATTR);
        if (kp == null) {
            kp = generateEcP256KeyPair();
            session.setAttribute(SESSION_KEYPAIR_ATTR, kp);
        }
        return kp;
    }

    private KeyPair generateEcP256KeyPair() {
        try {
            KeyPairGenerator kpg = KeyPairGenerator.getInstance("EC");
            kpg.initialize(new ECGenParameterSpec("secp256r1"), new SecureRandom());
            return kpg.generateKeyPair();
        } catch (Exception e) {
            throw new IllegalStateException("Cannot initialize EC P-256 key generator", e);
        }
    }

    private String computeAccessTokenHash(String accessToken) throws NoSuchAlgorithmException {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        byte[] hash = digest.digest(accessToken.getBytes(StandardCharsets.US_ASCII));
        return base64UrlEncode(hash);
    }

    private Map<String, Object> toEcJwkMap(ECPublicKey publicKey) {
        byte[] x = toUnsignedFixedBytes(publicKey.getW().getAffineX(), 32);
        byte[] y = toUnsignedFixedBytes(publicKey.getW().getAffineY(), 32);
        Map<String, Object> jwk = new LinkedHashMap<>();
        jwk.put("kty", "EC");
        jwk.put("crv", "P-256");
        jwk.put("x", base64UrlEncode(x));
        jwk.put("y", base64UrlEncode(y));
        return jwk;
    }

    private byte[] toUnsignedFixedBytes(BigInteger value, int length) {
        byte[] raw = value.toByteArray();
        if (raw.length == length) return raw;
        byte[] result = new byte[length];
        if (raw.length > length) {
            System.arraycopy(raw, raw.length - length, result, 0, length);
        } else {
            System.arraycopy(raw, 0, result, length - raw.length, raw.length);
        }
        return result;
    }

    /**
     * Convert ASN.1 DER Java signature to JWS R||S (64 bytes) for ES256.
     */
    private byte[] convertDerToConcat(byte[] der) {
        int offset = 2;
        if (der[1] == (byte) 0x81) {
            offset = 3;
        }
        int rLen = der[offset + 1];
        byte[] rBytes = Arrays.copyOfRange(der, offset + 2, offset + 2 + rLen);
        offset += 2 + rLen;
        int sLen = der[offset + 1];
        byte[] sBytes = Arrays.copyOfRange(der, offset + 2, offset + 2 + sLen);

        byte[] concat = new byte[64];
        copyToFixed32(rBytes, concat, 0);
        copyToFixed32(sBytes, concat, 32);
        return concat;
    }

    private void copyToFixed32(byte[] src, byte[] dest, int destOffset) {
        if (src.length >= 32) {
            System.arraycopy(src, src.length - 32, dest, destOffset, 32);
        } else {
            System.arraycopy(src, 0, dest, destOffset + (32 - src.length), src.length);
        }
    }

    private String normalizeUri(String rawUri) {
        int qIdx = rawUri.indexOf('?');
        return qIdx >= 0 ? rawUri.substring(0, qIdx) : rawUri;
    }

    private String base64UrlEncode(byte[] data) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(data);
    }
}
