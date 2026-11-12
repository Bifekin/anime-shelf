package com.animeshelf.app;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.bouncycastle.crypto.generators.Argon2BytesGenerator;
import org.bouncycastle.crypto.params.Argon2Parameters;

final class VaultCrypto {
    static final int CHUNK = 256 * 1024;
    static final int ARGON_MEMORY = 65536, ARGON_ITERATIONS = 3, ARGON_LANES = 4;
    private static final SecureRandom RANDOM = new SecureRandom();

    static byte[] random(int size) {
        byte[] bytes = new byte[size];
        RANDOM.nextBytes(bytes);
        return bytes;
    }

    static String encode(byte[] bytes) { return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes); }
    static byte[] decode(String value, int size) throws IOException {
        try {
            byte[] bytes = Base64.getUrlDecoder().decode(value);
            if (bytes.length != size || !encode(bytes).equals(value)) throw new IOException("保险箱字段格式不正确");
            return bytes;
        } catch (IllegalArgumentException invalid) { throw new IOException("保险箱字段格式不正确", invalid); }
    }

    static byte[] passwordKey(char[] password, byte[] salt) {
        Argon2BytesGenerator generator = new Argon2BytesGenerator();
        generator.init(new Argon2Parameters.Builder(Argon2Parameters.ARGON2_id)
                .withVersion(Argon2Parameters.ARGON2_VERSION_13).withSalt(salt)
                .withMemoryAsKB(ARGON_MEMORY).withIterations(ARGON_ITERATIONS).withParallelism(ARGON_LANES).build());
        byte[] key = new byte[32];
        generator.generateBytes(password, key);
        return key;
    }

    static byte[] subkey(byte[] key, String purpose) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(key, "HmacSHA256"));
        return mac.doFinal(purpose.getBytes(StandardCharsets.UTF_8));
    }

    private static Cipher cipher(int mode, byte[] key, byte[] nonce, byte[] aad) throws Exception {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(mode, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, nonce));
        cipher.updateAAD(aad);
        return cipher;
    }

    static byte[] seal(byte[] key, String scope, byte[] plain) throws Exception {
        byte[] nonce = random(12);
        byte[] body = cipher(Cipher.ENCRYPT_MODE, key, nonce, scope.getBytes(StandardCharsets.UTF_8)).doFinal(plain);
        return ByteBuffer.allocate(nonce.length + body.length).put(nonce).put(body).array();
    }

    static byte[] open(byte[] key, String scope, byte[] sealed) throws Exception {
        if (sealed.length < 28) throw new IOException("加密记录不完整");
        return cipher(Cipher.DECRYPT_MODE, key, Arrays.copyOf(sealed, 12), scope.getBytes(StandardCharsets.UTF_8))
                .doFinal(sealed, 12, sealed.length - 12);
    }

    private static Cipher block(int mode, byte[] key, String scope, long index, int size) throws Exception {
        byte[] label = scope.getBytes(StandardCharsets.UTF_8);
        // Each immutable object has a fresh key. A counter is unique within that key.
        byte[] nonce = ByteBuffer.allocate(12).putInt(1).putLong(index).array();
        byte[] aad = ByteBuffer.allocate(label.length + 12).put(label).putLong(index).putInt(size).array();
        return cipher(mode, key, nonce, aad);
    }

    static final class Digest {
        final long length;
        final String sha;
        Digest(long length, byte[] sha) { this.length = length; this.sha = encode(sha); }
    }

    static Digest encrypt(InputStream source, OutputStream target, byte[] key, String scope) throws Exception {
        DataOutputStream output = new DataOutputStream(target);
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        byte[] buffer = new byte[CHUNK];
        long length = 0;
        try {
            for (long index = 0; ; index++) {
                int used = 0;
                while (used < buffer.length) {
                    int count = source.read(buffer, used, buffer.length - used);
                    if (count < 0) break;
                    used += count;
                }
                output.writeInt(used);
                output.write(block(Cipher.ENCRYPT_MODE, key, scope, index, used).doFinal(buffer, 0, used));
                if (used == 0) break;
                length = Math.addExact(length, used);
                digest.update(buffer, 0, used);
            }
            output.flush();
            return new Digest(length, digest.digest());
        } finally { Arrays.fill(buffer, (byte) 0); }
    }

    static void decrypt(InputStream source, OutputStream target, byte[] key, String scope,
                        long expectedLength, String expectedHash) throws Exception {
        DataInputStream input = new DataInputStream(source);
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        long length = 0;
        for (long index = 0; ; index++) {
            int size = input.readInt();
            if (size < 0 || size > CHUNK || size > expectedLength - length) throw new IOException("密文对象长度不正确");
            byte[] sealed = new byte[size + 16];
            input.readFully(sealed);
            byte[] plain = block(Cipher.DECRYPT_MODE, key, scope, index, size).doFinal(sealed);
            try {
                if (size == 0) break;
                if (target != null) target.write(plain);
                digest.update(plain);
                length += size;
            } finally { Arrays.fill(plain, (byte) 0); }
        }
        if (input.read() != -1 || length != expectedLength
                || !MessageDigest.isEqual(digest.digest(), decode(expectedHash, 32)))
            throw new IOException("密文对象不完整或摘要不匹配");
    }

    private VaultCrypto() {}
}
