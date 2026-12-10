package io.mosip.proxy.abis.service.impl;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertFalse;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.*;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;

import io.mosip.proxy.abis.dto.IdentityRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.multipart.MultipartFile;

import io.mosip.proxy.abis.constant.FailureReasonsConstants;
import io.mosip.proxy.abis.dao.ProxyAbisBioDataRepository;
import io.mosip.proxy.abis.dao.ProxyAbisInsertRepository;
import io.mosip.proxy.abis.dto.Expectation;
import io.mosip.proxy.abis.dto.IdentifyDelayResponse;
import io.mosip.proxy.abis.dto.IdentityResponse;
import io.mosip.proxy.abis.dto.InsertRequestMO;
import io.mosip.proxy.abis.entity.BiometricData;
import io.mosip.proxy.abis.entity.InsertEntity;
import io.mosip.proxy.abis.exception.RequestException;
import io.mosip.proxy.abis.service.ExpectationCache;
import io.mosip.proxy.abis.service.ProxyAbisConfigService;
import io.mosip.proxy.abis.utility.CryptoCoreUtil;
import io.mosip.kernel.biometrics.entities.BIR;
import io.mosip.kernel.biometrics.entities.BDBInfo;
import io.mosip.kernel.biometrics.constant.BiometricType;
import org.apache.commons.io.FileUtils;

@ExtendWith(MockitoExtension.class)
class ProxyAbisInsertServiceImplTest {

    @Mock
    private ProxyAbisInsertRepository proxyabis;

    @Mock
    private ProxyAbisBioDataRepository proxyAbisBioDataRepository;

    @Mock
    private ProxyAbisConfigService proxyAbisConfigService;

    @Mock
    private RestTemplate restTemplate;

    @Mock
    private CryptoCoreUtil cryptoUtil;

    @Mock
    private Environment env;

    @Mock
    private ExpectationCache expectationCache;

    @InjectMocks
    private ProxyAbisInsertServiceImpl proxyAbisInsertService;

    private InsertRequestMO insertRequest;
    private InsertEntity insertEntity;
    private IdentityRequest identityRequest;
    private List<BiometricData> biometricDataList;
    private ResponseEntity<String> cbeffResponse;
    private String cbeffData;

    /**
     * Setup method executed before each test.
     * Initializes all the mock objects and test data required for the tests.
     */
    @BeforeEach
    void setUp() {
        insertRequest = new InsertRequestMO();
        insertRequest.setId("test-id");
        insertRequest.setVersion("1.0");
        insertRequest.setRequestId("test-request-id");
        OffsetDateTime.parse("2023-01-01T12:00:00.000Z").toLocalDateTime();
        insertRequest.setReferenceId("test-reference-id");
        insertRequest.setReferenceURL("http://test-url.com/cbeff");

        insertEntity = new InsertEntity(
                insertRequest.getId(),
                insertRequest.getVersion(),
                insertRequest.getRequestId(),
                insertRequest.getRequesttime(),
                insertRequest.getReferenceId()
        );

        identityRequest = new IdentityRequest();
        identityRequest.setId("test-id");
        identityRequest.setVersion("1.0");
        identityRequest.setRequestId("test-request-id");
        identityRequest.setRequesttime(OffsetDateTime.parse("2023-01-01T12:00:00.000Z").toLocalDateTime());
        identityRequest.setReferenceId("test-reference-id");

        biometricDataList = new ArrayList<>();
        BiometricData biometricData = new BiometricData();
        biometricData.setId(123L);
        biometricData.setSubtype("[LEFT]");
        biometricData.setBioData("hash-value");
        biometricData.setInsertEntity(insertEntity);
        biometricDataList.add(biometricData);

        insertEntity = new InsertEntity();
        insertEntity.setId("test-id");
        insertEntity.setReferenceId("test-reference-id");

        cbeffData = "<?xml version=\"1.0\" encoding=\"UTF-8\"?><BIR>...</BIR>";
        cbeffResponse = ResponseEntity.ok(cbeffData);

        ReflectionTestUtils.setField(proxyAbisInsertService, "restTemplate", restTemplate);
    }

    /**
     * Tests the insertion of biometric data when reference ID already exists.
     * Verifies that the method throws RequestException with the correct failure reason.
     */
    @Test
    void insertData_throwsRequestException_whenReferenceIdAlreadyExists() {
        when(proxyabis.findById(insertRequest.getReferenceId())).thenReturn(Optional.of(insertEntity));
        RequestException exception = assertThrows(RequestException.class, () -> {
            proxyAbisInsertService.insertData(insertRequest);
        });

        assertEquals(FailureReasonsConstants.REFERENCEID_ALREADY_EXISTS, exception.getReasonConstant());
    }

    /**
     * Tests the deletion of biometric data with valid input.
     * Verifies that the delete method is called with the correct reference ID.
     */
    @Test
    void testDeleteData_Success() {
        String referenceId = "test-reference-id";
        doNothing().when(proxyabis).deleteById(referenceId);
        proxyAbisInsertService.deleteData(referenceId);
        verify(proxyabis).deleteById(referenceId);
    }

    /**
     * Tests the deletion of biometric data when an exception occurs.
     * Verifies that the method throws RequestException when the deletion fails.
     */
    @Test
    void deleteData_validReferenceId_success() {
        String referenceId = "test-reference-id";
        doThrow(new RuntimeException("Database error")).when(proxyabis).deleteById(referenceId);

        assertThrows(RequestException.class, () -> {
            proxyAbisInsertService.deleteData(referenceId);
        });
    }

    /**
     * Tests the duplication check with no gallery reference IDs.
     * Verifies that the method correctly searches for duplicates in the entire database.
     */
    @Test
    void findDuplication_noGallery_returnsValidIdentityResponse() {
        when(proxyAbisBioDataRepository.fetchBioDataByRefId(anyString())).thenReturn(new ArrayList<>());
        when(proxyAbisConfigService.getDuplicate()).thenReturn(true);
        when(proxyAbisBioDataRepository.fetchDuplicatesForReferenceId(anyString())).thenReturn(biometricDataList);

        IdentifyDelayResponse response = proxyAbisInsertService.findDuplication(identityRequest);

        assertNotNull(response);
        assertEquals(0, response.getDelayResponse());
        assertNotNull(response.getIdentityResponse());
        assertEquals("1", response.getIdentityResponse().getReturnValue());
        assertEquals("1", response.getIdentityResponse().getCandidateList().getCount());
    }

