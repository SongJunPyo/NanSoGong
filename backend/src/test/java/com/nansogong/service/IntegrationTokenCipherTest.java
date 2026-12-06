package com.nansogong.service;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** 쇼핑몰 연결 토큰 암호화 (#465): AES-256-GCM 왕복 · 다른 칸(AAD) 거부 · 변조 거부 · 키 길이 */
class IntegrationTokenCipherTest {

    private static byte[] key(int length) {
        byte[] key = new byte[length];
        for (int i = 0; i < length; i++) {
            key[i] = (byte) i;
        }
        return key;
    }

    private final IntegrationTokenCipher cipher = new IntegrationTokenCipher(key(32));

    @Test
    void roundTrip() {
        assertThat(cipher.decrypt(cipher.encrypt("tok", "1:saebyeok"), "1:saebyeok")).isEqualTo("tok");
    }

    @Test
    void sameInputDifferentCiphertext() {
        assertThat(cipher.encrypt("tok", "1:saebyeok")).isNotEqualTo(cipher.encrypt("tok", "1:saebyeok"));
    }

    @Test
    void storedValueHasVersionPrefixAndNoPlaintext() {
        String stored = cipher.encrypt("tok-secret", "1:saebyeok");
        assertThat(stored).startsWith("v1:").doesNotContain("tok-secret");
    }

    @Test
    void rejectsOtherAad() {
        String stored = cipher.encrypt("tok", "1:saebyeok");
        assertThatThrownBy(() -> cipher.decrypt(stored, "2:saebyeok"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageNotContaining("tok");
    }

    @Test
    void rejectsTampered() {
        String stored = cipher.encrypt("tok", "1:saebyeok");
        char last = stored.charAt(stored.length() - 2);
        String tampered = stored.substring(0, stored.length() - 2) + (last == 'A' ? 'B' : 'A') + stored.charAt(stored.length() - 1);
        assertThatThrownBy(() -> cipher.decrypt(tampered, "1:saebyeok")).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void rejectsUnknownPrefixAndGarbage() {
        assertThatThrownBy(() -> cipher.decrypt("v2:AAAA", "1:saebyeok")).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> cipher.decrypt("v1:!!!", "1:saebyeok")).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> cipher.decrypt("v1:AAAA", "1:saebyeok")).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void badKeyDoesNotStopStartupButCannotEncrypt() {
        IntegrationTokenCipher bad = new IntegrationTokenCipher(key(16));      // 서버는 떠야 한다 (쇼핑몰 연결만 못 씀)
        assertThat(bad.configured()).isFalse();
        assertThatThrownBy(() -> bad.encrypt("tok", "1:saebyeok")).isInstanceOf(IllegalStateException.class);
        assertThat(cipher.configured()).isTrue();
    }

    @Test
    void nonBase64KeyDoesNotStopStartup() {
        assertThat(IntegrationTokenCipher.fromBase64("not base64!!").configured()).isFalse();
        assertThat(IntegrationTokenCipher.fromBase64(null).configured()).isFalse();
    }
}
