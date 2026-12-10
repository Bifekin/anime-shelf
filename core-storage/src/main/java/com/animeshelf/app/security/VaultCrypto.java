package com.animeshelf.app.security;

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

public final class VaultCrypto {
    public static final int CHUNK = 256 * 1024;
    public static final int ARGON_MEMORY = 65536, ARGON_ITERATIONS = 3, ARGON_LANES = 4;
    private static final int IO_BUFFER = 64 * 1024;
    private static final int GCM_TAG_BYTES = 16;
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final ThreadLocal<Buffers> BUFFERS=ThreadLocal.withInitial(Buffers::new);

    private static final class Buffers {
        final byte[] input=new byte[CHUNK+GCM_TAG_BYTES];
        final byte[] output=new byte[CHUNK+GCM_TAG_BYTES];
        boolean busy;
    }

    private static Buffers borrowBuffers(){
        Buffers reusable=BUFFERS.get();
        if(reusable.busy)reusable=new Buffers();
        reusable.busy=true;
        return reusable;
    }

    public static byte[] random(int size) {
        byte[] bytes = new byte[size];
        RANDOM.nextBytes(bytes);
        return bytes;
    }

    public static String encode(byte[] bytes) { return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes); }

    public static byte[] decode(String value, int size) throws IOException {
        try {
            byte[] bytes = Base64.getUrlDecoder().decode(value);
            if (bytes.length != size || !encode(bytes).equals(value)) throw new IOException("保险箱字段格式不正确");
            return bytes;
        } catch (IllegalArgumentException invalid) { throw new IOException("保险箱字段格式不正确", invalid); }
    }

    public static byte[] passwordKey(char[] password, byte[] salt) {
        Argon2BytesGenerator generator = new Argon2BytesGenerator();
        generator.init(new Argon2Parameters.Builder(Argon2Parameters.ARGON2_id)
                .withVersion(Argon2Parameters.ARGON2_VERSION_13).withSalt(salt)
                .withMemoryAsKB(ARGON_MEMORY).withIterations(ARGON_ITERATIONS).withParallelism(ARGON_LANES).build());
        byte[] key = new byte[32];
        generator.generateBytes(password, key);
        return key;
    }

    public static byte[] subkey(byte[] key, String purpose) throws Exception {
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

    public static byte[] seal(byte[] key, String scope, byte[] plain) throws Exception {
        byte[] nonce = random(12);
        byte[] body = cipher(Cipher.ENCRYPT_MODE, key, nonce, scope.getBytes(StandardCharsets.UTF_8)).doFinal(plain);
        return ByteBuffer.allocate(nonce.length + body.length).put(nonce).put(body).array();
    }

    public static byte[] open(byte[] key, String scope, byte[] sealed) throws Exception {
        if (sealed.length < 28) throw new IOException("加密记录不完整");
        return cipher(Cipher.DECRYPT_MODE, key, Arrays.copyOf(sealed, 12), scope.getBytes(StandardCharsets.UTF_8))
                .doFinal(sealed, 12, sealed.length - 12);
    }

    public static final class Digest {
        public final long length;
        public final String sha;
        public Digest(long length, byte[] sha) { this.length = length; this.sha = encode(sha); }
    }

    public static Digest encrypt(InputStream source, OutputStream target, byte[] key, String scope) throws Exception {
        InputStream bufferedIn = source instanceof BufferedInputStream ? source : new BufferedInputStream(source, IO_BUFFER);
        BufferedOutputStream bufferedOut = target instanceof BufferedOutputStream
                ? (BufferedOutputStream) target : new BufferedOutputStream(target, IO_BUFFER);
        DataOutputStream output = new DataOutputStream(bufferedOut);
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        SecretKeySpec keySpec = new SecretKeySpec(key, "AES");
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        byte[] label = scope.getBytes(StandardCharsets.UTF_8);
        // Each immutable object has a fresh key. A counter is unique within that key.
        byte[] nonce = new byte[12];
        ByteBuffer nonceBuf = ByteBuffer.wrap(nonce);
        nonceBuf.putInt(0, 1);
        byte[] aad = new byte[label.length + 12];
        System.arraycopy(label, 0, aad, 0, label.length);
        ByteBuffer aadBuf = ByteBuffer.wrap(aad);
        Buffers buffers=borrowBuffers();
        byte[] inBuf=buffers.input, outBuf=buffers.output;
        long length = 0;
        try {
            for (long index = 0; ; index++) {
                int used = 0;
                while (used < CHUNK) {
                    int count = bufferedIn.read(inBuf, used, CHUNK - used);
                    if (count < 0) break;
                    used += count;
                }
                nonceBuf.putLong(4, index);
                aadBuf.putLong(label.length, index);
                aadBuf.putInt(label.length + 8, used);
                cipher.init(Cipher.ENCRYPT_MODE, keySpec, new GCMParameterSpec(128, nonce));
                cipher.updateAAD(aad);
                int outLen = cipher.doFinal(inBuf, 0, used, outBuf, 0);
                output.writeInt(used);
                output.write(outBuf, 0, outLen);
                if (used == 0) break;
                length = Math.addExact(length, used);
                digest.update(inBuf, 0, used);
            }
            output.flush();
            return new Digest(length, digest.digest());
        } finally {
            Arrays.fill(inBuf, (byte) 0);
            Arrays.fill(outBuf, (byte) 0);
            buffers.busy=false;
            Arrays.fill(nonce, (byte) 0);
            Arrays.fill(aad, (byte) 0);
            Arrays.fill(label, (byte) 0);
        }
    }

    public static void decrypt(InputStream source, OutputStream target, byte[] key, String scope,
                               long expectedLength, String expectedHash) throws Exception {
        InputStream bufferedIn = source instanceof BufferedInputStream ? source : new BufferedInputStream(source, IO_BUFFER);
        DataInputStream input = new DataInputStream(bufferedIn);
        OutputStream bufferedOut = target == null ? null
                : (target instanceof BufferedOutputStream || target instanceof ByteArrayOutputStream
                        ? target : new BufferedOutputStream(target, IO_BUFFER));
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        SecretKeySpec keySpec = new SecretKeySpec(key, "AES");
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        byte[] label = scope.getBytes(StandardCharsets.UTF_8);
        byte[] nonce = new byte[12];
        ByteBuffer nonceBuf = ByteBuffer.wrap(nonce);
        nonceBuf.putInt(0, 1);
        byte[] aad = new byte[label.length + 12];
        System.arraycopy(label, 0, aad, 0, label.length);
        ByteBuffer aadBuf = ByteBuffer.wrap(aad);
        Buffers buffers=borrowBuffers();
        byte[] inBuf=buffers.input, outBuf=buffers.output;
        long length = 0;
        try {
            for (long index = 0; ; index++) {
                int size = input.readInt();
                if (size < 0 || size > CHUNK || size > expectedLength - length) throw new IOException("密文对象长度不正确");
                int sealedLen = size + GCM_TAG_BYTES;
                input.readFully(inBuf, 0, sealedLen);
                nonceBuf.putLong(4, index);
                aadBuf.putLong(label.length, index);
                aadBuf.putInt(label.length + 8, size);
                cipher.init(Cipher.DECRYPT_MODE, keySpec, new GCMParameterSpec(128, nonce));
                cipher.updateAAD(aad);
                int plainLen = cipher.doFinal(inBuf, 0, sealedLen, outBuf, 0);
                if (size == 0) break;
                if (bufferedOut != null) bufferedOut.write(outBuf, 0, plainLen);
                digest.update(outBuf, 0, plainLen);
                length += size;
            }
            if (input.read() != -1 || length != expectedLength
                    || !MessageDigest.isEqual(digest.digest(), decode(expectedHash, 32)))
                throw new IOException("密文对象不完整或摘要不匹配");
            if (bufferedOut != null) bufferedOut.flush();
        } finally {
            Arrays.fill(inBuf, (byte) 0);
            Arrays.fill(outBuf, (byte) 0);
            buffers.busy=false;
            Arrays.fill(nonce, (byte) 0);
            Arrays.fill(aad, (byte) 0);
            Arrays.fill(label, (byte) 0);
        }
    }

    private VaultCrypto() {}
}