    /**
     * Tests the duplication check with gallery reference IDs.
     * Verifies that the method correctly searches for duplicates only within the gallery.
     */
    @Test
    void findDuplication_withGallery_returnsValidIdentityResponse() {
        IdentityRequest.Gallery gallery = new IdentityRequest.Gallery();
        List<IdentityRequest.ReferenceIds> referenceIds = new ArrayList<>();
        IdentityRequest.ReferenceIds refId = new IdentityRequest.ReferenceIds();
        refId.setReferenceId("gallery-ref-id");
        referenceIds.add(refId);
        gallery.setReferenceIds(referenceIds);
        identityRequest.setGallery(gallery);

        List<String> galleryReferenceIds = new ArrayList<>();
        galleryReferenceIds.add("gallery-ref-id");

        when(proxyabis.fetchCountForReferenceIdPresentInGallery(anyList())).thenReturn(1);
        when(proxyAbisBioDataRepository.fetchBioDataByRefId(anyString())).thenReturn(new ArrayList<>());
        when(proxyAbisConfigService.getDuplicate()).thenReturn(true);
        when(proxyAbisBioDataRepository.fetchDuplicatesForReferenceIdBasedOnGalleryIds(anyString(), anyList()))
                .thenReturn(biometricDataList);

        IdentifyDelayResponse response = proxyAbisInsertService.findDuplication(identityRequest);
        assertNotNull(response);
        assertEquals(0, response.getDelayResponse());
        assertNotNull(response.getIdentityResponse());
        assertEquals("1", response.getIdentityResponse().getReturnValue());
        assertEquals("1", response.getIdentityResponse().getCandidateList().getCount());
    }

    /**
     * Tests the duplication check with expectation cache hit.
     * Verifies that the method correctly processes expectations and returns appropriate response.
     */
    @Test
    void findDuplication_withExpectation_returnsDelayedResponse() {
        List<String> bioValues = new ArrayList<>();
        bioValues.add("hash-value");

        Expectation expectation = new Expectation();
        expectation.setId("test-expectation");
        expectation.setActionToInterfere("Identify");
        expectation.setDelayInExecution("5000");
        expectation.setForcedResponse("Duplicate");

        Expectation.Gallery expGallery = new Expectation.Gallery();
        List<Expectation.ReferenceIds> expRefIds = new ArrayList<>();
        Expectation.ReferenceIds expRefId = new Expectation.ReferenceIds();
        expRefId.setReferenceId("exp-ref-id");
        expRefIds.add(expRefId);
        expGallery.setReferenceIds(expRefIds);
        expectation.setGallery(expGallery);

        when(proxyAbisBioDataRepository.fetchBioDataByRefId(anyString())).thenReturn(bioValues);
        when(expectationCache.get(anyString())).thenReturn(expectation);
        when(proxyAbisBioDataRepository.fetchReferenceId(anyString())).thenReturn(List.of("exp-ref-id"));

        IdentifyDelayResponse response = proxyAbisInsertService.findDuplication(identityRequest);

        assertNotNull(response);
        assertEquals(5000, response.getDelayResponse());
        assertNotNull(response.getIdentityResponse());
        assertEquals("1", response.getIdentityResponse().getReturnValue());
    }

    /**
     * A deleteAfterUse expectation pauses the first match, then the existing cache
     * delete removes it so the next packet with the same biometric hash continues.
     */
    @Test
    void findDuplication_deleteAfterUse_secondPacketIsNotDelayed() {
        ExpectationCacheImpl realCache = new ExpectationCacheImpl();
        realCache.insert(deleteAfterUseExpectation("hash-finger"));
        realCache.insert(deleteAfterUseExpectation("hash-iris"));
        when(expectationCache.get(anyString())).thenAnswer(invocation -> realCache.get(invocation.getArgument(0)));
        when(expectationCache.delete(anyString())).thenAnswer(invocation -> realCache.delete(invocation.getArgument(0)));
        when(proxyAbisBioDataRepository.fetchBioDataByRefId(anyString()))
                .thenReturn(List.of("hash-finger", "hash-iris"));
        when(proxyAbisConfigService.isForceDuplicate()).thenReturn(false);
        when(proxyAbisConfigService.getDuplicate()).thenReturn(false);

        IdentifyDelayResponse first = proxyAbisInsertService.findDuplication(identityRequest);
        assertEquals(30, first.getDelayResponse());

        identityRequest.setReferenceId("second-reference-id");
        IdentifyDelayResponse second = proxyAbisInsertService.findDuplication(identityRequest);
        assertEquals(0, second.getDelayResponse());
    }

    private Expectation deleteAfterUseExpectation(String id) {
        Expectation expectation = new Expectation();
        expectation.setId(id);
        expectation.setDeleteAfterUse(true);
        expectation.setActionToInterfere("Identify");
        expectation.setDelayInExecution("30");
        expectation.setForcedResponse("Success");
        return expectation;
    }

    /**
     * Tests the duplication check when no duplicates are found.
     * Verifies that the method returns an empty candidate list.
     */
    @Test
    void findDuplication_noDuplicates_returnsEmptyCandidateList() {
        when(proxyAbisBioDataRepository.fetchBioDataByRefId(anyString())).thenReturn(new ArrayList<>());
        when(proxyAbisConfigService.getDuplicate()).thenReturn(true);
        when(proxyAbisBioDataRepository.fetchDuplicatesForReferenceId(anyString())).thenReturn(new ArrayList<>());

        IdentifyDelayResponse response = proxyAbisInsertService.findDuplication(identityRequest);
        assertNotNull(response);
        assertEquals(0, response.getDelayResponse());
        assertNotNull(response.getIdentityResponse());
        assertEquals("1", response.getIdentityResponse().getReturnValue());
        assertEquals("0", response.getIdentityResponse().getCandidateList().getCount());
    }

    /**
     * Tests the retrieval of analytics data from environment properties.
     * Verifies that the analytics properties are correctly retrieved and set.
     */
    @Test
    void getAnalytics_returnsExpectedAnalyticsValues() {
        when(proxyAbisBioDataRepository.fetchBioDataByRefId(anyString())).thenReturn(new ArrayList<>());
        when(proxyAbisConfigService.getDuplicate()).thenReturn(true);
        when(proxyAbisBioDataRepository.fetchDuplicatesForReferenceId(anyString())).thenReturn(biometricDataList);

        when(env.getProperty("analytics.confidence")).thenReturn("90");
        when(env.getProperty("analytics.internalscore")).thenReturn("85");
        when(env.getProperty("analytics.key1")).thenReturn("value1");
        when(env.getProperty("analytics.key2")).thenReturn("value2");

        IdentifyDelayResponse response = proxyAbisInsertService.findDuplication(identityRequest);
        assertNotNull(response);
        IdentityResponse.Analytics analytics = response.getIdentityResponse().getCandidateList().getCandidates().getFirst().getAnalytics();
        assertNotNull(analytics);
        assertEquals("90", analytics.getConfidence());
        assertEquals("85", analytics.getInternalScore());
        assertEquals("value1", analytics.getKey1());
        assertEquals("value2", analytics.getKey2());
    }

    /**
     * Tests that the insertData method throws a RequestException when a null request is provided.
     */
    @Test
    void insertData_validRequest_pass() {
        assertThrows(RequestException.class, () -> {
            proxyAbisInsertService.insertData(null);
        });
    }

    /**
     * Tests that when an empty reference ID is provided in the insert request,
     * the insertData method throws a RequestException with the expected failure code.
     */
    @Test
    void insertData_withEmptyReferenceId_throwsRequestException() {
        insertRequest.setReferenceId("");
        RequestException exception = assertThrows(RequestException.class, () -> {
            proxyAbisInsertService.insertData(insertRequest);
        });
        assertEquals("1", exception.getReasonConstant());
    }

