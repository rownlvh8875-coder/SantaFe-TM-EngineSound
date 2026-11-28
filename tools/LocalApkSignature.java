import com.android.apksig.ApkSigner;
import com.android.apksig.ApkVerifier;
import java.io.File;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.cert.X509Certificate;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;

class LocalApkSignature {
    private static final String ALIAS = "tm-engine-sound";

    public static void main(String[] args) throws Exception {
        if (args.length == 2 && "verify".equals(args[0])) {
            verifyKitKat(new File(args[1]));
            return;
        }
        if (args.length != 5 || !"sign".equals(args[0])) {
            throw new IllegalArgumentException("verify APK | sign INPUT OUTPUT KEYSTORE PASSWORD_FILE");
        }
        char[] password = Files.readString(Path.of(args[4])).strip().toCharArray();
        try (InputStream keyFile = Files.newInputStream(Path.of(args[3]))) {
            KeyStore store = KeyStore.getInstance("PKCS12");
            store.load(keyFile, password);
            PrivateKey key = (PrivateKey) store.getKey(ALIAS, password);
            X509Certificate cert = (X509Certificate) store.getCertificate(ALIAS);
            ApkSigner.SignerConfig signer = new ApkSigner.SignerConfig.Builder(
                    "TM", key, List.of(cert)).build();
            new ApkSigner.Builder(List.of(signer))
                    .setInputApk(new File(args[1])).setOutputApk(new File(args[2]))
                    .setMinSdkVersion(19)
                    .setV1SigningEnabled(true).setV2SigningEnabled(true)
                    .setV3SigningEnabled(false).setV4SigningEnabled(false)
                    .setOtherSignersSignaturesPreserved(false)
                    .setAlignmentPreserved(false)
                    .build().sign();
        } finally {
            Arrays.fill(password, '\0');
        }
        verifyKitKat(new File(args[2]));
    }

    private static void verifyKitKat(File apk) throws Exception {
        ApkVerifier.Result result = new ApkVerifier.Builder(apk)
                .setMinCheckedPlatformVersion(19).setMaxCheckedPlatformVersion(19)
                .build().verify();
        System.out.printf("Android API 19: verified=%s v1=%s warnings=%s%n",
                result.isVerified(), result.isVerifiedUsingV1Scheme(), result.getWarnings());
        if (!result.isVerified() || !result.isVerifiedUsingV1Scheme()) {
            throw new IllegalStateException(result.getAllErrors().toString());
        }
        for (X509Certificate cert : result.getSignerCertificates()) {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(cert.getEncoded());
            System.out.printf("certificate: %s / SHA-256 %s%n", cert.getSubjectX500Principal(),
                    HexFormat.of().formatHex(hash));
        }
    }
}
