import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.*;
import java.security.*;
import java.security.cert.Certificate;
import java.security.interfaces.RSAPublicKey;
import java.util.*;

/** Helper for generate_release_keystore.ps1. The private key never enters the checkout. */
public final class ReleaseKey {
    public static void main(String[] args) throws Exception {
        if (args.length != 0 || !System.getProperty("os.name").startsWith("Windows"))
            throw new IllegalArgumentException("Use Windows and a private user profile");
        Path home = Path.of(System.getProperty("user.home")).toRealPath();
        Path box = home.resolve("AnimeShelf-Signing");
        if (box.startsWith(Path.of(".").toRealPath()))
            throw new FileAlreadyExistsException(box.toString());
        if (!Files.exists(box, LinkOption.NOFOLLOW_LINKS)) Files.createDirectory(box);
        if (!Files.isDirectory(box, LinkOption.NOFOLLOW_LINKS) || !box.toRealPath().equals(box))
            throw new FileAlreadyExistsException(box.toString());
        try (var entries = Files.list(box)) {
            if (entries.findAny().isPresent()) throw new FileAlreadyExistsException(box.toString());
        }
        UserPrincipal owner = Files.getOwner(box);
        Files.getFileAttributeView(box, AclFileAttributeView.class).setAcl(List.of(
                AclEntry.newBuilder().setType(AclEntryType.ALLOW).setPrincipal(owner)
                        .setPermissions(EnumSet.allOf(AclEntryPermission.class))
                        .setFlags(AclEntryFlag.FILE_INHERIT, AclEntryFlag.DIRECTORY_INHERIT).build()));
        Path key = box.resolve("animeshelf.p12");
        // Read from the generator's private pipe. No password in process arguments or logs.
        var reader = new java.io.BufferedReader(new java.io.InputStreamReader(System.in, StandardCharsets.US_ASCII));
        String encrypted = reader.readLine();
        String password = reader.readLine();
        if (encrypted == null || !encrypted.matches("(?i)01000000[0-9a-f]{200,}") ||
                password == null || !password.matches("[a-zA-Z0-9_-]{48}"))
            throw new GeneralSecurityException("Use generate_release_keystore.ps1 from the Windows profile");
        Files.writeString(box.resolve("password.dpapi"), encrypted, StandardOpenOption.CREATE_NEW);
        ProcessBuilder create = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "keytool.exe").toString(),
                "-genkeypair", "-storetype", "PKCS12", "-keystore", key.toString(),
                "-alias", "animeshelf", "-dname", "CN=AnimeShelf,OU=Android Release,O=AnimeShelf",
                "-keyalg", "RSA", "-keysize", "4096", "-sigalg", "SHA256withRSA",
                "-validity", "15000", "-storepass:env", "ANIME_LOCAL_NEW_KEY", "-noprompt");
        create.environment().put("ANIME_LOCAL_NEW_KEY",password);
        if (create.start().waitFor()!=0) throw new GeneralSecurityException("Keytool failed");
        KeyStore store=KeyStore.getInstance("PKCS12");
        try(var in=Files.newInputStream(key)){store.load(in,password.toCharArray());}
        Certificate certificate=store.getCertificate("animeshelf");
        if (!(store.getKey("animeshelf",password.toCharArray()) instanceof PrivateKey)
                || ((RSAPublicKey)certificate.getPublicKey()).getModulus().bitLength()!=4096)
            throw new GeneralSecurityException("Unexpected entry");
        String hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(certificate.getEncoded()));
        System.out.println("Certificate SHA-256 "+hash);
    }
}
