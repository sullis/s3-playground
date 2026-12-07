package io.github.sullis.s3.playground.testkit;

import java.io.File;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.assertj.core.util.Files;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import software.amazon.awssdk.core.ResponseBytes;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.core.sync.ResponseTransformer;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.Bucket;
import software.amazon.awssdk.services.s3.model.BucketLifecycleConfiguration;
import software.amazon.awssdk.services.s3.model.CompleteMultipartUploadRequest;
import software.amazon.awssdk.services.s3.model.CompleteMultipartUploadResponse;
import software.amazon.awssdk.services.s3.model.CompletedMultipartUpload;
import software.amazon.awssdk.services.s3.model.CompletedPart;
import software.amazon.awssdk.services.s3.model.CreateBucketRequest;
import software.amazon.awssdk.services.s3.model.CreateBucketResponse;
import software.amazon.awssdk.services.s3.model.CreateMultipartUploadRequest;
import software.amazon.awssdk.services.s3.model.CreateMultipartUploadResponse;
import software.amazon.awssdk.services.s3.model.DeleteBucketResponse;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;
import software.amazon.awssdk.services.s3.model.HeadBucketResponse;
import software.amazon.awssdk.services.s3.model.HeadObjectResponse;
import software.amazon.awssdk.services.s3.model.ListObjectsV2Request;
import software.amazon.awssdk.services.s3.model.ListObjectsV2Response;
import software.amazon.awssdk.services.s3.model.PutBucketLifecycleConfigurationRequest;
import software.amazon.awssdk.services.s3.model.PutBucketLifecycleConfigurationResponse;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.PutObjectResponse;
import software.amazon.awssdk.services.s3.model.S3Exception;
import software.amazon.awssdk.services.s3.model.S3Object;
import software.amazon.awssdk.services.s3.model.StorageClass;
import software.amazon.awssdk.services.s3.model.UploadPartRequest;
import software.amazon.awssdk.services.s3.model.UploadPartResponse;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;


public class S3SyncTestKit extends AbstractS3TestKit {
  private static final Logger logger = LoggerFactory.getLogger(S3SyncTestKit.class);

  private final S3Client s3Client;

  public S3SyncTestKit(S3Client s3Client, int bucketExpirationDays, boolean exerciseConditionalWrites) {
    super(bucketExpirationDays, exerciseConditionalWrites);
    this.s3Client = s3Client;
  }

  @Override
  protected String clientName() {
    return "S3Client";
  }

  @Override
  public void uploadMultiPartIntoBucket(String bucket, @Nullable StorageClass storageClass) throws Exception {

    final String key = "multipart-key-" + UUID.randomUUID();
    CreateMultipartUploadRequest.Builder createMultipartUploadBuilder = CreateMultipartUploadRequest.builder().bucket(bucket).key(key);
    if (storageClass != null) {
      createMultipartUploadBuilder.storageClass(storageClass);
    }
    CreateMultipartUploadRequest createMultipartUploadRequest = createMultipartUploadBuilder.build();
    CreateMultipartUploadResponse createMultipartUploadResponse =
        s3Client.createMultipartUpload(createMultipartUploadRequest);
    assertSuccess(createMultipartUploadResponse);

    final String uploadId = createMultipartUploadResponse.uploadId();

    List<CompletedPart> completedParts = new ArrayList<>();
    final String partText = "a".repeat(PART_SIZE);

    for (int part = 1; part <= NUM_PARTS; part++) {
      RequestBody requestBody = RequestBody.fromString(partText);
      UploadPartRequest uploadPartRequest =
          UploadPartRequest.builder().bucket(bucket).key(key).uploadId(uploadId).partNumber(part).build();
      UploadPartResponse uploadPartResponse = s3Client.uploadPart(uploadPartRequest, requestBody);
      assertSuccess(uploadPartResponse);
      logger.info("S3Client uploaded part {} of {}", part, NUM_PARTS);
      completedParts.add(CompletedPart.builder().partNumber(part).eTag(uploadPartResponse.eTag()).build());
    }

    CompletedMultipartUpload completedMultipartUpload =
        CompletedMultipartUpload.builder().parts(completedParts).build();

    CompleteMultipartUploadRequest completeMultipartUploadRequest =
        CompleteMultipartUploadRequest.builder().bucket(bucket).key(key).uploadId(uploadId)
            .multipartUpload(completedMultipartUpload).build();
    CompleteMultipartUploadResponse completeMultipartUploadResponse =
        s3Client.completeMultipartUpload(completeMultipartUploadRequest);
    assertSuccess(completeMultipartUploadResponse);
    assertThat(completeMultipartUploadResponse.location())
        .contains(bucket)
        .endsWith("/" + key);

    assertKeyExists(bucket, key);

    Path localPath = Path.of(Files.temporaryFolderPath() + "/" + UUID.randomUUID().toString());
    File localFile = localPath.toFile();
    localFile.deleteOnExit();

    GetObjectRequest getObjectRequest = GetObjectRequest.builder().bucket(bucket).key(key).build();
    GetObjectResponse getObjectResponse = s3Client.getObject(getObjectRequest, localFile.toPath());
    assertSuccess(getObjectResponse);
    assertThat(getObjectResponse.contentType()).isNotNull();

    assertThat(localFile).exists();
    assertThat(localFile).hasSize(EXPECTED_OBJECT_SIZE);

    ListObjectsV2Request listObjectsV2Request = ListObjectsV2Request.builder().bucket(bucket).build();
    ListObjectsV2Response listObjectsV2Response = s3Client.listObjectsV2(listObjectsV2Request);
    assertMultipartObjectListed(listObjectsV2Response, key);
  }