    /**
     * Tests that the insertData method throws a RequestException when a network error occurs
     * while attempting to fetch CB\-eff XML data.
     */
    @Test
    void insertData_cbeffFetchError_throwsRequestException() {
        when(proxyabis.findById(insertRequest.getReferenceId())).thenReturn(Optional.empty());
        when(restTemplate.exchange(
                anyString(),
                eq(HttpMethod.GET),
                isNull(),
                eq(String.class)))
                .thenThrow(new RuntimeException("Network error"));

        assertThrows(RequestException.class, () -> {
            proxyAbisInsertService.insertData(insertRequest);
        });
    }

    @Test
    void loadCbeffBody_skipsHttpAfterRemember() {
        String url = "http://datashare.datashare/v1/datashare/get/cbeff";
        when(restTemplate.exchange(eq(url), eq(HttpMethod.GET), isNull(), eq(String.class)))
                .thenReturn(new ResponseEntity<>("<BIR/>", HttpStatus.OK));

        String first = proxyAbisInsertService.loadCbeffBody(url);
        proxyAbisInsertService.rememberCbeffBody(url, first);
        String second = proxyAbisInsertService.loadCbeffBody(url);

        assertEquals("<BIR/>", second);
        verify(restTemplate, times(1)).exchange(eq(url), eq(HttpMethod.GET), isNull(), eq(String.class));
    }

    /**
     * Tests the findDuplication method when duplicate check is disabled.
     * Verifies that no duplicate search is performed and the candidate list count is zero.
     */
    @Test
    void findDuplication_duplicateCheckDisabled_returnsZeroCandidates() {
        when(proxyAbisBioDataRepository.fetchBioDataByRefId(anyString())).thenReturn(new ArrayList<>());
        when(proxyAbisConfigService.getDuplicate()).thenReturn(false);

        IdentifyDelayResponse response = proxyAbisInsertService.findDuplication(identityRequest);
        assertNotNull(response);
        assertEquals("0", response.getIdentityResponse().getCandidateList().getCount());
        verify(proxyAbisBioDataRepository, never()).fetchDuplicatesForReferenceId(anyString());
    }

    /**
     * Tests the findDuplication method when the gallery reference count is invalid.
     * Verifies that a RequestException with the failure constant REFERENCEID_NOT_FOUND is thrown.
     */
    @Test
    void findDuplication_withInvalidGalleryCount_throwsReferenceIdNotFoundException() {
        IdentityRequest.Gallery gallery = new IdentityRequest.Gallery();
        List<IdentityRequest.ReferenceIds> referenceIds = new ArrayList<>();
        IdentityRequest.ReferenceIds refId = new IdentityRequest.ReferenceIds();
        refId.setReferenceId("gallery-ref-id");
        referenceIds.add(refId);
        gallery.setReferenceIds(referenceIds);
        identityRequest.setGallery(gallery);

        when(proxyabis.fetchCountForReferenceIdPresentInGallery(anyList())).thenReturn(0);
        RequestException exception = assertThrows(RequestException.class, () -> {
            proxyAbisInsertService.findDuplication(identityRequest);
        });
        assertEquals(FailureReasonsConstants.REFERENCEID_NOT_FOUND, exception.getReasonConstant());
    }

    /**
     * Tests that insertData throws a RequestException with DATA_SHARE_URL_EXPIRED
     * when a data share usage expired error is received from the external service.
     */
    @Test
    void insertData_dataShareExpired_throwsRequestException() {
        String errorResponse = "{\"errors\":[{\"errorCode\":\"DAT-SER-006\",\"message\":\"Data share usuage expired\"}]}";
        when(restTemplate.exchange(anyString(), eq(HttpMethod.GET), isNull(), eq(String.class)))
                .thenReturn(ResponseEntity.ok(errorResponse));

        RequestException exception = assertThrows(RequestException.class, () -> {
            proxyAbisInsertService.insertData(insertRequest);
        });
        assertEquals(FailureReasonsConstants.DATA_SHARE_URL_EXPIRED, exception.getReasonConstant());
    }

    /**
     * Tests that insertData throws a RequestException with INVALID_CBEFF_FORMAT
     * when an invalid CBEFF format is returned.
     */
    @Test
    void insertData_invalidCbeffFormat_throwsRequestException() throws Exception {
        String invalidCbeff = "invalid-cbeff-data";
        ReflectionTestUtils.setField(proxyAbisInsertService, "cbeffURL", "http://test-url.com/cbeff");
        ReflectionTestUtils.setField(proxyAbisInsertService, "encryption", false);

        when(restTemplate.exchange(anyString(), eq(HttpMethod.GET), isNull(), eq(String.class)))
                .thenReturn(ResponseEntity.ok(invalidCbeff));
        when(proxyabis.findById(anyString())).thenReturn(Optional.empty());

        RequestException exception = assertThrows(RequestException.class, () -> {
            proxyAbisInsertService.insertData(insertRequest);
        });
        assertEquals(FailureReasonsConstants.INVALID_CBEFF_FORMAT, exception.getReasonConstant());
    }

    /**
     * Tests that insertData throws a RequestException with CBEFF_HAS_NO_DATA
     * when an empty CBEFF is returned.
     */
    @Test
    void insertData_emptyCbeffData_throwsRequestException() throws Exception {
        String emptyCbeff = "";
        ReflectionTestUtils.setField(proxyAbisInsertService, "cbeffURL", "http://test-url.com/cbeff");
        ReflectionTestUtils.setField(proxyAbisInsertService, "encryption", false);

        when(restTemplate.exchange(anyString(), eq(HttpMethod.GET), isNull(), eq(String.class)))
                .thenReturn(ResponseEntity.ok(emptyCbeff));
        when(proxyabis.findById(anyString())).thenReturn(Optional.empty());
        RequestException exception = assertThrows(RequestException.class, () -> {
            proxyAbisInsertService.insertData(insertRequest);
        });
        assertEquals(FailureReasonsConstants.CBEFF_HAS_NO_DATA, exception.getReasonConstant());
    }

    /**
     * Tests that insertData throws a RequestException with UNEXPECTED_ERROR
     * when a data share error is returned from the external service.
     */
    @Test
    void insertData_dataShareError_throwsRequestException() throws Exception {
        String errorResponse = "{\"errors\":[{\"errorCode\":\"DAT-SER-001\",\"message\":\"Data Encryption failed\"}]}";
        ReflectionTestUtils.setField(proxyAbisInsertService, "cbeffURL", "http://test-url.com/cbeff");
        ReflectionTestUtils.setField(proxyAbisInsertService, "encryption", false);

        when(restTemplate.exchange(anyString(), eq(HttpMethod.GET), isNull(), eq(String.class)))
                .thenReturn(ResponseEntity.ok(errorResponse));
        when(proxyabis.findById(anyString())).thenReturn(Optional.empty());

        RequestException exception = assertThrows(RequestException.class, () -> {
            proxyAbisInsertService.insertData(insertRequest);
        });
        assertEquals(FailureReasonsConstants.UNEXPECTED_ERROR, exception.getReasonConstant());
    }

