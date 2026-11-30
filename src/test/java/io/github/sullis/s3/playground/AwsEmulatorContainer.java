package io.github.sullis.s3.playground;

import com.github.dockerjava.api.command.InspectContainerResponse;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Future;
import javax.net.ssl.TrustManagerFactory;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.images.builder.ImageFromDockerfile;
import org.testcontainers.utility.DockerImageName;
import org.testcontainers.utility.LazyFuture;

/**
 * Testcontainers container for the official AWS Emulator
 * (<a href="https://docs.aws.amazon.com/emulator/latest/userguide/what-is-service.html">docs</a>).
 *
 * <p>Because AWS does not publish a prebuilt container image, the default no-arg constructor builds
 * an image on demand using {@link ImageFromDockerfile} based on
 * {@code public.ecr.aws/amazonlinux/amazonlinux:2023-minimal} and the LTS RPM for the Docker
 * daemon's architecture ({@code x86_64} or {@code aarch64}). Alternatively, pass an already-built
 * image name via {@link #AwsEmulatorContainer(DockerImageName)} or {@link #AwsEmulatorContainer(String)}.
 */
public class AwsEmulatorContainer extends GenericContainer<AwsEmulatorContainer> {

  public static final int PORT = 9297;

  private static final String DEFAULT_BASE_IMAGE = "public.ecr.aws/amazonlinux/amazonlinux:2023-minimal";
  private static final String RPM_URL_TEMPLATE =
      "https://downloads.aws.com/aws-emulator/packages/aws-emulator/LTS/latest/aws-emulator-%s.rpm";
  private static final String EMULATOR_HOME = "/home/emulator";
  private static final String DEFAULT_REGION = "us-east-1";
  private static final String DISABLED_AUTH_CREDENTIAL = "test";
  private static final Future<String> DEFAULT_IMAGE = createDefaultImage();

  private boolean authEnabled = true;
  private String accessKey;
  private String secretKey;
  private byte[] caCertificatePem;
  private byte[] trustStorePkcs12;

  public AwsEmulatorContainer() {
    this(DEFAULT_IMAGE);
  }

  public AwsEmulatorContainer(final DockerImageName dockerImageName) {
    super(dockerImageName);
    initDefaults();
  }

  public AwsEmulatorContainer(final String dockerImageName) {
    this(DockerImageName.parse(dockerImageName));
  }

  public AwsEmulatorContainer(final Future<String> image) {
    super(image);
    initDefaults();
  }

  private void initDefaults() {
    withExposedPorts(PORT);
    waitingFor(
        Wait.forHttps("/__admin/health")
            .forPort(PORT)
            .allowInsecure()
            .forStatusCode(200)
            .forResponsePredicate(body -> body != null && "ok".equals(body.trim()))
    );
  }

  /**
   * Controls whether SigV4 request signature verification is enforced ({@code --auth on/off}).
   * Enabled by default.
   */
  public AwsEmulatorContainer withAuth(final boolean authEnabled) {
    this.authEnabled = authEnabled;
    return self();
  }

  @Override
  protected void configure() {
    withEnv("HOME", EMULATOR_HOME);
    withEnv("EMULATOR_BIND_ADDRESS", "0.0.0.0");

    if (getCommandParts().length == 0) {
      List<String> args = new ArrayList<>();
      args.add("-p");
      args.add(String.valueOf(PORT));
      if (!authEnabled) {
        args.add("-a");
        args.add("off");
      }
      withCommand(args.toArray(new String[0]));
    }
  }

  @Override
  protected void containerIsStarted(final InspectContainerResponse containerInfo) {
    final String stateDir = EMULATOR_HOME + "/.aws/emulator/" + PORT;
    this.caCertificatePem = readContainerFileBytes(stateDir + "/ca.pem");
    this.trustStorePkcs12 = readContainerFileBytes(stateDir + "/truststore.p12");

    if (authEnabled) {
      String credentialsIni = new String(
          readContainerFileBytes(stateDir + "/emulator_credentials"),
          StandardCharsets.UTF_8
      );
      parseCredentials(credentialsIni);
    } else {
      this.accessKey = DISABLED_AUTH_CREDENTIAL;
      this.secretKey = DISABLED_AUTH_CREDENTIAL;
    }
  }

  @Override
  protected void containerIsStopped(final InspectContainerResponse containerInfo) {
    this.accessKey = null;
    this.secretKey = null;
    this.caCertificatePem = null;
    this.trustStorePkcs12 = null;
  }

