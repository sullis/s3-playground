package io.github.sullis.s3.playground.testkit;

import java.io.File;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import org.apache.commons.io.IOUtils;
import org.assertj.core.util.Files;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import software.amazon.awssdk.core.ResponseBytes;
import software.amazon.awssdk.core.ResponseInputStream;
import software.amazon.awssdk.core.async.AsyncRequestBody;
import software.amazon.awssdk.core.async.AsyncResponseTransformer;
import software.amazon.awssdk.services.s3.S3AsyncClient;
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
import software.amazon.awssdk.transfer.s3.S3TransferManager;
import software.amazon.awssdk.transfer.s3.model.CompletedFileDownload;
import software.amazon.awssdk.transfer.s3.model.CompletedUpload;
import software.amazon.awssdk.transfer.s3.model.DownloadFileRequest;
import software.amazon.awssdk.transfer.s3.model.FileDownload;
import software.amazon.awssdk.transfer.s3.model.Upload;
import software.amazon.awssdk.transfer.s3.progress.LoggingTransferListener;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import org.jspecify.annotations.Nullable;


public class S3AsyncTestKit extends AbstractS3TestKit {
  private static final Logger logger = LoggerFactory.getLogger(S3AsyncTestKit.class);

  private final S3AsyncClient s3Client;

  public S3AsyncTestKit(final S3AsyncClient s3Client,
      final int bucketExpirationDays,
      final boolean exerciseConditionalWrites) {
    super(bucketExpirationDays, exerciseConditionalWrites);
    this.s3Client = s3Client;
  }

  @Override
  protected String clientName() {
    return "S3AsyncClient";
  }

  @Override
  protected void validateClientSpecific(@Nullable StorageClass storageClass) throws Exception {
    exerciseTransferManager(storageClass);
  }

  @Override
  public void uploadMultiPartIntoBucket(String bucket, @Nullable StorageClass storageClass) throws Exception {

    final String contentType = "plain/text";
    final String key = "multipart-key-" + UUID.randomUUID();
    CreateMultipartUploadRequest.Builder createMultipartUploadBuilder = CreateMultipartUploadRequest.builder().bucket(bucket).key(key).contentType(contentType);
    if (storageClass != null) {
      createMultipartUploadBuilder.storageClass(storageClass);
    }
    CreateMultipartUploadRequest createMultipartUploadRequest = createMultipartUploadBuilder.build();
    CreateMultipartUploadResponse createMultipartUploadResponse =
        s3Client.createMultipartUpload(createMultipartUploadRequest).get();
    assertSuccess(createMultipartUploadResponse);

    final String uploadId = createMultipartUploadResponse.uploadId();

    List<CompletedPart> completedParts = new ArrayList<>();
    final String partText = "a".repeat(PART_SIZE);

    for (int part = 1; part <= NUM_PARTS; part++) {
      AsyncRequestBody requestBody = AsyncRequestBody.fromString(partText);
      UploadPartRequest uploadPartRequest =
          UploadPartRequest.builder().bucket(bucket).key(key).uploadId(uploadId).partNumber(part).build();
      UploadPartResponse uploadPartResponse = s3Client.uploadPart(uploadPartRequest, requestBody).get();
      assertSuccess(uploadPartResponse);
      logger.info("S3AsyncClient uploaded part {} of {}", part, NUM_PARTS);
      completedParts.add(CompletedPart.builder().partNumber(part).eTag(uploadPartResponse.eTag()).build());
    }

    CompletedMultipartUpload completedMultipartUpload =
        CompletedMultipartUpload.builder().parts(completedParts).build();

    CompleteMultipartUploadRequest completeMultipartUploadRequest =
        CompleteMultipartUploadRequest.builder().bucket(bucket).key(key).uploadId(uploadId)
            .multipartUpload(completedMultipartUpload).build();
    CompleteMultipartUploadResponse completeMultipartUploadResponse =
        s3Client.completeMultipartUpload(completeMultipartUploadRequest).get();
    assertSuccess(completeMultipartUploadResponse);
    assertThat(completeMultipartUploadResponse.location())
        .contains(bucket)
        .endsWith("/" + key);

    assertKeyExists(bucket, key);

    Path localPath = Path.of(Files.temporaryFolderPath() + "/" + UUID.randomUUID().toString());
    File localFile = localPath.toFile();
    localFile.deleteOnExit();

    GetObjectRequest getObjectRequest = GetObjectRequest.builder().bucket(bucket).key(key).build();
    GetObjectResponse getObjectResponse = s3Client.getObject(getObjectRequest, localFile.toPath()).get();
    assertSuccess(getObjectResponse);
    assertThat(getObjectResponse.contentType()).startsWith("plain/text");
    assertThat(getObjectResponse.eTag()).isNotNull();

    assertThat(localFile).exists();
    assertThat(localFile).hasSize(EXPECTED_OBJECT_SIZE);

    InputStream inputStream = s3Client.getObject(getObjectRequest, AsyncResponseTransformer.toBlockingInputStream()).get();
    assertThat(inputStream).hasContent(IOUtils.toString(localFile.toURI(), StandardCharsets.UTF_8));
    inputStream.close();

    ListObjectsV2Request listObjectsV2Request = ListObjectsV2Request.builder().bucket(bucket).build();
    ListObjectsV2Response listObjectsV2Response = s3Client.listObjectsV2(listObjectsV2Request).get();
    assertMultipartObjectListed(listObjectsV2Response, key);
  }