    /**
     * Tests that findDuplication retrieves analytics correctly and sets the appropriate
     * analytics values from the environment properties.
     */
    @Test
    void findDuplication_withAnalyticsProperties_returnsCorrectResponse() {
        when(proxyAbisBioDataRepository.fetchBioDataByRefId(anyString())).thenReturn(new ArrayList<>());
        when(proxyAbisConfigService.getDuplicate()).thenReturn(true);
        when(proxyAbisBioDataRepository.fetchDuplicatesForReferenceId(anyString())).thenReturn(biometricDataList);
        when(env.getProperty("analytics.confidence")).thenReturn("90");
        when(env.getProperty("analytics.internalscore")).thenReturn("85");
        when(env.getProperty("analytics.key1")).thenReturn("value1");
        when(env.getProperty("analytics.key2")).thenReturn("value2");

        IdentifyDelayResponse response = proxyAbisInsertService.findDuplication(identityRequest);

        assertNotNull(response);
        assertNotNull(response.getIdentityResponse());
        assertNotNull(response.getIdentityResponse().getCandidateList());
        assertNotNull(response.getIdentityResponse().getCandidateList().getCandidates());
        assertFalse(response.getIdentityResponse().getCandidateList().getCandidates().isEmpty());
        assertNotNull(response.getIdentityResponse().getCandidateList().getCandidates().get(0).getAnalytics());
        assertEquals("90", response.getIdentityResponse().getCandidateList().getCandidates().get(0).getAnalytics().getConfidence());
    }

    /**
     * Tests that insertData throws a RequestException with UNABLE_TO_FETCH_BIOMETRIC_DETAILS
     * when HttpClientErrorException occurs.
     */
    @Test
    void insertData_httpClientError_throwsRequestException() {
        when(restTemplate.exchange(anyString(), eq(HttpMethod.GET), isNull(), eq(String.class)))
                .thenThrow(new HttpClientErrorException(HttpStatus.UNAUTHORIZED));
        RequestException exception = assertThrows(RequestException.class, () -> {
            proxyAbisInsertService.insertData(insertRequest);
        });
        assertEquals(FailureReasonsConstants.UNABLE_TO_FETCH_BIOMETRIC_DETAILS, exception.getReasonConstant());
    }

    /**
     * Tests that findDuplication throws a RequestException with INTERNAL_ERROR_UNKNOWN
     * when the expectation returns an error forced response.
     */
    @Test
    void findDuplication_expectationError_throwsRequestException() throws Exception {
        List<String> bioValues = new ArrayList<>();
        bioValues.add("hash-value");

        Expectation expectation = new Expectation();
        expectation.setId("test-expectation");
        expectation.setActionToInterfere("Identify");
        expectation.setDelayInExecution("5000");
        expectation.setForcedResponse("Error");
        expectation.setErrorCode(FailureReasonsConstants.INTERNAL_ERROR_UNKNOWN);

        when(expectationCache.get(anyString())).thenReturn(expectation);
        when(proxyAbisBioDataRepository.fetchBioDataByRefId(anyString())).thenReturn(bioValues);

        RequestException exception = assertThrows(RequestException.class, () -> {
            proxyAbisInsertService.findDuplication(identityRequest);
        });
        assertEquals(FailureReasonsConstants.INTERNAL_ERROR_UNKNOWN, exception.getReasonConstant());
    }

    /**
     * Tests that findDuplication returns a valid response with 0 delay when an empty gallery is provided.
     */
    @Test
    void findDuplication_emptyGallery_returnsValidResponseWithZeroDelay() throws Exception {
        IdentityRequest.Gallery gallery = new IdentityRequest.Gallery();
        gallery.setReferenceIds(new ArrayList<>());
        identityRequest.setGallery(gallery);

        when(proxyAbisBioDataRepository.fetchBioDataByRefId(anyString())).thenReturn(new ArrayList<>());
        when(proxyAbisConfigService.getDuplicate()).thenReturn(true);
        when(proxyAbisBioDataRepository.fetchDuplicatesForReferenceId(anyString())).thenReturn(biometricDataList);
        IdentifyDelayResponse response = proxyAbisInsertService.findDuplication(identityRequest);
        assertNotNull(response);
        assertEquals(0, response.getDelayResponse());
        assertNotNull(response.getIdentityResponse());
        assertEquals("1", response.getIdentityResponse().getReturnValue());
    }

    /**
     * Tests that insertData throws a RequestException with INVALID_CBEFF_FORMAT
     * when the decrypted CBEFF is not valid.
     */
    @Test
    void insertData_emptyBiometricList_throwsRequestException() throws Exception {
        String encryptedCbeff = "encrypted-cbeff-data";
        String decryptedCbeff = "<?xml version=\"1.0\" encoding=\"UTF-8\"?><BIR><Version>1.0</Version><CBEFFVersion>1.0</CBEFFVersion>"
                + "<BIRInfo><Integrity>false</Integrity></BIRInfo><BDBInfo><Format>ISO_19794_4_2011</Format>"
                + "<Quality><Algorithm><Organization>HMAC</Organization><Type>SHA-256</Type></Algorithm><Score>100</Score>"
                + "</Quality><Type>Finger</Type><Subtype>Left IndexFinger</Subtype><Level>Raw</Level><Purpose>Enroll</Purpose>"
                + "<CreationDate>2023-01-01T12:00:00.000Z</CreationDate></BDBInfo><BDB>base64-encoded-data</BDB></BIR>";

        ReflectionTestUtils.setField(proxyAbisInsertService, "cbeffURL", "http://test-url.com/cbeff");
        ReflectionTestUtils.setField(proxyAbisInsertService, "encryption", true);

        when(restTemplate.exchange(anyString(), eq(HttpMethod.GET), isNull(), eq(String.class)))
                .thenReturn(ResponseEntity.ok(encryptedCbeff));
        when(cryptoUtil.decryptCbeff(encryptedCbeff)).thenReturn(decryptedCbeff);
        when(proxyabis.findById(anyString())).thenReturn(Optional.empty());
        RequestException exception = assertThrows(RequestException.class, () -> {
            proxyAbisInsertService.insertData(insertRequest);
        });
        assertEquals(FailureReasonsConstants.INVALID_CBEFF_FORMAT, exception.getReasonConstant());
    }

    /**
     * Tests that findDuplication returns a valid response when force duplicate is enabled,
     * even if duplicate check is disabled.
     */
    @Test
    void findDuplication_forceDuplicateEnabled_returnsValidResponse() throws Exception {
        when(proxyAbisBioDataRepository.fetchBioDataByRefId(anyString())).thenReturn(new ArrayList<>());
        when(proxyAbisConfigService.getDuplicate()).thenReturn(false);
        when(proxyAbisConfigService.isForceDuplicate()).thenReturn(true);
        when(proxyAbisBioDataRepository.fetchDuplicatesForReferenceId(anyString())).thenReturn(biometricDataList);

        IdentifyDelayResponse response = proxyAbisInsertService.findDuplication(identityRequest);
        assertNotNull(response);
        assertEquals(0, response.getDelayResponse());
        assertNotNull(response.getIdentityResponse());
        assertEquals("1", response.getIdentityResponse().getReturnValue());
        assertEquals("1", response.getIdentityResponse().getCandidateList().getCount());
    }