  @Override
  public void putObjectIntoBucket(final String bucket, @Nullable final StorageClass storageClass) throws Exception {
    final String key = "putObject-s3Client-key-" + UUID.randomUUID().toString();
    final String data = "Hello-" + UUID.randomUUID().toString();

    PutObjectRequest.Builder requestBuilder = PutObjectRequest.builder().bucket(bucket).key(key);
    if (storageClass != null) {
      requestBuilder.storageClass(storageClass);
    }
    PutObjectRequest request = requestBuilder.build();
    PutObjectResponse response = s3Client.putObject(request, RequestBody.fromString(data));
    assertSuccess(response);
    assertThat(response.eTag()).isNotNull();

    assertKeyExists(bucket, key);

    GetObjectRequest getObjectRequest = GetObjectRequest.builder().bucket(bucket).key(key).build();
    ResponseBytes<GetObjectResponse> responseBytes = s3Client.getObject(getObjectRequest, ResponseTransformer.toBytes());
    assertThat(responseBytes.asUtf8String()).isEqualTo(data);
  }


  @Override
  protected CreateBucketResponse createBucket(final String bucketName) {
    return s3Client.createBucket(CreateBucketRequest.builder().bucket(bucketName).build());
  }

  @Override
  protected PutBucketLifecycleConfigurationResponse putLifecycleConfiguration(
      final String bucketName, final BucketLifecycleConfiguration configuration) {
    return s3Client.putBucketLifecycleConfiguration(
        PutBucketLifecycleConfigurationRequest.builder()
            .bucket(bucketName)
            .lifecycleConfiguration(configuration)
            .build());
  }

  @Override
  public void deleteBucket(final String bucketName) throws Exception {
    logger.info("deleteBucket: {}", bucketName);
    for (S3Object s3Object : s3Client.listObjectsV2Paginator(request -> request.bucket(bucketName)).contents()) {
      s3Client.deleteObject(request -> request.bucket(bucketName).key(s3Object.key()));
    }
    DeleteBucketResponse response = s3Client.deleteBucket(request -> request.bucket(bucketName));
    assertSuccess(response);
  }

  @Override
  protected PutObjectResponse putString(final PutObjectRequest request, final String body) {
    return s3Client.putObject(request, RequestBody.fromString(body));
  }

  @Override
  protected S3Exception putStringExpectingFailure(final PutObjectRequest request, final String body) {
    final Throwable thrown = catchThrowable(() -> s3Client.putObject(request, RequestBody.fromString(body)));
    assertThat(thrown).isInstanceOf(S3Exception.class);
    return (S3Exception) thrown;
  }

  @Override
  protected ObjectContent getContent(final String bucket, final String key) {
    ResponseBytes<GetObjectResponse> response = s3Client.getObject(
        request -> request.bucket(bucket).key(key),
        ResponseTransformer.toBytes());
    return new ObjectContent(response.asUtf8String(), response.response().eTag());
  }

  @Override
  public void assertBucketExists(final String bucketName) {
    Bucket bucket = s3Client.listBuckets().buckets().stream().filter(b -> b.name().equals(bucketName)).findFirst().get();
    assertThat(bucket.creationDate()).isNotNull();
    assertThat(bucket.name()).isEqualTo(bucketName);

    HeadBucketResponse headBucketResponse = s3Client.headBucket(request -> request.bucket(bucketName));
    assertSuccess(headBucketResponse);
  }

  @Override
  public void assertKeyExists(final String bucketName, final String key) {
    HeadObjectResponse headBucketResponse = s3Client.headObject(request -> request.bucket(bucketName).key(key));
    assertSuccess(headBucketResponse);
    assertThat(headBucketResponse.eTag()).isNotNull();
    assertThat(headBucketResponse.contentLength()).isGreaterThan(0);
  }
}
