import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Provider;
import java.security.SecureRandom;
import java.security.Security;
import java.util.Set;

import org.bouncycastle.jcajce.spec.MLDSAParameterSpec;
import org.bouncycastle.jce.provider.BouncyCastleProvider;

public class GeneratePqKeys {

    public static void main(String[] args) throws Exception {
        Path outDir = null;
        boolean force = false;
        for (String arg : args) {
            if ("--force".equals(arg)) {
                force = true;
            } else if (arg.startsWith("-")) {
                System.err.println("Unknown option: " + arg);
                usage();
                System.exit(2);
            } else if (outDir == null) {
                outDir = Path.of(arg);
            } else {
                usage();
                System.exit(2);
            }
        }
        if (outDir == null) {
            usage();
            System.exit(2);
        }

        Files.createDirectories(outDir);
        Path privPath = outDir.resolve("pq-private-key.bin");
        Path pubPath = outDir.resolve("pq-public-key.bin");

        if (!force && (Files.exists(privPath) || Files.exists(pubPath))) {
            System.err.println("PQ key files already exist in " + outDir + " (use --force to overwrite)");
            System.exit(1);
        }

        Provider bc = new BouncyCastleProvider();
        Security.addProvider(bc);

        KeyPairGenerator kpg = KeyPairGenerator.getInstance("ML-DSA", "BC");
        kpg.initialize(MLDSAParameterSpec.ml_dsa_65, new SecureRandom());
        KeyPair kp = kpg.generateKeyPair();

        byte[] priv = kp.getPrivate().getEncoded(); // PKCS#8
        byte[] pub = kp.getPublic().getEncoded();    // X.509 SubjectPublicKeyInfo

        Set<PosixFilePermission> ownerOnly = PosixFilePermissions.fromString("rw-------");
        writeFile(privPath, priv, ownerOnly);
        writeFile(pubPath, pub, ownerOnly);

        System.out.println("ML-DSA-65 PQ keys generated.");
    }

    private static void writeFile(Path path, byte[] data, Set<PosixFilePermission> perms) throws Exception {
        Path tmp = path.resolveSibling(path.getFileName() + ".tmp");
        try {
            Files.write(tmp, data, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE);
            try {
                Files.setPosixFilePermissions(tmp, perms);
            } catch (UnsupportedOperationException ignored) {
                // Non-POSIX filesystem; best effort.
            }
            try {
                Files.move(tmp, path, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (Exception e) {
                Files.move(tmp, path, StandardCopyOption.REPLACE_EXISTING);
            }
            try {
                Files.setPosixFilePermissions(path, perms);
            } catch (UnsupportedOperationException ignored) {
                // Non-POSIX filesystem; best effort.
            }
        } finally {
            try {
                Files.deleteIfExists(tmp);
            } catch (Exception ignored) {
                // temp file already moved or cannot be removed
            }
        }
    }

    private static void usage() {
        System.err.println("Usage: java -cp <bcprov.jar> scripts/GeneratePqKeys.java <output-dir> [--force]");
    }
}