    /**
     * Tests that findDuplication returns a valid response with 0 candidates
     * when no biometric data is found.
     */
    @Test
    void findDuplication_emptyBiometricData_returnsResponseWithZeroCandidates() throws Exception {
        when(proxyAbisBioDataRepository.fetchBioDataByRefId(anyString())).thenReturn(new ArrayList<>());
        when(proxyAbisConfigService.getDuplicate()).thenReturn(true);
        when(proxyAbisBioDataRepository.fetchDuplicatesForReferenceId(anyString())).thenReturn(new ArrayList<>());

        IdentifyDelayResponse response = proxyAbisInsertService.findDuplication(identityRequest);
        assertNotNull(response);
        assertEquals(0, response.getDelayResponse());
        assertNotNull(response.getIdentityResponse());
        assertEquals("1", response.getIdentityResponse().getReturnValue());
        assertEquals("0", response.getIdentityResponse().getCandidateList().getCount());
    }

    /**
     * Tests the SHA generation from string data
     */
    @Test
    void getSHA_validInputString_returnsCorrectHashLength() throws Exception {
        String testData = "test-data";
        String result = ReflectionTestUtils.invokeMethod(proxyAbisInsertService, "getSHA", testData);
        assertNotNull(result);
        assertEquals(64, result.length()); // SHA-256 produces 64 character hex string
    }

    /**
     * Tests the SHA generation from byte array
     */
    @Test
    void getSHAFromBytes_validByteArray_returnsCorrectHashLength() throws Exception {
        byte[] testData = "test-data".getBytes();
        String result = ReflectionTestUtils.invokeMethod(proxyAbisInsertService, "getSHAFromBytes", testData);
        assertNotNull(result);
        assertEquals(64, result.length()); // SHA-256 produces 64 character hex string
    }

    /**
     * Tests bytes to hex conversion
     */
    @Test
    void bytesToHex_byteArray_returnsCorrectHexString() throws Exception {
        byte[] testData = new byte[]{(byte)0xFF, (byte)0x00, (byte)0xAB};
        String result = ReflectionTestUtils.invokeMethod(proxyAbisInsertService, "bytesToHex", testData);
        assertNotNull(result);
        assertEquals("ff00ab", result.toLowerCase());
    }

    /**
     * Tests adding BIRs with empty BDB
     */
    @Test
    void addBirs_emptyBDB_throwsRequestException() throws Exception {
        InsertEntity ie = new InsertEntity();
        List<BiometricData> lst = new ArrayList<>();
        BIR birInfo = new BIR();
        List<BIR> birs = new ArrayList<>();
        BIR bir = new BIR();
        BDBInfo bdbInfo = new BDBInfo();
        List<BiometricType> types = new ArrayList<>();
        types.add(BiometricType.FINGER);
        bdbInfo.setType(types);
        bir.setBdbInfo(bdbInfo);
        bir.setBdb(new byte[0]);
        birs.add(bir);
        birInfo.setBirs(birs);

        RequestException exception = assertThrows(RequestException.class, () -> {
            ReflectionTestUtils.invokeMethod(proxyAbisInsertService, "addBirs", ie, lst, birInfo);
        });

        assertEquals(FailureReasonsConstants.CBEFF_HAS_NO_DATA, exception.getReasonConstant());
    }

    /**
     * Tests error handling in getBirs method
     */
    @Test
    void getBirs_invalidCbeffData_throwsRequestException() throws Exception {
        String invalidCbeff = "invalid-cbeff-data";
        RequestException exception = assertThrows(RequestException.class, () -> {
            ReflectionTestUtils.invokeMethod(proxyAbisInsertService, "getBirs", invalidCbeff);
        });
        assertEquals(FailureReasonsConstants.INVALID_CBEFF_FORMAT, exception.getReasonConstant());
    }


    /**
     * Tests the saveUploadedFileWithParameters method when an exception occurs during file operations.
     * Verifies that the method handles errors gracefully and returns appropriate error message.
     */
    @Test
    void saveUploadedFileWithParameters_fileOperationError_returnsErrorMessage() throws Exception {
        String fileName = "test-cert.p12";
        byte[] fileContent = "test content".getBytes();

        MultipartFile uploadedFile = new MultipartFile() {
            @Override
            public String getName() {
                return "file";
            }

            @Override
            public String getOriginalFilename() {
                return fileName;
            }

            @Override
            public String getContentType() {
                return "application/x-pkcs12";
            }

            @Override
            public boolean isEmpty() {
                return fileContent.length == 0;
            }

            @Override
            public long getSize() {
                return fileContent.length;
            }

            @Override
            public byte[] getBytes() throws IOException {
                throw new IOException("Simulated file read error");
            }

            @Override
            public InputStream getInputStream() throws IOException {
                throw new IOException("Simulated file read error");
            }

            @Override
            public void transferTo(File dest) throws IOException, IllegalStateException {
                throw new IOException("Simulated file transfer error");
            }
        };
        String result = proxyAbisInsertService.saveUploadedFileWithParameters(uploadedFile, "alias", "password", "keystore");
        assertEquals("Could not upload file", result);
    }

    /**
     * Tests validateCBEFFData method with data share URL expired error.
     * Verifies that the method throws RequestException with DATA_SHARE_URL_EXPIRED constant.
     */
    @Test
    void validateCBEFFData_dataShareUrlExpired_throwsRequestException() throws Exception {
        String cbeffWithExpiredError = "{\"errors\":[{\"errorCode\":\"DAT-SER-006\",\"message\":\"Data share URL expired\"}]}";
        RequestException exception = assertThrows(RequestException.class, () -> {
            ReflectionTestUtils.invokeMethod(proxyAbisInsertService, "validateCBEFFData", cbeffWithExpiredError);
        });

        assertEquals(FailureReasonsConstants.DATA_SHARE_URL_EXPIRED, exception.getReasonConstant());
    }

    /**
     * Tests validateCBEFFData method with unexpected error.
     * Verifies that the method throws RequestException with UNEXPECTED_ERROR constant.
     */
    @Test
    void validateCBEFFData_unexpectedError_throwsRequestException() throws Exception {
        String cbeffWithError = "{\"errors\":[{\"errorCode\":\"DAT-SER-001\",\"message\":\"Some unexpected error\"}]}";
        RequestException exception = assertThrows(RequestException.class, () -> {
            ReflectionTestUtils.invokeMethod(proxyAbisInsertService, "validateCBEFFData", cbeffWithError);
        });

        assertEquals(FailureReasonsConstants.UNEXPECTED_ERROR, exception.getReasonConstant());
    }

    /**
     * Tests validateCBEFFData method with invalid JSON.
     * Verifies that the method handles invalid JSON gracefully.
     */
    @Test
    void validateCBEFFData_invalidJson_handlesGracefully() {
        String invalidJson = "invalid json content";
        ReflectionTestUtils.invokeMethod(proxyAbisInsertService, "validateCBEFFData", invalidJson);
    }

    /**
     * Tests validateCBEFFData method with valid JSON without errors.
     * Verifies that the method handles valid JSON without throwing exceptions.
     */
    @Test
    void validateCBEFFData_validJson_processesWithoutExceptions() throws Exception {
        String validJson = "{\"data\":\"some valid data\"}";
        ReflectionTestUtils.invokeMethod(proxyAbisInsertService, "validateCBEFFData", validJson);
    }

    /**
     * Tests validateCBEFFData method with null errors array.
     * Verifies that the method handles null errors gracefully.
     */
    @Test
    void validateCBEFFData_nullErrorsArray_handlesGracefully() throws Exception {
        String jsonWithNullErrors = "{\"errors\":null}";
        ReflectionTestUtils.invokeMethod(proxyAbisInsertService, "validateCBEFFData", jsonWithNullErrors);
    }

