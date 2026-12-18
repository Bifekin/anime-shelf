import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.cert.X509Certificate;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.Properties;

/** Check a local offline backup without importing it or exporting any key material. */
public final class VerifyReleaseKey {
    public static void main(String[] args) {
        try {
            verify(args);
        } catch (Exception failure) {
            // Do not print the password, path, provider exceptions or certificate details.
            System.err.println("Unable to verify the release identity. Check the backup, password and public pin.");
            System.exit(1);
        }
    }

    private static void verify(String[] args) throws Exception {
        if (args.length != 2) throw new IllegalArgumentException();
        Properties pins = new Properties();
        try (var input = Files.newInputStream(Path.of(args[1]))) {
            pins.load(input);
        }
        byte[] expected = HexFormat.of().parseHex(pins.getProperty("release"));
        if (expected.length != 32) throw new IllegalArgumentException();
        var console = System.console();
        char[] password;
        if (console != null) password=console.readPassword("Signing password: ");
        else {
            String line=new BufferedReader(new InputStreamReader(System.in, StandardCharsets.US_ASCII)).readLine();
            if (line == null) throw new IllegalArgumentException();
            password=line.toCharArray();
        }
        if (password == null) throw new IllegalArgumentException();
        try {
            var store = KeyStore.getInstance("PKCS12");
            try (var in = Files.newInputStream(Path.of(args[0]))) {
                store.load(in, password);
            }
            if (!(store.getCertificate("animeshelf") instanceof X509Certificate certificate))
                throw new IllegalArgumentException();
            byte[] actual = MessageDigest.getInstance("SHA-256").digest(certificate.getEncoded());
            if (!MessageDigest.isEqual(actual,expected)) throw new IllegalArgumentException();
            certificate.checkValidity();
            if (!(store.getKey("animeshelf",password) instanceof PrivateKey key))
                throw new IllegalArgumentException();

            byte[] challenge = new byte[32];
            new SecureRandom().nextBytes(challenge);
            var proof = Signature.getInstance("SHA256withRSA");
            proof.initSign(key);
            proof.update(challenge);
            byte[] signed = proof.sign();
            proof.initVerify(certificate);
            proof.update(challenge);
            if (!proof.verify(signed)) throw new IllegalArgumentException();
            System.out.println("Verified release certificate SHA-256 " + HexFormat.of().formatHex(actual));
        } finally {
            Arrays.fill(password, '\0');
        }
    }
}
