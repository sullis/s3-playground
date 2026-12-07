package io.github.sullis.s3.playground.testkit;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import software.amazon.awssdk.core.SdkResponse;
import software.amazon.awssdk.services.s3.model.BucketLifecycleConfiguration;
import software.amazon.awssdk.services.s3.model.CreateBucketResponse;
import software.amazon.awssdk.services.s3.model.ListObjectsV2Response;
import software.amazon.awssdk.services.s3.model.PutBucketLifecycleConfigurationResponse;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.PutObjectResponse;
import software.amazon.awssdk.services.s3.model.S3Exception;
import software.amazon.awssdk.services.s3.model.S3Object;
import software.amazon.awssdk.services.s3.model.StorageClass;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Logic shared by the sync and async test kits. Subclasses supply only the client-specific calls.
 */
public abstract class AbstractS3TestKit implements S3TestKit {
  protected static final int PART_SIZE = 5 * 1024 * 1024;
  protected static final int NUM_PARTS = 3;
  protected static final long EXPECTED_OBJECT_SIZE = (long) NUM_PARTS * PART_SIZE;

  private static final Logger logger = LoggerFactory.getLogger(AbstractS3TestKit.class);

  private final List<String> bucketsCreated = new ArrayList<>();
  private final int bucketExpirationDays;
  private final boolean exerciseConditionalWrites;

  /** Body and eTag of an object that was read back from S3. */
  protected record ObjectContent(String body, String eTag) { }

  protected AbstractS3TestKit(final int bucketExpirationDays, final boolean exerciseConditionalWrites) {
    this.bucketExpirationDays = bucketExpirationDays;
    this.exerciseConditionalWrites = exerciseConditionalWrites;
  }

  // ---- client-specific operations ----

  /** Name of the client under test, for logging. */
  protected abstract String clientName();

  protected abstract CreateBucketResponse createBucket(String bucketName) throws Exception;

  protected abstract PutBucketLifecycleConfigurationResponse putLifecycleConfiguration(
      String bucketName, BucketLifecycleConfiguration configuration) throws Exception;

  public abstract void assertBucketExists(String bucketName) throws Exception;

  public abstract void assertKeyExists(String bucketName, String key) throws Exception;

  protected abstract PutObjectResponse putString(PutObjectRequest request, String body) throws Exception;

  /** Performs a put that is expected to fail, and returns the {@link S3Exception} that caused the failure. */
  protected abstract S3Exception putStringExpectingFailure(PutObjectRequest request, String body) throws Exception;

  protected abstract ObjectContent getContent(String bucket, String key) throws Exception;

  /** Hook for steps that only apply to one kind of client. Runs after the multipart upload. */
  protected void validateClientSpecific(@Nullable StorageClass storageClass) throws Exception {
  }

  // ---- shared behavior ----

  @Override
  public void validate(@Nullable StorageClass storageClass) throws Exception {
    logger.info("validate {}: storageClass={}", clientName(), storageClass);
    final String bucket = createNewBucket();
    putObjectIntoBucket(bucket, storageClass);
    uploadMultiPartIntoBucket(bucket, storageClass);
    validateClientSpecific(storageClass);
    if (exerciseConditionalWrites) {
      exerciseConditionalWrite(bucket);
    }
  }

  @Override
  public String createNewBucket() throws Exception {
    final String bucketName = generateUniqueBucketName();

    CreateBucketResponse createBucketResponse = createBucket(bucketName);
    // track only after creation succeeds, so cleanup never tries to delete a bucket that does not exist
    bucketsCreated.add(bucketName);
    assertSuccess(createBucketResponse);

    BucketLifecycleConfiguration blConfig = createBucketExpiration(bucketExpirationDays);
    if (blConfig != null) {
      assertSuccess(putLifecycleConfiguration(bucketName, blConfig));
    }

    assertBucketExists(bucketName);

    return bucketName;
  }

  public void exerciseConditionalWrite(final String bucket) throws Exception {
    logger.info("exerciseConditionalWrite: {}", clientName());

    /* August 2024:

       https://aws.amazon.com/about-aws/whats-new/2024/08/amazon-s3-conditional-writes/

     */

    final String key = "test-key-" + UUID.randomUUID();
    for (int i = 0; i < 5; i++) {
      final String payload = "test-payload-" + i;
      PutObjectRequest request = PutObjectRequest.builder()
          .bucket(bucket)
          .key(key)
          .ifNoneMatch("*")
          .build();
      if (i == 0) {
        assertSuccess(putString(request, payload));
      } else {
        S3Exception exception = putStringExpectingFailure(request, payload);
        assertThat(exception.getMessage()).contains("Service: S3, Status Code: 412");
        assertPreconditionFailed(exception);
      }
    }

    assertThat(getContent(bucket, key).body()).isEqualTo("test-payload-0");

    S3Exception staleEtagException = putStringExpectingFailure(
        PutObjectRequest.builder().bucket(bucket).key(key).ifMatch(UUID.randomUUID().toString()).build(),
        "with-invalid-etag");
    assertPreconditionFailed(staleEtagException);

    ObjectContent content = getContent(bucket, key);
    assertThat(content.body()).isEqualTo("test-payload-0");

    assertSuccess(putString(
        PutObjectRequest.builder().bucket(bucket).key(key).ifMatch(content.eTag()).build(),
        "with-valid-etag"));

    assertThat(getContent(bucket, key).body()).isEqualTo("with-valid-etag");
  }

  @Override
  public void cleanup() throws Exception {
    deleteBuckets(bucketsCreated);
  }

  protected static void assertPreconditionFailed(final S3Exception exception) {
    assertThat(exception.statusCode()).isEqualTo(412);
    assertThat(exception.getMessage()).contains("At least one of the pre-conditions you specified did not hold");
  }

  protected static void assertSuccess(final SdkResponse sdkResponse) {
    assertThat(sdkResponse.sdkHttpResponse().isSuccessful()).isTrue();
  }

  /** Asserts that exactly one listed object has the given key and the expected multipart size. */
  protected static void assertMultipartObjectListed(final ListObjectsV2Response response, final String key) {
    assertSuccess(response);
    List<S3Object> s3Objects = response.contents()
        .stream()
        .filter(obj -> obj.key().equals(key))
        .toList();
    assertThat(s3Objects).hasSize(1);
    S3Object s3Object = s3Objects.get(0);
    assertThat(s3Object.key()).isEqualTo(key);
    assertThat(s3Object.eTag()).isNotNull();
    assertThat(s3Object.size()).isEqualTo(EXPECTED_OBJECT_SIZE);
  }
}
