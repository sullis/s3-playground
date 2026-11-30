package io.github.sullis.s3.playground;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;


@Testcontainers
public class S3AwsEmulatorTest extends AbstractS3Test {
  private static final String TRUST_STORE_PROP = "javax.net.ssl.trustStore";
  private static final String TRUST_STORE_TYPE_PROP = "javax.net.ssl.trustStoreType";
  private static final String TRUST_STORE_PASSWORD_PROP = "javax.net.ssl.trustStorePassword";

  @Container
  private static final AwsEmulatorContainer EMULATOR = new AwsEmulatorContainer();

  private Path trustStoreFile;
  private String previousTrustStore;
  private String previousTrustStoreType;
  private String previousTrustStorePassword;

  // The CRT HTTP clients read the JVM trust store system properties, so point them at the emulator's CA.
  @BeforeAll
  void installTrustStoreSystemProperties() throws IOException {
    trustStoreFile = Files.createTempFile("aws-emulator-truststore", ".p12");
    Files.write(trustStoreFile, EMULATOR.getTrustStorePkcs12());
    previousTrustStore = System.getProperty(TRUST_STORE_PROP);
    previousTrustStoreType = System.getProperty(TRUST_STORE_TYPE_PROP);
    previousTrustStorePassword = System.getProperty(TRUST_STORE_PASSWORD_PROP);
    System.setProperty(TRUST_STORE_PROP, trustStoreFile.toString());
    System.setProperty(TRUST_STORE_TYPE_PROP, "PKCS12");
    System.setProperty(TRUST_STORE_PASSWORD_PROP, "");
  }

  @AfterAll
  void restoreTrustStoreSystemProperties() throws IOException {
    restore(TRUST_STORE_PROP, previousTrustStore);
    restore(TRUST_STORE_TYPE_PROP, previousTrustStoreType);
    restore(TRUST_STORE_PASSWORD_PROP, previousTrustStorePassword);
    Files.deleteIfExists(trustStoreFile);
  }

  private static void restore(String key, String value) {
    if (value == null) {
      System.clearProperty(key);
    } else {
      System.setProperty(key, value);
    }
  }

  @Override
  public ObjectStorageProvider objectStorageProvider() {
    return new ObjectStorageProvider.AwsEmulator(EMULATOR);
  }

}