  @Override
  public void putObjectIntoBucket(final String bucket, @Nullable final StorageClass storageClass) throws Exception {
    final String key = "putObject-key-" + UUID.randomUUID().toString();
    final String data = "Hello-" + UUID.randomUUID().toString();

    PutObjectRequest.Builder putObjectRequestBuilder = PutObjectRequest.builder().bucket(bucket).key(key);
    if (storageClass != null) {
      putObjectRequestBuilder.storageClass(storageClass);
    }
    PutObjectRequest request = putObjectRequestBuilder.build();
    PutObjectResponse response = s3Client.putObject(request, AsyncRequestBody.fromString(data)).get();
    assertSuccess(response);
    assertThat(response.eTag()).isNotNull();

    assertKeyExists(bucket, key);

    GetObjectRequest getObjectRequest = GetObjectRequest.builder().bucket(bucket).key(key).build();
    ResponseBytes<GetObjectResponse> responseBytes = s3Client.getObject(getObjectRequest, AsyncResponseTransformer.toBytes()).get();
    assertThat(responseBytes.asUtf8String()).isEqualTo(data);
  }

  @Override
  protected PutObjectResponse putString(final PutObjectRequest request, final String body) throws Exception {
    return s3Client.putObject(request, AsyncRequestBody.fromString(body)).get();
  }

  @Override
  protected S3Exception putStringExpectingFailure(final PutObjectRequest request, final String body) {
    final Throwable thrown = catchThrowable(() -> s3Client.putObject(request, AsyncRequestBody.fromString(body)).get());
    assertThat(thrown).isInstanceOf(ExecutionException.class).hasCauseInstanceOf(S3Exception.class);
    return (S3Exception) thrown.getCause();
  }

  @Override
  protected ObjectContent getContent(final String bucket, final String key) throws Exception {
    ResponseInputStream<GetObjectResponse> stream = s3Client.getObject(
        request -> request.bucket(bucket).key(key),
        AsyncResponseTransformer.toBlockingInputStream()).get();
    try (stream) {
      return new ObjectContent(new String(stream.readAllBytes(), StandardCharsets.UTF_8), stream.response().eTag());
    }
  }

