package com.nansogong.service;

import com.nansogong.common.AppProperties;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;

/**
 * 연동 인증값(쇼핑몰 연결 토큰, #465) 암호화. AES-256-GCM, 키 = app.crypto.credential-key (CREDENTIAL_ENCRYPTION_KEY, Base64 32바이트).
 * 저장 모양: "v1:" + Base64(IV 12바이트 + 암호문 + 태그). AAD 에 저장 위치(매장 · 쇼핑몰)를 넣어 다른 칸으로 옮겨 붙인 값을 거부한다.
 * 예외 메시지에 원문 · 키를 넣지 않는다.
 */
@Component
public class IntegrationTokenCipher {

    private static final String PREFIX = "v1:";
    private static final int IV_BYTES = 12;
    private static final int TAG_BITS = 128;

    private final SecretKeySpec key;       // 키가 Base64 32바이트가 아니면 null: 서버는 뜨고 쇼핑몰 연결만 못 쓴다 (503)
    private final SecureRandom random = new SecureRandom();

    @Autowired
    public IntegrationTokenCipher(AppProperties props) {
        this(decodeKey(props.crypto().credentialKey()));
    }

    IntegrationTokenCipher(byte[] key) {
        this.key = key != null && key.length == 32 ? new SecretKeySpec(key, "AES") : null;
    }

    static IntegrationTokenCipher fromBase64(String base64) {
        return new IntegrationTokenCipher(decodeKey(base64));
    }

    private static byte[] decodeKey(String base64) {
        try {
            return base64 == null ? null : Base64.getDecoder().decode(base64);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /** CREDENTIAL_ENCRYPTION_KEY 가 Base64 32바이트일 때만 true */
    public boolean configured() {
        return key != null;
    }

    public String encrypt(String plaintext, String aad) {
        requireKey();
        byte[] iv = new byte[IV_BYTES];
        random.nextBytes(iv);
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, iv));
            cipher.updateAAD(aad.getBytes(StandardCharsets.UTF_8));
            byte[] encrypted = cipher.doFinal(plaintext.getBytes(StandardCharsets.UTF_8));
            return PREFIX + Base64.getEncoder().encodeToString(ByteBuffer.allocate(IV_BYTES + encrypted.length).put(iv).put(encrypted).array());
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("연결 토큰을 암호화할 수 없습니다");
        }
    }

    public String decrypt(String stored, String aad) {
        requireKey();
        if (stored == null || !stored.startsWith(PREFIX)) {
            throw failed();
        }
        try {
            byte[] all = Base64.getDecoder().decode(stored.substring(PREFIX.length()));
            if (all.length <= IV_BYTES) {
                throw failed();
            }
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, all, 0, IV_BYTES));
            cipher.updateAAD(aad.getBytes(StandardCharsets.UTF_8));
            return new String(cipher.doFinal(all, IV_BYTES, all.length - IV_BYTES), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException | GeneralSecurityException e) {
            throw failed();
        }
    }

    private void requireKey() {
        if (key == null) {
            throw new IllegalStateException("CREDENTIAL_ENCRYPTION_KEY 는 Base64 32바이트여야 합니다");
        }
    }

    private static IllegalStateException failed() {
        return new IllegalStateException("연결 토큰을 복호화할 수 없습니다");
    }
}