  /**
   * Returns the HTTPS endpoint for all emulated AWS services, resolving the container host
   * to an IP address (matching {@code LocalStackContainer#getEndpoint()}).
   */
  public URI getEndpoint() {
    try {
      String ipAddress = InetAddress.getByName(getHost()).getHostAddress();
      return URI.create("https://" + ipAddress + ":" + getMappedPort(PORT));
    } catch (UnknownHostException e) {
      throw new IllegalStateException("Cannot obtain endpoint URL", e);
    }
  }

  public String getAccessKey() {
    return accessKey;
  }

  public String getSecretKey() {
    return secretKey;
  }

  public String getRegion() {
    return DEFAULT_REGION;
  }

  public byte[] getCaCertificatePem() {
    return caCertificatePem == null ? null : caCertificatePem.clone();
  }

  public byte[] getTrustStorePkcs12() {
    return trustStorePkcs12 == null ? null : trustStorePkcs12.clone();
  }

  /**
   * Loads the container's generated passwordless {@code truststore.p12} into a {@link KeyStore}.
   */
  public KeyStore getTrustStore() {
    if (trustStorePkcs12 == null) {
      throw new IllegalStateException("Container must be started before accessing truststore.p12");
    }
    try {
      KeyStore keyStore = KeyStore.getInstance("PKCS12");
      keyStore.load(new ByteArrayInputStream(trustStorePkcs12), new char[0]);
      return keyStore;
    } catch (GeneralSecurityException | IOException e) {
      throw new IllegalStateException("Failed to load AWS Emulator truststore.p12", e);
    }
  }

  /**
   * Returns a {@link TrustManagerFactory} initialized with the container's generated
   * {@code truststore.p12}.
   */
  public TrustManagerFactory getTrustManagerFactory() {
    try {
      TrustManagerFactory factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
      factory.init(getTrustStore());
      return factory;
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException("Failed to initialize TrustManagerFactory for AWS Emulator", e);
    }
  }

  private byte[] readContainerFileBytes(final String containerPath) {
    return copyFileFromContainer(containerPath, inputStream -> {
      try {
        return inputStream.readAllBytes();
      } catch (IOException e) {
        throw new UncheckedIOException("Failed to read " + containerPath + " from container", e);
      }
    });
  }

  private void parseCredentials(final String credentialsIni) {
    String parsedAccessKey = null;
    String parsedSecretKey = null;
    for (String line : credentialsIni.split("\\R")) {
      int eqIndex = line.indexOf('=');
      if (eqIndex <= 0) {
        continue;
      }
      String key = line.substring(0, eqIndex).trim();
      String value = line.substring(eqIndex + 1).trim();
      if ("aws_access_key_id".equals(key)) {
        parsedAccessKey = value;
      } else if ("aws_secret_access_key".equals(key)) {
        parsedSecretKey = value;
      }
    }
    if (parsedAccessKey == null || parsedSecretKey == null) {
      throw new IllegalStateException("Could not parse emulator_credentials: " + credentialsIni);
    }
    this.accessKey = parsedAccessKey;
    this.secretKey = parsedSecretKey;
  }

  private static Future<String> createDefaultImage() {
    return new LazyFuture<>() {
      @Override
      protected String resolve() {
        String arch = resolveRpmArch();
        String rpmUrl = String.format(Locale.ROOT, RPM_URL_TEMPLATE, arch);
        return new ImageFromDockerfile("aws-emulator-" + arch, false)
            .withDockerfileFromBuilder(builder -> builder
                .from(DEFAULT_BASE_IMAGE)
                .add(rpmUrl, "/tmp/aws-emulator.rpm")
                .run("rpm -i /tmp/aws-emulator.rpm && rm /tmp/aws-emulator.rpm"
                    + " && mkdir -p " + EMULATOR_HOME + " && chown 1000 " + EMULATOR_HOME)
                .user("1000")
                .env("HOME", EMULATOR_HOME)
                .env("EMULATOR_BIND_ADDRESS", "0.0.0.0")
                .entryPoint("aws-emulator")
                .build())
            .get();
      }
    };
  }

  static String resolveRpmArch() {
    String dockerArch = null;
    try {
      dockerArch = DockerClientFactory.instance().getInfo().getArchitecture();
    } catch (RuntimeException ignored) {
      // Fall back to JVM architecture if Docker info is unavailable
    }
    String rawArch = (dockerArch != null && !dockerArch.isBlank())
        ? dockerArch
        : System.getProperty("os.arch", "x86_64");
    String normalized = rawArch.toLowerCase(Locale.ROOT).trim();
    if ("aarch64".equals(normalized) || "arm64".equals(normalized)) {
      return "aarch64";
    }
    if ("x86_64".equals(normalized) || "amd64".equals(normalized)) {
      return "x86_64";
    }
    throw new IllegalStateException("Unsupported architecture for AWS Emulator RPM: " + rawArch);
  }

}
