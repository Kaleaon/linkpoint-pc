import app.linkpoint.pc.AppConfig;
import app.linkpoint.pc.AtomicFiles;
import app.linkpoint.pc.PcMfaTokenStore;
import app.linkpoint.pc.UpdateKt;
import app.linkpoint.pc.Updater;
import app.linkpoint.pc.WindowsDpapiMfaProtector;
import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.Properties;
import kotlin.Unit;

/**
 * Windows CI verification helper executed via JDK 21 single-file source launcher
 * against the compiled bridge jar (app/build/linkpoint-pc.jar + app/.deps/*).
 *
 * Modes:
 *   --ntfs
 *       Verifies AtomicFiles and AppConfig atomic NTFS replacement semantics.
 *   --emit-update-scripts <dir> <pid> <stagingDirName> <zipName> <newVersion> <backupDirName>
 *       Emits the exact apply-update.bat and rollback-update.bat scripts generated
 *       by Updater.applyScriptText and rollbackScriptText for execution on Windows.
 */
public final class VerifyWindowsNtfs {
    public static void main(String[] args) throws Exception {
        if (args.length == 0) {
            throw new IllegalArgumentException("Expected --ntfs or --emit-update-scripts");
        }
        switch (args[0]) {
            case "--ntfs" -> runNtfsChecks();
            case "--dpapi-interop" -> {
                if (args.length != 4) {
                    throw new IllegalArgumentException(
                        "Usage: --dpapi-interop <canonicalScopeKey> <expectedPlaintext> <base64DotNetBlob>"
                    );
                }
                runDpapiInteropCheck(args[1], args[2], args[3]);
            }
            case "--emit-update-scripts" -> {
                if (args.length != 7) {
                    throw new IllegalArgumentException(
                        "Usage: --emit-update-scripts <dir> <pid> <stagingDir> <zipName> <newVersion> <backupDir>"
                    );
                }
                emitUpdateScripts(
                    new File(args[1]),
                    Long.parseLong(args[2]),
                    args[3],
                    args[4],
                    args[5],
                    args[6]
                );
            }
            default -> throw new IllegalArgumentException("Unknown mode: " + args[0]);
        }
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError("Windows verification failed: " + message);
        }
    }

    private static void runNtfsChecks() throws Exception {
        Path root = Files.createTempDirectory("lp-win-ntfs-");
        try {
            File target = root.resolve("nested/state/test.txt").toFile();
            require(
                AtomicFiles.INSTANCE.writeText(target, "initial-longer-content-on-ntfs"),
                "AtomicFiles.writeText should create missing parent directories and write file"
            );
            require(
                "initial-longer-content-on-ntfs".equals(Files.readString(target.toPath(), StandardCharsets.UTF_8)),
                "Initial NTFS content mismatch"
            );

            // Overwrite with shorter content (no stale trailing bytes).
            require(
                AtomicFiles.INSTANCE.writeText(target, "short"),
                "AtomicFiles.writeText should replace existing file on NTFS"
            );
            require(
                "short".equals(Files.readString(target.toPath(), StandardCharsets.UTF_8)),
                "Replaced NTFS content left trailing bytes or did not update"
            );

            // UTF-8 round-trip.
            String utf8 = "Linkpoint NTFS \u2014 caf\u00e9 \u65e5\u672c\u8a9e";
            require(
                AtomicFiles.INSTANCE.writeText(target, utf8),
                "AtomicFiles.writeText UTF-8 write failed"
            );
            require(
                utf8.equals(Files.readString(target.toPath(), StandardCharsets.UTF_8)),
                "UTF-8 content mismatch on NTFS"
            );

            // Rapid sequential atomic replacements on NTFS.
            for (int i = 0; i < 25; i++) {
                String payload = "generation-" + i;
                require(
                    AtomicFiles.INSTANCE.writeText(target, payload),
                    "Rapid NTFS replacement failed at iteration " + i
                );
                require(
                    payload.equals(Files.readString(target.toPath(), StandardCharsets.UTF_8)),
                    "Rapid NTFS replacement content mismatch at iteration " + i
                );
            }

            // Simulated crash / IO error mid-write must preserve previous content untouched.
            File protectedFile = root.resolve("protected.properties").toFile();
            require(
                AtomicFiles.INSTANCE.writeText(protectedFile, "deviceId=preserve-ntfs-id\n"),
                "Initial write to protected file failed"
            );
            boolean failedResult = AtomicFiles.INSTANCE.write(protectedFile, (OutputStream out) -> {
                try {
                    out.write("corrupted-half-write".getBytes(StandardCharsets.UTF_8));
                    throw new RuntimeException(new IOException("simulated disk full"));
                } catch (IOException e) {
                    throw new RuntimeException(e);
                }
            });
            require(!failedResult, "Failing atomic write must return false");
            require(
                "deviceId=preserve-ntfs-id\n".equals(Files.readString(protectedFile.toPath(), StandardCharsets.UTF_8)),
                "Failing atomic write corrupted existing NTFS file"
            );

            // Ensure no .tmp files remain after success or failure.
            try (var stream = Files.walk(root)) {
                long leftovers = stream
                    .filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString().endsWith(".tmp"))
                    .count();
                require(leftovers == 0, "Temporary .tmp files leaked on NTFS: " + leftovers);
            }

            // AppConfig round-trip on NTFS preserving deviceId/preferences and scrubbing legacy plaintext mfaHash.
            File settingsFile = root.resolve("linkpoint-pc.properties").toFile();
            Properties props = new Properties();
            props.setProperty("deviceId", "11111111-2222-3333-4444-555555555555");
            props.setProperty("mfaHash", "deadbeef0123456789abcdef");
            props.setProperty("username", "Windows CI Resident");
            props.setProperty("soundVolume", "42");
            AppConfig cfg = AppConfig.Companion.fromProperties(props);
            require(cfg.save(settingsFile), "AppConfig.save failed on NTFS");

            String savedSettingsText = Files.readString(settingsFile.toPath(), StandardCharsets.UTF_8);
            require(
                !savedSettingsText.contains("mfaHash") && !savedSettingsText.contains("deadbeef0123456789abcdef"),
                "Legacy plaintext mfaHash must be scrubbed from linkpoint-pc.properties on NTFS save"
            );

            AppConfig reloaded = AppConfig.Companion.load(settingsFile);
            require(
                "11111111-2222-3333-4444-555555555555".equals(reloaded.getDeviceId()),
                "AppConfig deviceId not preserved across NTFS atomic save/load"
            );
            require(
                "Windows CI Resident".equals(reloaded.getUsername()) && reloaded.getSoundVolume() == 42,
                "AppConfig preferences not preserved across NTFS atomic save/load"
            );

            // PcMfaTokenStore atomic NTFS round-trip for scoped MFA bypass tokens.
            File mfaStoreFile = root.resolve("mfa/mfa-tokens.dat").toFile();
            PcMfaTokenStore mfaStore = new PcMfaTokenStore(mfaStoreFile, false, null);
            String loginUrl = "https://login.agni.lindenlab.com/cgi-bin/login.cgi";
            require(
                mfaStore.saveToken("agni", loginUrl, "Windows CI Resident", "deadbeef0123456789abcdef"),
                "PcMfaTokenStore.saveToken failed on NTFS"
            );
            require(
                "deadbeef0123456789abcdef".equals(mfaStore.loadToken("agni", loginUrl, "Windows CI Resident")),
                "PcMfaTokenStore token not preserved across NTFS atomic save/load"
            );
            require(
                mfaStore.removeToken("agni", loginUrl, "Windows CI Resident")
                    && mfaStore.loadToken("agni", loginUrl, "Windows CI Resident").isEmpty(),
                "PcMfaTokenStore.removeToken did not clear token on NTFS"
            );

            System.out.println("PASS: NTFS AtomicFiles and AppConfig verification succeeded.");
        } finally {
            deleteRecursively(root);
        }
    }

    private static void runDpapiInteropCheck(
        String canonicalScopeKey,
        String expectedPlaintext,
        String base64DotNetBlob
    ) {
        byte[] entropy = canonicalScopeKey.getBytes(StandardCharsets.UTF_8);
        byte[] dotNetBlob = Base64.getDecoder().decode(base64DotNetBlob);
        byte[] decrypted = WindowsDpapiMfaProtector.INSTANCE.unprotect(dotNetBlob, entropy);
        require(decrypted != null, "WindowsDpapiMfaProtector.unprotect returned null for .NET ProtectedData blob");
        String recovered = new String(decrypted, StandardCharsets.UTF_8);
        require(
            expectedPlaintext.equals(recovered),
            "DPAPI interop plaintext mismatch: expected '" + expectedPlaintext + "', got '" + recovered + "'"
        );

        byte[] wrongEntropy = (canonicalScopeKey + "-mismatch").getBytes(StandardCharsets.UTF_8);
        require(
            WindowsDpapiMfaProtector.INSTANCE.unprotect(dotNetBlob, wrongEntropy) == null,
            "WindowsDpapiMfaProtector.unprotect must fail closed on wrong entropy"
        );

        byte[] jnaBlob = WindowsDpapiMfaProtector.INSTANCE.protect(
            expectedPlaintext.getBytes(StandardCharsets.UTF_8),
            entropy
        );
        require(jnaBlob != null && jnaBlob.length > 0, "WindowsDpapiMfaProtector.protect returned null/empty");
        byte[] jnaRoundTrip = WindowsDpapiMfaProtector.INSTANCE.unprotect(jnaBlob, entropy);
        require(
            jnaRoundTrip != null && expectedPlaintext.equals(new String(jnaRoundTrip, StandardCharsets.UTF_8)),
            "WindowsDpapiMfaProtector JNA self round-trip failed"
        );
        System.out.println("JNA_DPAPI_B64=" + Base64.getEncoder().encodeToString(jnaBlob));
        System.out.println("PASS: Windows DPAPI .NET ProtectedData <-> JNA Crypt32Util interop verified.");
    }

    private static void emitUpdateScripts(
        File dir,
        long pid,
        String stagingDirName,
        String zipName,
        String newVersion,
        String backupDirName
    ) throws Exception {
        if (!dir.isDirectory() && !dir.mkdirs()) {
            throw new IOException("Could not create directory: " + dir);
        }
        String applyText = Updater.INSTANCE.applyScriptText(pid, stagingDirName, zipName, newVersion);
        String rollbackText = UpdateKt.rollbackScriptText(pid, backupDirName);
        Files.writeString(new File(dir, "apply-update.bat").toPath(), applyText, StandardCharsets.US_ASCII);
        Files.writeString(new File(dir, "rollback-update.bat").toPath(), rollbackText, StandardCharsets.US_ASCII);
        System.out.println("Emitted apply-update.bat and rollback-update.bat in " + dir.getAbsolutePath());
    }

    private static void deleteRecursively(Path root) {
        try (var stream = Files.walk(root)) {
            stream.sorted((a, b) -> b.compareTo(a)).forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (IOException ignored) {
                }
            });
        } catch (IOException ignored) {
        }
    }
}
