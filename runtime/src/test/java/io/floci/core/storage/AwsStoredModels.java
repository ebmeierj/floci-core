package io.floci.core.storage;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/**
 * The floci-aws records in the storage format fixtures under {@code storage/{persistent,hybrid,wal}}: Secrets
 * Manager secrets, SQS messages, DynamoDB export descriptions and S3 object metadata.
 *
 * <p>Each is the Jackson shape of the floci-aws model of the same name, cut down to what reaches the file: the
 * same fields, accessors, constructors the fixtures use and Jackson annotations, without the service logic. A
 * public no-argument getter is a stored property, so every one floci-aws has is kept, such as
 * {@link Secret#isReplica()}.
 */
final class AwsStoredModels {

    private AwsStoredModels() {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class Secret {

        private String name;
        private String arn;
        private String description;
        private String kmsKeyId;
        private boolean rotationEnabled;
        private boolean rotationConfigured;
        private Instant createdDate;
        private Instant lastChangedDate;
        private Instant lastAccessedDate;
        private Instant deletedDate;
        private List<Tag> tags;
        private Map<String, SecretVersion> versions;
        private String currentVersionId;
        private String rotationLambdaArn;
        private RotationRules rotationRules;
        private Instant lastRotatedDate;
        private Instant nextRotationDate;
        private String targetAttachmentOwner;
        private String owningService;
        private String resourcePolicy;
        private List<ReplicaStatus> replicationStatus;
        private String primaryRegion;

        public record ReplicaStatus(
                @JsonProperty("Region") String region,
                @JsonProperty("KmsKeyId") String kmsKeyId,
                @JsonProperty("Status") String status,
                @JsonProperty("StatusMessage") String statusMessage,
                @JsonProperty("LastAccessedDate") Instant lastAccessedDate) {
        }

        public record RotationRules(
                @JsonProperty("AutomaticallyAfterDays") Integer automaticallyAfterDays,
                @JsonProperty("Duration") String duration,
                @JsonProperty("ScheduleExpression") String scheduleExpression) {
        }

        public record Tag(
                @JsonProperty("Key") String key,
                @JsonProperty("Value") String value) {
        }

        public Secret() {
        }

        public String getName() { return name; }
        public void setName(String name) { this.name = name; }

        public String getArn() { return arn; }
        public void setArn(String arn) { this.arn = arn; }

        public String getDescription() { return description; }
        public void setDescription(String description) { this.description = description; }

        public String getKmsKeyId() { return kmsKeyId; }
        public void setKmsKeyId(String kmsKeyId) { this.kmsKeyId = kmsKeyId; }

        public boolean isRotationEnabled() { return rotationEnabled; }
        public void setRotationEnabled(boolean rotationEnabled) {
            this.rotationEnabled = rotationEnabled;
            if (rotationEnabled) {
                this.rotationConfigured = true;
            }
        }

        public boolean isRotationConfigured() { return rotationConfigured; }
        public void setRotationConfigured(boolean rotationConfigured) { this.rotationConfigured = rotationConfigured; }

        public Instant getCreatedDate() { return createdDate; }
        public void setCreatedDate(Instant createdDate) { this.createdDate = createdDate; }

        public Instant getLastChangedDate() { return lastChangedDate; }
        public void setLastChangedDate(Instant lastChangedDate) { this.lastChangedDate = lastChangedDate; }

        public Instant getLastAccessedDate() { return lastAccessedDate; }
        public void setLastAccessedDate(Instant lastAccessedDate) { this.lastAccessedDate = lastAccessedDate; }

        public Instant getDeletedDate() { return deletedDate; }
        public void setDeletedDate(Instant deletedDate) { this.deletedDate = deletedDate; }

        public List<Tag> getTags() { return tags; }
        public void setTags(List<Tag> tags) { this.tags = tags; }

        public Map<String, SecretVersion> getVersions() { return versions; }
        public void setVersions(Map<String, SecretVersion> versions) {
            this.versions = versions == null || versions instanceof ConcurrentMap<String, SecretVersion>
                    ? versions
                    : new ConcurrentHashMap<>(versions);
        }

        public String getCurrentVersionId() { return currentVersionId; }
        public void setCurrentVersionId(String currentVersionId) { this.currentVersionId = currentVersionId; }

        public String getRotationLambdaArn() { return rotationLambdaArn; }
        public void setRotationLambdaArn(String rotationLambdaArn) { this.rotationLambdaArn = rotationLambdaArn; }

        public RotationRules getRotationRules() { return rotationRules; }
        public void setRotationRules(RotationRules rotationRules) { this.rotationRules = rotationRules; }

        public Instant getLastRotatedDate() { return lastRotatedDate; }
        public void setLastRotatedDate(Instant lastRotatedDate) { this.lastRotatedDate = lastRotatedDate; }

        public Instant getNextRotationDate() { return nextRotationDate; }
        public void setNextRotationDate(Instant nextRotationDate) { this.nextRotationDate = nextRotationDate; }

        public String getTargetAttachmentOwner() { return targetAttachmentOwner; }
        public void setTargetAttachmentOwner(String targetAttachmentOwner) {
            this.targetAttachmentOwner = targetAttachmentOwner;
        }

        public String getOwningService() { return owningService; }
        public void setOwningService(String owningService) { this.owningService = owningService; }

        public String getResourcePolicy() { return resourcePolicy; }
        public void setResourcePolicy(String resourcePolicy) { this.resourcePolicy = resourcePolicy; }

        public List<ReplicaStatus> getReplicationStatus() { return replicationStatus; }
        public void setReplicationStatus(List<ReplicaStatus> replicationStatus) {
            this.replicationStatus = replicationStatus;
        }

        public String getPrimaryRegion() { return primaryRegion; }
        public void setPrimaryRegion(String primaryRegion) { this.primaryRegion = primaryRegion; }

        /** Written to the file as {@code "replica"}, as floci-aws's model writes it. */
        public boolean isReplica() { return primaryRegion != null; }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class SecretVersion {

        private String versionId;
        private String secretString;
        private String secretBinary;
        private List<String> versionStages;
        private Instant createdDate;
        private Instant lastAccessedDate;

        public SecretVersion() {
        }

        public String getVersionId() { return versionId; }
        public void setVersionId(String versionId) { this.versionId = versionId; }

        public String getSecretString() { return secretString; }
        public void setSecretString(String secretString) { this.secretString = secretString; }

        public String getSecretBinary() { return secretBinary; }
        public void setSecretBinary(String secretBinary) { this.secretBinary = secretBinary; }

        public List<String> getVersionStages() { return versionStages; }
        public void setVersionStages(List<String> versionStages) { this.versionStages = versionStages; }

        public Instant getCreatedDate() { return createdDate; }
        public void setCreatedDate(Instant createdDate) { this.createdDate = createdDate; }

        public Instant getLastAccessedDate() { return lastAccessedDate; }
        public void setLastAccessedDate(Instant lastAccessedDate) { this.lastAccessedDate = lastAccessedDate; }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class Message {

        private String messageId;
        private String body;
        private Map<String, MessageAttributeValue> messageAttributes;
        private Instant sentTimestamp;
        private Instant firstReceiveTimestamp;
        private int receiveCount;
        private String md5OfBody;
        private String md5OfMessageAttributes;
        private String messageGroupId;
        private String messageDeduplicationId;
        private long sequenceNumber;
        private String originalSourceQueueUrl;
        private String awsTraceHeader;
        private String senderId;
        private Instant retentionStartTimestamp;
        private String receiptHandle;
        private Instant visibleAt;

        public Message() {
            this.messageAttributes = new HashMap<>();
        }

        public String getMessageId() { return messageId; }
        public void setMessageId(String messageId) { this.messageId = messageId; }

        public String getBody() { return body; }
        public void setBody(String body) { this.body = body; }

        public Map<String, MessageAttributeValue> getMessageAttributes() { return messageAttributes; }
        public void setMessageAttributes(Map<String, MessageAttributeValue> messageAttributes) {
            this.messageAttributes = messageAttributes;
        }

        public Instant getSentTimestamp() { return sentTimestamp; }
        public void setSentTimestamp(Instant sentTimestamp) { this.sentTimestamp = sentTimestamp; }

        public Instant getFirstReceiveTimestamp() { return firstReceiveTimestamp; }
        public void setFirstReceiveTimestamp(Instant firstReceiveTimestamp) {
            this.firstReceiveTimestamp = firstReceiveTimestamp;
        }

        public int getReceiveCount() { return receiveCount; }
        public void setReceiveCount(int receiveCount) { this.receiveCount = receiveCount; }

        public String getMd5OfBody() { return md5OfBody; }
        public void setMd5OfBody(String md5OfBody) { this.md5OfBody = md5OfBody; }

        public String getMd5OfMessageAttributes() { return md5OfMessageAttributes; }
        public void setMd5OfMessageAttributes(String md5OfMessageAttributes) {
            this.md5OfMessageAttributes = md5OfMessageAttributes;
        }

        public String getReceiptHandle() { return receiptHandle; }
        public void setReceiptHandle(String receiptHandle) { this.receiptHandle = receiptHandle; }

        public Instant getVisibleAt() { return visibleAt; }
        public void setVisibleAt(Instant visibleAt) { this.visibleAt = visibleAt; }

        public String getMessageGroupId() { return messageGroupId; }
        public void setMessageGroupId(String messageGroupId) { this.messageGroupId = messageGroupId; }

        public String getMessageDeduplicationId() { return messageDeduplicationId; }
        public void setMessageDeduplicationId(String messageDeduplicationId) {
            this.messageDeduplicationId = messageDeduplicationId;
        }

        public long getSequenceNumber() { return sequenceNumber; }
        public void setSequenceNumber(long sequenceNumber) { this.sequenceNumber = sequenceNumber; }

        public String getOriginalSourceQueueUrl() { return originalSourceQueueUrl; }
        public void setOriginalSourceQueueUrl(String originalSourceQueueUrl) {
            this.originalSourceQueueUrl = originalSourceQueueUrl;
        }

        public String getAwsTraceHeader() { return awsTraceHeader; }
        public void setAwsTraceHeader(String awsTraceHeader) { this.awsTraceHeader = awsTraceHeader; }

        public String getSenderId() { return senderId; }
        public void setSenderId(String senderId) { this.senderId = senderId; }

        public Instant getRetentionStartTimestamp() { return retentionStartTimestamp; }
        public void setRetentionStartTimestamp(Instant retentionStartTimestamp) {
            this.retentionStartTimestamp = retentionStartTimestamp;
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class MessageAttributeValue {

        private String stringValue;
        private byte[] binaryValue;
        private String dataType;

        public MessageAttributeValue() {}

        public MessageAttributeValue(String stringValue, String dataType) {
            this.stringValue = stringValue;
            this.dataType = dataType;
        }

        public MessageAttributeValue(byte[] binaryValue, String dataType) {
            this.binaryValue = binaryValue;
            this.dataType = dataType;
        }

        public String getStringValue() { return stringValue; }
        public void setStringValue(String stringValue) { this.stringValue = stringValue; }

        public byte[] getBinaryValue() { return binaryValue; }
        public void setBinaryValue(byte[] binaryValue) { this.binaryValue = binaryValue; }

        public String getDataType() { return dataType; }
        public void setDataType(String dataType) { this.dataType = dataType; }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class ExportDescription {

        @JsonProperty("ExportArn")
        private String exportArn;

        @JsonProperty("ExportStatus")
        private String exportStatus;

        @JsonProperty("TableArn")
        private String tableArn;

        @JsonProperty("TableId")
        private String tableId;

        @JsonProperty("S3Bucket")
        private String s3Bucket;

        @JsonProperty("S3Prefix")
        private String s3Prefix;

        @JsonProperty("ExportFormat")
        private String exportFormat;

        @JsonProperty("ExportType")
        private String exportType;

        @JsonProperty("ExportTime")
        private BigDecimal exportTime;

        @JsonProperty("IncrementalExportSpecification")
        private IncrementalExportSpecification incrementalExportSpecification;

        @JsonProperty("StartTime")
        private BigDecimal startTime;

        @JsonProperty("EndTime")
        private BigDecimal endTime;

        @JsonProperty("ItemCount")
        private Long itemCount;

        @JsonProperty("BilledSizeBytes")
        private Long billedSizeBytes;

        @JsonProperty("ExportManifest")
        private String exportManifest;

        @JsonProperty("ClientToken")
        private String clientToken;

        @JsonProperty("S3SseAlgorithm")
        private String s3SseAlgorithm;

        @JsonProperty("S3SseKmsKeyId")
        private String s3SseKmsKeyId;

        @JsonProperty("S3BucketOwner")
        private String s3BucketOwner;

        @JsonProperty("FailureCode")
        private String failureCode;

        @JsonProperty("FailureMessage")
        private String failureMessage;

        @JsonProperty("DestinationType")
        private String destinationType = "S3";

        public String getExportArn() { return exportArn; }
        public void setExportArn(String exportArn) { this.exportArn = exportArn; }

        public String getExportStatus() { return exportStatus; }
        public void setExportStatus(String exportStatus) { this.exportStatus = exportStatus; }

        public String getTableArn() { return tableArn; }
        public void setTableArn(String tableArn) { this.tableArn = tableArn; }

        public String getTableId() { return tableId; }
        public void setTableId(String tableId) { this.tableId = tableId; }

        public String getS3Bucket() { return s3Bucket; }
        public void setS3Bucket(String s3Bucket) { this.s3Bucket = s3Bucket; }

        public String getS3Prefix() { return s3Prefix; }
        public void setS3Prefix(String s3Prefix) { this.s3Prefix = s3Prefix; }

        public String getExportFormat() { return exportFormat; }
        public void setExportFormat(String exportFormat) { this.exportFormat = exportFormat; }

        public String getExportType() { return exportType; }
        public void setExportType(String exportType) { this.exportType = exportType; }

        public BigDecimal getExportTime() { return exportTime; }
        public void setExportTime(BigDecimal exportTime) { this.exportTime = exportTime; }

        public IncrementalExportSpecification getIncrementalExportSpecification() {
            return incrementalExportSpecification;
        }
        public void setIncrementalExportSpecification(IncrementalExportSpecification incrementalExportSpecification) {
            this.incrementalExportSpecification = incrementalExportSpecification;
        }

        public BigDecimal getStartTime() { return startTime; }
        public void setStartTime(BigDecimal startTime) { this.startTime = startTime; }

        public BigDecimal getEndTime() { return endTime; }
        public void setEndTime(BigDecimal endTime) { this.endTime = endTime; }

        public Long getItemCount() { return itemCount; }
        public void setItemCount(Long itemCount) { this.itemCount = itemCount; }

        public Long getBilledSizeBytes() { return billedSizeBytes; }
        public void setBilledSizeBytes(Long billedSizeBytes) { this.billedSizeBytes = billedSizeBytes; }

        public String getExportManifest() { return exportManifest; }
        public void setExportManifest(String exportManifest) { this.exportManifest = exportManifest; }

        public String getClientToken() { return clientToken; }
        public void setClientToken(String clientToken) { this.clientToken = clientToken; }

        public String getS3SseAlgorithm() { return s3SseAlgorithm; }
        public void setS3SseAlgorithm(String s3SseAlgorithm) { this.s3SseAlgorithm = s3SseAlgorithm; }

        public String getS3SseKmsKeyId() { return s3SseKmsKeyId; }
        public void setS3SseKmsKeyId(String s3SseKmsKeyId) { this.s3SseKmsKeyId = s3SseKmsKeyId; }

        public String getS3BucketOwner() { return s3BucketOwner; }
        public void setS3BucketOwner(String s3BucketOwner) { this.s3BucketOwner = s3BucketOwner; }

        public String getFailureCode() { return failureCode; }
        public void setFailureCode(String failureCode) { this.failureCode = failureCode; }

        public String getFailureMessage() { return failureMessage; }
        public void setFailureMessage(String failureMessage) { this.failureMessage = failureMessage; }

        public String getDestinationType() { return destinationType; }
        public void setDestinationType(String destinationType) { this.destinationType = destinationType; }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class IncrementalExportSpecification {

        @JsonProperty("ExportFromTime")
        private BigDecimal exportFromTime;

        @JsonProperty("ExportToTime")
        private BigDecimal exportToTime;

        @JsonProperty("ExportViewType")
        private String exportViewType;

        public IncrementalExportSpecification() {}

        public BigDecimal getExportFromTime() { return exportFromTime; }
        public void setExportFromTime(BigDecimal exportFromTime) { this.exportFromTime = exportFromTime; }

        public BigDecimal getExportToTime() { return exportToTime; }
        public void setExportToTime(BigDecimal exportToTime) { this.exportToTime = exportToTime; }

        public String getExportViewType() { return exportViewType; }
        public void setExportViewType(String exportViewType) { this.exportViewType = exportViewType; }
    }

    /** The two ways S3 derives an object checksum from a multipart upload. */
    public enum ChecksumType {
        COMPOSITE,
        FULL_OBJECT
    }

    public static class S3Checksum {

        private String checksumCRC32;
        private String checksumCRC32C;
        private String checksumCRC64NVME;
        private String checksumSHA1;
        private String checksumSHA256;
        private ChecksumType checksumType;

        public String getChecksumCRC32() { return checksumCRC32; }
        public void setChecksumCRC32(String checksumCRC32) { this.checksumCRC32 = checksumCRC32; }

        public String getChecksumCRC32C() { return checksumCRC32C; }
        public void setChecksumCRC32C(String checksumCRC32C) { this.checksumCRC32C = checksumCRC32C; }

        public String getChecksumCRC64NVME() { return checksumCRC64NVME; }
        public void setChecksumCRC64NVME(String checksumCRC64NVME) { this.checksumCRC64NVME = checksumCRC64NVME; }

        public String getChecksumSHA1() { return checksumSHA1; }
        public void setChecksumSHA1(String checksumSHA1) { this.checksumSHA1 = checksumSHA1; }

        public String getChecksumSHA256() { return checksumSHA256; }
        public void setChecksumSHA256(String checksumSHA256) { this.checksumSHA256 = checksumSHA256; }

        public ChecksumType getChecksumType() { return checksumType; }
        public void setChecksumType(ChecksumType checksumType) { this.checksumType = checksumType; }
    }

    public static class Part {

        private int partNumber;
        private String eTag;
        private long size;
        private S3Checksum checksum;
        private Instant lastModified;
        @JsonIgnore
        private String storageId;

        public Part() {
            this.checksum = new S3Checksum();
        }

        public Part(int partNumber, String eTag, long size) {
            this.partNumber = partNumber;
            this.eTag = eTag;
            this.size = size;
            this.checksum = new S3Checksum();
            this.lastModified = Instant.now().truncatedTo(ChronoUnit.SECONDS);
        }

        public int getPartNumber() { return partNumber; }
        public void setPartNumber(int partNumber) { this.partNumber = partNumber; }

        /** Written as {@code "etag"}: Jackson 2's name for {@code getETag()}. */
        public String getETag() { return eTag; }
        public void setETag(String eTag) { this.eTag = eTag; }

        public long getSize() { return size; }
        public void setSize(long size) { this.size = size; }

        public S3Checksum getChecksum() { return checksum; }
        public void setChecksum(S3Checksum checksum) { this.checksum = checksum; }

        public Instant getLastModified() { return lastModified; }
        public void setLastModified(Instant lastModified) { this.lastModified = lastModified; }

        public String getStorageId() { return storageId; }
        public void setStorageId(String storageId) { this.storageId = storageId; }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class S3Object {

        private String bucketName;
        private String key;
        @JsonIgnore
        private byte[] data;
        private Map<String, String> metadata;
        private String contentType;
        private String contentEncoding;
        private String contentDisposition;
        private String cacheControl;
        private String serverSideEncryption;
        private String sseKmsKeyId;
        private String sseCustomerAlgorithm;
        private String sseCustomerKeyMd5;
        private long size;
        private Instant lastModified;
        private String eTag;
        private String storageClass;
        private Instant restoreCompletionAt;
        private Instant restoreExpiryAt;
        private S3Checksum checksum;
        private List<Part> parts;
        private String versionId;
        private boolean deleteMarker;
        private boolean isLatest = true;
        private Map<String, String> tags;
        private String objectLockMode;
        private Instant retainUntilDate;
        private String legalHoldStatus;
        private String acl;
        private String ownerAccountId;
        @JsonIgnore
        private String dataGeneration;
        private String eventSequencer;

        public S3Object() {
            this.metadata = new HashMap<>();
            this.storageClass = "STANDARD";
            this.checksum = new S3Checksum();
            this.parts = new ArrayList<>();
            this.tags = new HashMap<>();
        }

        /** An object whose {@code size}-byte body is stored on disk rather than held in memory. */
        public S3Object(String bucketName, String key, long size, String contentType, String eTag) {
            this.bucketName = bucketName;
            this.key = key;
            this.contentType = contentType != null ? contentType : "application/octet-stream";
            this.size = size;
            this.lastModified = Instant.now().truncatedTo(ChronoUnit.MILLIS);
            this.eTag = eTag;
            this.metadata = new HashMap<>();
            this.storageClass = "STANDARD";
            this.checksum = new S3Checksum();
            this.checksum.setChecksumType(ChecksumType.FULL_OBJECT);
            this.parts = new ArrayList<>();
            this.tags = new HashMap<>();
        }

        public String getBucketName() { return bucketName; }
        public void setBucketName(String bucketName) { this.bucketName = bucketName; }

        public String getKey() { return key; }
        public void setKey(String key) { this.key = key; }

        public byte[] getData() { return data; }
        public void setData(byte[] data) { this.data = data; }

        public Map<String, String> getMetadata() { return metadata; }
        public void setMetadata(Map<String, String> metadata) { this.metadata = metadata; }

        public String getContentType() { return contentType; }
        public void setContentType(String contentType) { this.contentType = contentType; }

        public String getContentEncoding() { return contentEncoding; }
        public void setContentEncoding(String contentEncoding) { this.contentEncoding = contentEncoding; }

        public String getContentDisposition() { return contentDisposition; }
        public void setContentDisposition(String contentDisposition) { this.contentDisposition = contentDisposition; }

        public String getCacheControl() { return cacheControl; }
        public void setCacheControl(String cacheControl) { this.cacheControl = cacheControl; }

        public String getServerSideEncryption() { return serverSideEncryption; }
        public void setServerSideEncryption(String serverSideEncryption) {
            this.serverSideEncryption = serverSideEncryption;
        }

        public String getSseKmsKeyId() { return sseKmsKeyId; }
        public void setSseKmsKeyId(String sseKmsKeyId) { this.sseKmsKeyId = sseKmsKeyId; }

        public String getSseCustomerAlgorithm() { return sseCustomerAlgorithm; }
        public void setSseCustomerAlgorithm(String sseCustomerAlgorithm) {
            this.sseCustomerAlgorithm = sseCustomerAlgorithm;
        }

        public String getSseCustomerKeyMd5() { return sseCustomerKeyMd5; }
        public void setSseCustomerKeyMd5(String sseCustomerKeyMd5) { this.sseCustomerKeyMd5 = sseCustomerKeyMd5; }

        public long getSize() { return size; }
        public void setSize(long size) { this.size = size; }

        public Instant getLastModified() { return lastModified; }
        public void setLastModified(Instant lastModified) { this.lastModified = lastModified; }

        /** Written as {@code "etag"}: Jackson 2's name for {@code getETag()}. */
        public String getETag() { return eTag; }
        public void setETag(String eTag) { this.eTag = eTag; }

        public String getStorageClass() { return storageClass; }
        public void setStorageClass(String storageClass) { this.storageClass = storageClass; }

        public Instant getRestoreCompletionAt() { return restoreCompletionAt; }
        public void setRestoreCompletionAt(Instant restoreCompletionAt) {
            this.restoreCompletionAt = restoreCompletionAt;
        }

        public Instant getRestoreExpiryAt() { return restoreExpiryAt; }
        public void setRestoreExpiryAt(Instant restoreExpiryAt) { this.restoreExpiryAt = restoreExpiryAt; }

        public S3Checksum getChecksum() { return checksum; }
        public void setChecksum(S3Checksum checksum) { this.checksum = checksum; }

        public List<Part> getParts() { return parts; }
        public void setParts(List<Part> parts) { this.parts = parts; }

        public String getVersionId() { return versionId; }
        public void setVersionId(String versionId) { this.versionId = versionId; }

        public boolean isDeleteMarker() { return deleteMarker; }
        public void setDeleteMarker(boolean deleteMarker) { this.deleteMarker = deleteMarker; }

        public Map<String, String> getTags() { return tags; }
        public void setTags(Map<String, String> tags) { this.tags = tags; }

        public boolean isLatest() { return isLatest; }
        public void setLatest(boolean latest) { this.isLatest = latest; }

        public String getObjectLockMode() { return objectLockMode; }
        public void setObjectLockMode(String objectLockMode) { this.objectLockMode = objectLockMode; }

        public Instant getRetainUntilDate() { return retainUntilDate; }
        public void setRetainUntilDate(Instant retainUntilDate) { this.retainUntilDate = retainUntilDate; }

        public String getLegalHoldStatus() { return legalHoldStatus; }
        public void setLegalHoldStatus(String legalHoldStatus) { this.legalHoldStatus = legalHoldStatus; }

        public String getAcl() { return acl; }
        public void setAcl(String acl) { this.acl = acl; }

        public String getOwnerAccountId() { return ownerAccountId; }
        public void setOwnerAccountId(String ownerAccountId) { this.ownerAccountId = ownerAccountId; }

        public String getDataGeneration() { return dataGeneration; }
        public void setDataGeneration(String dataGeneration) { this.dataGeneration = dataGeneration; }

        public String getEventSequencer() { return eventSequencer; }
        public void setEventSequencer(String eventSequencer) { this.eventSequencer = eventSequencer; }
    }
}