    /**
     * Tests addBirs method with valid BIR data.
     * Verifies that BiometricData entries are correctly created and added to the list.
     */
    @Test
    void addBirs_validBirData_addsCorrectBiometricDataToList() throws Exception {
        // Arrange
        InsertEntity ie = new InsertEntity();
        List<BiometricData> lst = new ArrayList<>();
        BIR birInfo = new BIR();
        List<BIR> birs = new ArrayList<>();

        BIR bir = new BIR();
        BDBInfo bdbInfo = new BDBInfo();
        List<BiometricType> types = new ArrayList<>();
        types.add(BiometricType.FINGER);
        bdbInfo.setType(types);
        List<String> subtypes = new ArrayList<>();
        subtypes.add("Left IndexFinger");
        bdbInfo.setSubtype(subtypes);
        bir.setBdbInfo(bdbInfo);
        bir.setBdb("test biometric data".getBytes());
        birs.add(bir);
        birInfo.setBirs(birs);
        ReflectionTestUtils.invokeMethod(proxyAbisInsertService, "addBirs", ie, lst, birInfo);

        assertEquals(1, lst.size());
        BiometricData bd = lst.get(0);
        assertEquals(BiometricType.FINGER.value(), bd.getType());
        assertEquals("[Left IndexFinger]", bd.getSubtype());
        assertNotNull(bd.getBioData());
        assertEquals(ie, bd.getInsertEntity());
    }

    /**
     * Tests addBirs method with multiple valid BIRs.
     * Verifies that multiple BiometricData entries are correctly created and added.
     */
    @Test
    void addBirs_multipleValidBirs_addsAllBiometricDataToList() throws Exception {
        InsertEntity ie = new InsertEntity();
        List<BiometricData> lst = new ArrayList<>();
        BIR birInfo = new BIR();
        List<BIR> birs = new ArrayList<>();
        BIR bir1 = new BIR();
        BDBInfo bdbInfo1 = new BDBInfo();
        List<BiometricType> types1 = new ArrayList<>();
        types1.add(BiometricType.FINGER);
        bdbInfo1.setType(types1);
        List<String> subtypes1 = new ArrayList<>();
        subtypes1.add("Left IndexFinger");
        bdbInfo1.setSubtype(subtypes1);
        bir1.setBdbInfo(bdbInfo1);
        bir1.setBdb("finger data".getBytes());
        BIR bir2 = new BIR();
        BDBInfo bdbInfo2 = new BDBInfo();
        List<BiometricType> types2 = new ArrayList<>();
        types2.add(BiometricType.FACE);
        bdbInfo2.setType(types2);
        bir2.setBdbInfo(bdbInfo2);
        bir2.setBdb("face data".getBytes());

        birs.add(bir1);
        birs.add(bir2);
        birInfo.setBirs(birs);
        ReflectionTestUtils.invokeMethod(proxyAbisInsertService, "addBirs", ie, lst, birInfo);
        assertEquals(2, lst.size());
        assertEquals(BiometricType.FINGER.value(), lst.get(0).getType());
        assertEquals("[Left IndexFinger]", lst.get(0).getSubtype());
        assertEquals(BiometricType.FACE.value(), lst.get(1).getType());
        assertNull(lst.get(1).getSubtype());
    }

    /**
     * Tests addBirs method with null BDBInfo.
     * Verifies that the method throws RequestException with CBEFF_HAS_NO_DATA.
     */
    @Test
    void testAddBirs_NullBdbInfo_ThrowsRequestException() throws Exception {
        InsertEntity ie = new InsertEntity();
        List<BiometricData> lst = new ArrayList<>();
        BIR birInfo = new BIR();
        List<BIR> birs = new ArrayList<>();

        BIR bir = new BIR();
        bir.setBdbInfo(null);
        bir.setBdb(new byte[0]); // Empty BDB to trigger the first check
        birs.add(bir);
        birInfo.setBirs(birs);
        RequestException exception = assertThrows(RequestException.class, () -> {
            ReflectionTestUtils.invokeMethod(proxyAbisInsertService, "addBirs", ie, lst, birInfo);
        });

        assertEquals(FailureReasonsConstants.CBEFF_HAS_NO_DATA, exception.getReasonConstant());
    }

    /**
     * Tests addBirs method with empty BDB (biometric data).
     * Verifies that the method throws RequestException with CBEFF_HAS_NO_DATA.
     */
    @Test
    void testAddBirs_EmptyBdb_ThrowsRequestException() throws Exception {
        InsertEntity ie = new InsertEntity();
        List<BiometricData> lst = new ArrayList<>();
        BIR birInfo = new BIR();
        List<BIR> birs = new ArrayList<>();

        BIR bir = new BIR();
        BDBInfo bdbInfo = new BDBInfo();
        List<BiometricType> types = new ArrayList<>();
        types.add(BiometricType.FINGER);
        bdbInfo.setType(types);
        bir.setBdbInfo(bdbInfo);
        bir.setBdb(new byte[0]);
        birs.add(bir);
        birInfo.setBirs(birs);
        RequestException exception = assertThrows(RequestException.class, () -> {
            ReflectionTestUtils.invokeMethod(proxyAbisInsertService, "addBirs", ie, lst, birInfo);
        });

        assertEquals(FailureReasonsConstants.CBEFF_HAS_NO_DATA, exception.getReasonConstant());
    }

    /**
     * Tests addBirs method with null BDB (biometric data).
     * Verifies that the method throws RequestException with CBEFF_HAS_NO_DATA.
     */
    @Test
    void testAddBirs_NullBdb_ThrowsRequestException() throws Exception {
        InsertEntity ie = new InsertEntity();
        List<BiometricData> lst = new ArrayList<>();
        BIR birInfo = new BIR();
        List<BIR> birs = new ArrayList<>();

        BIR bir = new BIR();
        BDBInfo bdbInfo = new BDBInfo();
        List<BiometricType> types = new ArrayList<>();
        types.add(BiometricType.FINGER);
        bdbInfo.setType(types);
        bir.setBdbInfo(bdbInfo);
        bir.setBdb(null);
        birs.add(bir);
        birInfo.setBirs(birs);

        RequestException exception = assertThrows(RequestException.class, () -> {
            ReflectionTestUtils.invokeMethod(proxyAbisInsertService, "addBirs", ie, lst, birInfo);
        });

        assertEquals(FailureReasonsConstants.CBEFF_HAS_NO_DATA, exception.getReasonConstant());
    }

    /**
     * Tests addBirs method with empty BIRs list.
     * Verifies that no BiometricData entries are added to the list.
     */
    @Test
    void testAddBirs_EmptyBirsList_NoBiometricDataAdded() throws Exception {
        InsertEntity ie = new InsertEntity();
        List<BiometricData> lst = new ArrayList<>();
        BIR birInfo = new BIR();
        birInfo.setBirs(new ArrayList<>());
        ReflectionTestUtils.invokeMethod(proxyAbisInsertService, "addBirs", ie, lst, birInfo);
        assertTrue(lst.isEmpty());
    }