  public void exerciseTransferManager(@Nullable StorageClass storageClass)
      throws Exception {
    if (logger.isInfoEnabled()) {
      logger.info("exerciseTransferManager: {}", s3Client.getClass().getSimpleName());
    }

    final String bucket = createNewBucket();
    final String uploadKey = "upload-key-" + UUID.randomUUID().toString();
    final String payload = "Hello world";

    final LoggingTransferListener listener = LoggingTransferListener.create();

    try (S3TransferManager transferManager = S3TransferManager.builder().s3Client(s3Client).build()) {

      PutObjectRequest.Builder putObjectRequestBuilder = PutObjectRequest.builder().bucket(bucket).key(uploadKey);
      if (storageClass != null) {
        putObjectRequestBuilder.storageClass(storageClass);
      }
      Upload upload = transferManager.upload(
          uploadReq -> uploadReq.requestBody(AsyncRequestBody.fromString(payload)).addTransferListener(listener)
              .putObjectRequest(putObjectRequestBuilder.build()));
      CompletedUpload completedUpload = upload.completionFuture().get();
      assertThat(completedUpload.response().eTag()).isNotNull();

      PutObjectResponse putObjectResponse = completedUpload.response();
      assertSuccess(putObjectResponse);
      assertThat(putObjectResponse.eTag()).isNotNull();

      assertKeyExists(bucket, uploadKey);

      File destinationFile = Files.newTemporaryFile();

      DownloadFileRequest downloadFileRequest =
          DownloadFileRequest.builder().addTransferListener(listener).destination(destinationFile)
              .getObjectRequest(GetObjectRequest.builder().bucket(bucket).key(uploadKey).build()).build();

      FileDownload fileDownload = transferManager.downloadFile(downloadFileRequest);
      CompletedFileDownload completedFileDownload = fileDownload.completionFuture().get();

      GetObjectResponse getObjectResponse = completedFileDownload.response();
      assertSuccess(getObjectResponse);
      assertThat(getObjectResponse.eTag()).isNotNull();
      assertThat(getObjectResponse.cacheControl()).isNull();
      assertThat(getObjectResponse.contentType()).startsWith("text/plain;");

      assertThat(destinationFile).isFile();
      assertThat(destinationFile).hasSize(11);

      assertThat(destinationFile).content()
          .isEqualTo(payload);
    }
  }

  @Override
  public void assertBucketExists(final String bucketName)
      throws ExecutionException, InterruptedException {
    Bucket bucket = s3Client.listBuckets().get().buckets().stream().filter(b -> b.name().equals(bucketName)).findFirst().get();
    assertThat(bucket.creationDate()).isNotNull();
    assertThat(bucket.name()).isEqualTo(bucketName);

    HeadBucketResponse headBucketResponse = s3Client.headBucket(request -> request.bucket(bucketName)).get();
    assertSuccess(headBucketResponse);
  }

  @Override
  public void assertKeyExists(final String bucketName, final String key) throws Exception {
    HeadObjectResponse headBucketResponse = s3Client.headObject(request -> request.bucket(bucketName).key(key)).get();
    assertSuccess(headBucketResponse);
    assertThat(headBucketResponse.eTag()).isNotNull();
    assertThat(headBucketResponse.contentLength()).isGreaterThan(0);
  }

  @Override
  protected CreateBucketResponse createBucket(final String bucketName) throws Exception {
    return s3Client.createBucket(CreateBucketRequest.builder().bucket(bucketName).build()).get();
  }

  @Override
  protected PutBucketLifecycleConfigurationResponse putLifecycleConfiguration(
      final String bucketName, final BucketLifecycleConfiguration configuration) throws Exception {
    return s3Client.putBucketLifecycleConfiguration(
        PutBucketLifecycleConfigurationRequest.builder()
            .bucket(bucketName)
            .lifecycleConfiguration(configuration)
            .build()).get();
  }

  @Override
  public void deleteBucket(final String bucketName)
      throws ExecutionException, InterruptedException {
    logger.info("deleteBucket: {}", bucketName);
    String continuationToken = null;
    do {
      final String token = continuationToken;
      ListObjectsV2Response listResponse =
          s3Client.listObjectsV2(request -> request.bucket(bucketName).continuationToken(token)).get();
      for (S3Object s3Object : listResponse.contents()) {
        s3Client.deleteObject(request -> request.bucket(bucketName).key(s3Object.key())).get();
      }
      continuationToken = listResponse.nextContinuationToken();
    } while (continuationToken != null);
    DeleteBucketResponse response = s3Client.deleteBucket(request -> request.bucket(bucketName)).get();
    assertSuccess(response);
  }
}