    /**
     * Tests finding duplication with null reference ID.
     */
    @Test
    void testFindDuplication_NullReferenceId_ReturnsEmptyCandidateList() {
        identityRequest.setReferenceId(null);
        when(proxyAbisConfigService.getDuplicate()).thenReturn(false);
        when(proxyAbisBioDataRepository.fetchBioDataByRefId(null)).thenReturn(new ArrayList<>());
        IdentifyDelayResponse response = proxyAbisInsertService.findDuplication(identityRequest);
        assertNotNull(response);
        assertEquals("0", response.getIdentityResponse().getCandidateList().getCount());
    }

    /**
     * Tests finding duplication with empty reference ID.
     */
    @Test
    void testFindDuplication_EmptyReferenceId_ReturnsEmptyCandidateList() {
        identityRequest.setReferenceId("");
        when(proxyAbisConfigService.getDuplicate()).thenReturn(false);
        when(proxyAbisBioDataRepository.fetchBioDataByRefId("")).thenReturn(new ArrayList<>());
        IdentifyDelayResponse response = proxyAbisInsertService.findDuplication(identityRequest);
        assertNotNull(response);
        assertEquals("0", response.getIdentityResponse().getCandidateList().getCount());
    }

    /**
     * Tests the saveUploadedFileWithParameters method with a valid file.
     */
    @Test
    void testSaveUploadedFileWithParameters_Success() throws Exception {
        String fileName = "test-cert.p12";
        byte[] fileContent = "test content".getBytes();

        MultipartFile uploadedFile = new MultipartFile() {
            @Override
            public String getName() {
                return "file";
            }

            @Override
            public String getOriginalFilename() {
                return fileName;
            }

            @Override
            public String getContentType() {
                return "application/x-pkcs12";
            }

            @Override
            public boolean isEmpty() {
                return fileContent.length == 0;
            }

            @Override
            public long getSize() {
                return fileContent.length;
            }

            @Override
            public byte[] getBytes() throws IOException {
                return fileContent;
            }

            @Override
            public InputStream getInputStream() throws IOException {
                return new java.io.ByteArrayInputStream(fileContent);
            }

            @Override
            public void transferTo(File dest) throws IOException, IllegalStateException {
                FileUtils.writeByteArrayToFile(dest, fileContent);
            }
        };
        String result = proxyAbisInsertService.saveUploadedFileWithParameters(uploadedFile, "alias", "password", "keystore");
        assertNotNull(result);
    }

    /**
     * Tests insertData with null request.
     */
    @Test
    void insertData_nullRequest_throwsRequestException() {
        assertThrows(RequestException.class, () -> {
            proxyAbisInsertService.insertData(null);
        });
    }

    /**
     * Tests fetchCBEFF with URISyntaxException.
     */
    @Test
    void insertData_uriSyntaxException_throwsRequestException() {
        when(proxyabis.findById(anyString())).thenReturn(Optional.empty());
        when(restTemplate.exchange(anyString(), eq(HttpMethod.GET), isNull(), eq(String.class)))
                .thenThrow(new IllegalArgumentException("Invalid URI"));

        RequestException exception = assertThrows(RequestException.class, () -> {
            proxyAbisInsertService.insertData(insertRequest);
        });

        assertEquals(FailureReasonsConstants.UNABLE_TO_FETCH_BIOMETRIC_DETAILS, exception.getReasonConstant());
    }

    /**
     * Tests validateBirs method with null BIR.
     */
    @Test
    void validateBirs_nullBir_throwsRequestException() throws Exception {
        RequestException exception = assertThrows(RequestException.class, () -> {
            ReflectionTestUtils.invokeMethod(proxyAbisInsertService, "validateBirs", (BIR) null);
        });
        assertEquals(FailureReasonsConstants.CBEFF_HAS_NO_DATA, exception.getReasonConstant());
    }

    /**
     * Tests validateBirs method with empty BIRs list.
     */
    @Test
    void validateBirs_emptyBirsList_throwsRequestException() throws Exception {
        BIR birInfo = new BIR();
        birInfo.setBirs(new ArrayList<>());

        RequestException exception = assertThrows(RequestException.class, () -> {
            ReflectionTestUtils.invokeMethod(proxyAbisInsertService, "validateBirs", birInfo);
        });
        assertEquals(FailureReasonsConstants.CBEFF_HAS_NO_DATA, exception.getReasonConstant());
    }

    /**
     * Tests processExpectation with NoDuplicate response.
     */
    @Test
    void processExpectation_noDuplicateResponse_returnsEmptyCandidateList() throws Exception {
        Expectation expectation = new Expectation();
        expectation.setForcedResponse("NoDuplicate");

        IdentityResponse response = ReflectionTestUtils.invokeMethod(
                proxyAbisInsertService, "processExpectation", identityRequest, expectation, null);

        assertNotNull(response);
        assertEquals("0", response.getCandidateList().getCount());
    }

    /**
     * Tests processExpectation with gallery but no reference IDs found.
     */
    @Test
    void processExpectation_galleryNoRefIds_returnsEmptyCandidateList() throws Exception {
        Expectation expectation = new Expectation();
        expectation.setForcedResponse("Duplicate");

        Expectation.Gallery gallery = new Expectation.Gallery();
        List<Expectation.ReferenceIds> refIds = new ArrayList<>();
        Expectation.ReferenceIds refId = new Expectation.ReferenceIds();
        refId.setReferenceId("test-ref");
        refIds.add(refId);
        gallery.setReferenceIds(refIds);
        expectation.setGallery(gallery);

        when(proxyAbisBioDataRepository.fetchReferenceId(anyString())).thenReturn(new ArrayList<>());

        IdentityResponse response = ReflectionTestUtils.invokeMethod(
                proxyAbisInsertService, "processExpectation", identityRequest, expectation, null);

        assertNotNull(response);
    }

    /**
     * Tests getAnalytics with null environment.
     */
    @Test
    void getAnalytics_nullEnvironment_returnsEmptyAnalytics() throws Exception {
        ReflectionTestUtils.setField(proxyAbisInsertService, "env", null);

        IdentityResponse.Analytics analytics = ReflectionTestUtils.invokeMethod(
                proxyAbisInsertService, "getAnalytics");

        assertNotNull(analytics);
        assertNull(analytics.getConfidence());
    }

    /**
     * Tests findDuplication with gallery and expectation with gallery reference IDs.
     */
    @Test
    void findDuplication_galleryExpectationWithGalleryRefIds_returnsResponse() {
        IdentityRequest.Gallery gallery = new IdentityRequest.Gallery();
        List<IdentityRequest.ReferenceIds> referenceIds = new ArrayList<>();
        IdentityRequest.ReferenceIds refId = new IdentityRequest.ReferenceIds();
        refId.setReferenceId("gallery-ref-id");
        referenceIds.add(refId);
        gallery.setReferenceIds(referenceIds);
        identityRequest.setGallery(gallery);

        List<String> bioValues = new ArrayList<>();
        bioValues.add("hash-value");

        Expectation expectation = new Expectation();
        expectation.setId("test-expectation");
        expectation.setActionToInterfere("Identify");
        expectation.setDelayInExecution("1000");
        expectation.setForcedResponse("Duplicate");

        Expectation.Gallery expGallery = new Expectation.Gallery();
        List<Expectation.ReferenceIds> expRefIds = new ArrayList<>();
        Expectation.ReferenceIds expRefId = new Expectation.ReferenceIds();
        expRefId.setReferenceId("exp-ref-id");
        expRefIds.add(expRefId);
        expGallery.setReferenceIds(expRefIds);
        expectation.setGallery(expGallery);

        when(proxyabis.fetchCountForReferenceIdPresentInGallery(anyList())).thenReturn(1);
        when(proxyAbisBioDataRepository.fetchBioDataByRefId(anyString())).thenReturn(bioValues);
        when(expectationCache.get(anyString())).thenReturn(expectation);
        when(proxyAbisBioDataRepository.fetchByReferenceId(anyString(), anyList()))
                .thenReturn(List.of("exp-ref-id"));

        IdentifyDelayResponse response = proxyAbisInsertService.findDuplication(identityRequest);

        assertNotNull(response);
        assertEquals(1000, response.getDelayResponse());
    }

    /**
     * Tests findDuplication with empty gallery reference ID.
     */
    @Test
    void findDuplication_emptyGalleryReferenceId_usesEntireDB() {
        IdentityRequest.Gallery gallery = new IdentityRequest.Gallery();
        List<IdentityRequest.ReferenceIds> referenceIds = new ArrayList<>();
        IdentityRequest.ReferenceIds refId = new IdentityRequest.ReferenceIds();
        refId.setReferenceId("");
        referenceIds.add(refId);
        gallery.setReferenceIds(referenceIds);
        identityRequest.setGallery(gallery);

        when(proxyAbisBioDataRepository.fetchBioDataByRefId(anyString())).thenReturn(new ArrayList<>());
        when(proxyAbisConfigService.getDuplicate()).thenReturn(true);
        when(proxyAbisBioDataRepository.fetchDuplicatesForReferenceId(anyString())).thenReturn(new ArrayList<>());

        IdentifyDelayResponse response = proxyAbisInsertService.findDuplication(identityRequest);

        assertNotNull(response);
        assertEquals("0", response.getIdentityResponse().getCandidateList().getCount());
    }

    /**
     * Tests findDuplication with null gallery reference ID.
     */
    @Test
    void findDuplication_nullGalleryReferenceId_usesEntireDB() {
        IdentityRequest.Gallery gallery = new IdentityRequest.Gallery();
        List<IdentityRequest.ReferenceIds> referenceIds = new ArrayList<>();
        IdentityRequest.ReferenceIds refId = new IdentityRequest.ReferenceIds();
        refId.setReferenceId(null);
        referenceIds.add(refId);
        gallery.setReferenceIds(referenceIds);
        identityRequest.setGallery(gallery);

        when(proxyAbisBioDataRepository.fetchBioDataByRefId(anyString())).thenReturn(new ArrayList<>());
        when(proxyAbisConfigService.getDuplicate()).thenReturn(true);
        when(proxyAbisBioDataRepository.fetchDuplicatesForReferenceId(anyString())).thenReturn(new ArrayList<>());

        IdentifyDelayResponse response = proxyAbisInsertService.findDuplication(identityRequest);

        assertNotNull(response);
        assertEquals("0", response.getIdentityResponse().getCandidateList().getCount());
    }

    /**
     * Tests fetchCBEFF with blank CBEFF data after decryption.
     */
    @Test
    void insertData_withBlankCbeffAfterDecryption_throwsRequestException() throws Exception {
        String encryptedCbeff = "encrypted-data";

        when(proxyabis.findById(anyString())).thenReturn(Optional.empty());
        when(restTemplate.exchange(anyString(), eq(HttpMethod.GET), isNull(), eq(String.class)))
                .thenReturn(ResponseEntity.ok(encryptedCbeff));
        when(cryptoUtil.decryptCbeff(encryptedCbeff)).thenReturn("   ");

        ReflectionTestUtils.setField(proxyAbisInsertService, "encryption", true);

        RequestException exception = assertThrows(RequestException.class, () -> {
            proxyAbisInsertService.insertData(insertRequest);
        });

        assertEquals(FailureReasonsConstants.CBEFF_HAS_NO_DATA, exception.getReasonConstant());
    }

    /**
     * Tests fetchCBEFF with null CBEFF data after decryption.
     */
    @Test
    void insertData_withNullCbeffAfterDecryption_throwsRequestException() throws Exception {
        String encryptedCbeff = "encrypted-data";

        when(proxyabis.findById(anyString())).thenReturn(Optional.empty());
        when(restTemplate.exchange(anyString(), eq(HttpMethod.GET), isNull(), eq(String.class)))
                .thenReturn(ResponseEntity.ok(encryptedCbeff));
        when(cryptoUtil.decryptCbeff(encryptedCbeff)).thenReturn(null);

        ReflectionTestUtils.setField(proxyAbisInsertService, "encryption", true);

        RequestException exception = assertThrows(RequestException.class, () -> {
            proxyAbisInsertService.insertData(insertRequest);
        });

        assertEquals(FailureReasonsConstants.CBEFF_HAS_NO_DATA, exception.getReasonConstant());
    }

    /**
     * Tests processExpectation with empty gallery reference IDs.
     */
    @Test
    void processExpectation_withEmptyGalleryRefIds_returnsEmptyResponse() throws Exception {
        Expectation expectation = new Expectation();
        expectation.setForcedResponse("Duplicate");

        Expectation.Gallery gallery = new Expectation.Gallery();
        List<Expectation.ReferenceIds> refIds = new ArrayList<>();
        Expectation.ReferenceIds refId = new Expectation.ReferenceIds();
        refId.setReferenceId("test-ref");
        refIds.add(refId);
        gallery.setReferenceIds(refIds);
        expectation.setGallery(gallery);

        when(proxyAbisBioDataRepository.fetchReferenceId(anyString())).thenReturn(new ArrayList<>());

        IdentityResponse response = ReflectionTestUtils.invokeMethod(
                proxyAbisInsertService, "processExpectation", identityRequest, expectation, null);

        assertNotNull(response);
        assertEquals("0", response.getCandidateList().getCount());
    }

    /**
     * Tests validateCBEFFData with null errors in JSON.
     */
    @Test
    void validateCBEFFData_withNullErrors_handlesGracefully() throws Exception {
        String jsonWithNullErrors = "{\"errors\":null}";

        // Should handle gracefully without throwing exception
        ReflectionTestUtils.invokeMethod(proxyAbisInsertService, "validateCBEFFData", jsonWithNullErrors);
    }

    /**
     * Tests the unused getSHA method for coverage.
     */
    @Test
    void getSHA_withValidString_returnsHash() throws Exception {
        String testData = "test-data";
        String result = ReflectionTestUtils.invokeMethod(proxyAbisInsertService, "getSHA", testData);

        assertNotNull(result);
        assertEquals(64, result.length());
    }

    /**
     * Tests bytesToHex with single digit hex values.
     */
    @Test
    void bytesToHex_withSingleDigitHex_addsLeadingZero() throws Exception {
        byte[] testData = new byte[]{(byte)0x01, (byte)0x0F};
        String result = ReflectionTestUtils.invokeMethod(proxyAbisInsertService, "bytesToHex", testData);

        assertEquals("010f", result);
    }

}