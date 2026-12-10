package io.mosip.proxy.abis.controller;

import java.io.UnsupportedEncodingException;
import java.util.Objects;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;

import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.BindingResult;
import org.springframework.web.bind.annotation.CrossOrigin;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import com.fasterxml.jackson.core.JsonProcessingException;

import io.mosip.proxy.abis.constant.FailureReasonsConstants;
import io.mosip.proxy.abis.dto.FailureResponse;
import io.mosip.proxy.abis.dto.IdentifyDelayResponse;
import io.mosip.proxy.abis.dto.IdentityRequest;
import io.mosip.proxy.abis.dto.IdentityResponse;
import io.mosip.proxy.abis.dto.InsertRequestMO;
import io.mosip.proxy.abis.dto.RequestMO;
import io.mosip.proxy.abis.dto.ResponseMO;
import io.mosip.proxy.abis.exception.BindingException;
import io.mosip.proxy.abis.exception.RequestException;
import io.mosip.proxy.abis.listener.Listener;
import io.mosip.proxy.abis.service.ProxyAbisInsertService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;

/**
 * Controller class handling REST API endpoints for Proxy Abis operations.
 * Provides methods for inserting, deleting, uploading, and identifying
 * requests.
 */
@SuppressWarnings({ "java:S5122" })
@CrossOrigin
@RestController
@Tag(name = "Proxy Abis API", description = "Provides API's for proxy Abis")
@RequestMapping("abis/")
public class ProxyAbisController {
	private static final Logger logger = LoggerFactory.getLogger(ProxyAbisController.class);

	private ProxyAbisInsertService abisInsertService;
	private Listener listener;
	private ScheduledExecutorService scheduler;

	@Value("${registration.processor.abis.response.delay:0}")
	private int delayResponseSeconds;

	@Value("${registration.processor.abis.response.delay.ms:-1}")
	private long delayResponseMs = -1;

	@Value("${registration.processor.abis.response.scheduler.pool-size:4}")
	private int schedulerPoolSize = 4;

	/**
	 * Constructor to initialize ProxyAbisController with ProxyAbisInsertService.
	 *
	 * @param abisInsertService Service for inserting data into Proxy Abis.
	 */
	@Autowired
	public ProxyAbisController(ProxyAbisInsertService abisInsertService) {
		this.abisInsertService = abisInsertService;
	}

	@PostConstruct
	void logDelayConfig() {
		logger.info("ABIS response delay configuredDelayMs={}", configuredDelayMs());
	}

	/**
	 * Resolves delay in this order so Kubernetes env vars actually apply:
	 * {@code REGISTRATION_PROCESSOR_ABIS_RESPONSE_DELAY_MS} (raw env, bypasses Spring
	 * {@code _MS} duration binding), then {@code -Dregistration.processor.abis.response.delay.ms},
	 * then {@code @Value} {@code delay.ms}, then {@code delay} seconds × 1000.
	 */
	long configuredDelayMs() {
		Long fromEnv = parseDelayMs(System.getenv("REGISTRATION_PROCESSOR_ABIS_RESPONSE_DELAY_MS"));
		if (fromEnv != null) {
			return fromEnv;
		}
		Long fromSysProp = parseDelayMs(System.getProperty("registration.processor.abis.response.delay.ms"));
		if (fromSysProp != null) {
			return fromSysProp;
		}
		if (delayResponseMs >= 0) {
			return delayResponseMs;
		}
		return Math.max(0, delayResponseSeconds) * 1000L;
	}

	private static Long parseDelayMs(String raw) {
		if (raw == null || raw.isBlank()) {
			return null;
		}
		try {
			return Long.parseLong(raw.trim());
		} catch (NumberFormatException e) {
			return null;
		}
	}

	private ScheduledExecutorService scheduler() {
		if (scheduler == null) {
			synchronized (this) {
				if (scheduler == null) {
					int poolSize = Math.max(1, schedulerPoolSize);
					AtomicInteger threadIndex = new AtomicInteger(1);
					ThreadFactory factory = runnable -> {
						Thread thread = new Thread(runnable, "mock-abis-response-" + threadIndex.getAndIncrement());
						thread.setDaemon(true);
						return thread;
					};
					scheduler = Executors.newScheduledThreadPool(poolSize, factory);
				}
			}
		}
		return scheduler;
	}

	/**
	 * Endpoint to save insert request into Proxy Abis.
	 *
	 * @param ie InsertRequestMO object containing insert request details.
	 * @param bd BindingResult for request validation.
	 * @return ResponseEntity with status and response body.
	 * @throws Exception if there are errors during request processing.
	 */
	@PostMapping(value = "insertrequest")
	@Operation(summary = "Save Insert Request", description = "Save Insert Request", tags = { "Proxy Abis API" })
	@ApiResponses(value = { @ApiResponse(responseCode = "200", description = "OK"),
			@ApiResponse(responseCode = "201", description = "Created", content = @Content(schema = @Schema(hidden = true))),
			@ApiResponse(responseCode = "401", description = "Unauthorized", content = @Content(schema = @Schema(hidden = true))),
			@ApiResponse(responseCode = "403", description = "Forbidden", content = @Content(schema = @Schema(hidden = true))),
			@ApiResponse(responseCode = "404", description = "Not Found", content = @Content(schema = @Schema(hidden = true))) })
	@SuppressWarnings({ "java:S112" })
	public ResponseEntity<Object> saveInsertRequest(@Valid @RequestBody InsertRequestMO ie, BindingResult bd)
			throws Exception {
		logger.debug("Saving Insert Request");
		if (bd.hasErrors()) {
			logger.debug("Some fields are missing in the insert request");
			RequestMO re = new RequestMO(ie.getId(), ie.getVersion(), ie.getRequestId(), ie.getRequesttime(),
					ie.getReferenceId());
			throw new BindingException(re, bd);
		}
		try {
			return processInsertRequest(ie, 1);
		} catch (RequestException exp) {
			logger.error("Exception while saving insert request");
			RequestMO re = new RequestMO(ie.getId(), ie.getVersion(), ie.getRequestId(), ie.getRequesttime(),
					ie.getReferenceId());

			String reason = null;
			if (Objects.isNull(exp.getReasonConstant()))
				reason = FailureReasonsConstants.INTERNAL_ERROR_UNKNOWN;

			RequestException expInfo = new RequestException(re, reason, 0);
			return new ResponseEntity<>(expInfo.getReasonConstant(), HttpStatus.INTERNAL_SERVER_ERROR);
		}
	}

	/**
	 * Endpoint to delete a request from Proxy Abis.
	 *
	 * @param ie RequestMO object containing request details to be deleted.
	 * @return ResponseEntity with status and response body.
	 */
	@SuppressWarnings("java:S5145")
	@DeleteMapping(value = "deleterequest")
	@Operation(summary = "Delete Request", description = "Delete Request", tags = { "Proxy Abis API" })
	@ApiResponses(value = { @ApiResponse(responseCode = "200", description = "OK"),
			@ApiResponse(responseCode = "201", description = "Created", content = @Content(schema = @Schema(hidden = true))),
			@ApiResponse(responseCode = "401", description = "Unauthorized", content = @Content(schema = @Schema(hidden = true))),
			@ApiResponse(responseCode = "403", description = "Forbidden", content = @Content(schema = @Schema(hidden = true))),
			@ApiResponse(responseCode = "404", description = "Not Found", content = @Content(schema = @Schema(hidden = true))) })
	public ResponseEntity<Object> deleteRequest(@RequestBody RequestMO ie) {
		try {
			return processDeleteRequest(ie, 1);
		} catch (RequestException exp) {
			logger.error("Exception while deleting reference id", exp);

			String reason = null;
			if (Objects.isNull(exp.getReasonConstant()))
				reason = FailureReasonsConstants.INTERNAL_ERROR_UNKNOWN;

			RequestException expInfo = new RequestException(ie, reason, 0);
			return new ResponseEntity<>(expInfo.getReasonConstant(), HttpStatus.INTERNAL_SERVER_ERROR);
		}
	}

	/**
	 * Endpoint to upload a certificate request to Proxy Abis.
	 *
	 * @param uploadfile MultipartFile containing the certificate file.
	 * @param password   Password for certificate encryption.
	 * @param alias      Alias for certificate identification.
	 * @param keystore   Keystore information.
	 * @return ResponseEntity with status and response message.
	 */
	@PostMapping(value = "upload", consumes = MediaType.MULTIPART_FORM_DATA_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
	@Operation(summary = "Upload certificate Request", description = "Upload certificate Request", tags = {
			"Proxy Abis API" })
	@ApiResponses(value = { @ApiResponse(responseCode = "200", description = "OK"),
			@ApiResponse(responseCode = "201", description = "Created", content = @Content(schema = @Schema(hidden = true))),
			@ApiResponse(responseCode = "401", description = "Unauthorized", content = @Content(schema = @Schema(hidden = true))),
			@ApiResponse(responseCode = "403", description = "Forbidden", content = @Content(schema = @Schema(hidden = true))),
			@ApiResponse(responseCode = "404", description = "Not Found", content = @Content(schema = @Schema(hidden = true))) })
	public ResponseEntity<String> uploadcertificate(@RequestBody MultipartFile uploadfile,
			@RequestParam("password") String password, @RequestParam("alias") String alias,
			@RequestParam("keystore") String keystore) {
		if (uploadfile.isEmpty())
			return new ResponseEntity<>("Please select a file", HttpStatus.NO_CONTENT);

		if (null == alias || alias.isEmpty())
			return new ResponseEntity<>("Please enter alias", HttpStatus.NO_CONTENT);
		if (null == password || password.isEmpty())
			return new ResponseEntity<>("Please enter password", HttpStatus.NO_CONTENT);

		return new ResponseEntity<>(
				abisInsertService.saveUploadedFileWithParameters(uploadfile, alias, password, keystore), HttpStatus.OK);
	}

	/**
	 * Endpoint to perform identity request and check duplication in Proxy Abis.
	 *
	 * @param ir IdentityRequest object containing identity request details.
	 * @return ResponseEntity with status and response body.
	 */
	@PostMapping(value = "identifyrequest")
	@Operation(summary = "Checks duplication", description = "Checks duplication", tags = { "Proxy Abis API" })
	@ApiResponses(value = { @ApiResponse(responseCode = "200", description = "OK"),
			@ApiResponse(responseCode = "201", description = "Created", content = @Content(schema = @Schema(hidden = true))),
			@ApiResponse(responseCode = "401", description = "Unauthorized", content = @Content(schema = @Schema(hidden = true))),
			@ApiResponse(responseCode = "403", description = "Forbidden", content = @Content(schema = @Schema(hidden = true))),
			@ApiResponse(responseCode = "404", description = "Not Found", content = @Content(schema = @Schema(hidden = true))) })
	public ResponseEntity<Object> identityRequest(@RequestBody IdentityRequest ir) {
		try {
			return processIdentityRequest(ir, 1);
		} catch (RequestException exp) {
			logger.debug("Error while finding duplicates for id");
			logger.error("Error while finding duplicates", exp);
			RequestMO re = new RequestMO(ir.getId(), ir.getVersion(), ir.getRequestId(), ir.getRequesttime(),
					ir.getReferenceId());
			String reason = null;
			if (Objects.isNull(exp.getReasonConstant()))
				reason = FailureReasonsConstants.INTERNAL_ERROR_UNKNOWN;

			RequestException expInfo = new RequestException(re, reason, 0);
			return new ResponseEntity<>(expInfo.getReasonConstant(), HttpStatus.INTERNAL_SERVER_ERROR);
		}
	}

	/**
	 * Queues a deletion from the JMS listener. Returns immediately so the JMS
	 * session thread is not blocked on H2 or the outbound send.
	 *
	 * @param ie      The deletion request details.
	 * @param msgType The message type for asynchronous processing.
	 * @return {@code 202 Accepted}; the ABIS reply is sent from the worker pool.
	 */
	public ResponseEntity<Object> deleteRequestThroughListner(RequestMO ie, int msgType) {
		enqueueListenerWork(() -> {
			try {
				processDeleteRequest(ie, msgType);
			} catch (Exception ex) {
				logger.error("Exception while deleting reference id", ex);
				FailureResponse fr = new FailureResponse(ie.getId(), ie.getRequestId(), ie.getRequesttime(), "2",
						FailureReasonsConstants.INTERNAL_ERROR_UNKNOWN);
				executeAsync(new ResponseEntity<>(fr, HttpStatus.NOT_ACCEPTABLE), 0, msgType);
			}
		});
		return ResponseEntity.accepted().build();
	}

	/**
	 * Process the deletion request synchronously.
	 *
	 * @param ie      The deletion request details.
	 * @param msgType The message type for asynchronous processing.
	 * @return ResponseEntity containing either a success response or a
	 *         FailureResponse with error details.
	 */
	private ResponseEntity<Object> processDeleteRequest(RequestMO ie, int msgType) {
		logger.debug("Deleting request with reference id {}", ie.getReferenceId());
		abisInsertService.deleteData(ie.getReferenceId());
		ResponseMO response = new ResponseMO(ie.getId(), ie.getRequestId(), ie.getRequesttime(), "1");
		logger.debug("Successfully deleted reference id {}", ie.getReferenceId());
		ResponseEntity<Object> responseEntity = new ResponseEntity<>(response, HttpStatus.OK);
		executeAsync(responseEntity, 0, msgType);
		return responseEntity;
	}

	/**
	 * Queues an identify from the JMS listener. Returns immediately so the JMS
	 * session thread is not blocked on gallery lookup or the outbound send.
	 *
	 * @param ir      The identity request details.
	 * @param msgType The message type for asynchronous processing.
	 * @return {@code 202 Accepted}; the ABIS reply is sent from the worker pool.
	 */
	public ResponseEntity<Object> identityRequestThroughListner(IdentityRequest ir, int msgType) {
		enqueueListenerWork(() -> {
			try {
				processIdentityRequest(ir, msgType);
			} catch (Exception ex) {
				logger.error("Error while finding duplicates", ex);
				FailureResponse fr = new FailureResponse(ir.getId(), ir.getRequestId(), ir.getRequesttime(), "2",
						FailureReasonsConstants.UNABLE_TO_FETCH_BIOMETRIC_DETAILS);
				executeAsync(new ResponseEntity<>(fr, HttpStatus.NOT_ACCEPTABLE), 0, msgType);
			}
		});
		return ResponseEntity.accepted().build();
	}

	/**
	 * Process the identity request synchronously.
	 *
	 * @param ir      The identity request details.
	 * @param msgType The message type for asynchronous processing.
	 * @return ResponseEntity containing either the identity response or a
	 *         FailureResponse with error details.
	 */
	private ResponseEntity<Object> processIdentityRequest(IdentityRequest ir, int msgType) {
		logger.debug("Finding duplication for reference ID ");

		int delayResponse = 0;
		ResponseEntity<Object> responseEntity;
		try {
			IdentifyDelayResponse idr = abisInsertService.findDuplication(ir);
			responseEntity = new ResponseEntity<>(idr.getIdentityResponse(), HttpStatus.OK);
			delayResponse = idr.getDelayResponse();
		} catch (RequestException exp) {
			FailureResponse fr = new FailureResponse(ir.getId(), ir.getRequestId(), ir.getRequesttime(), "2",
					null == exp.getReasonConstant() ? FailureReasonsConstants.INTERNAL_ERROR_UNKNOWN
							: exp.getReasonConstant());
			delayResponse = exp.getDelayResponse();
			responseEntity = new ResponseEntity<>(fr, HttpStatus.NOT_ACCEPTABLE);
		}
		executeAsync(responseEntity, delayResponse, msgType);
		return responseEntity;
	}

	/**
	 * Queues an insert from the JMS listener. Returns immediately so the JMS
	 * session thread is not blocked on datashare CBEFF fetch, H2, or the outbound
	 * send.
	 *
	 * @param ie      The insertion request details.
	 * @param msgType The message type for asynchronous processing.
	 * @return {@code 202 Accepted}; the ABIS reply is sent from the worker pool.
	 */
	public ResponseEntity<Object> saveInsertRequestThroughListner(InsertRequestMO ie, int msgType) {
		enqueueListenerWork(() -> {
			try {
				logger.debug("Saving Insert Request");
				processInsertRequest(ie, msgType);
			} catch (RuntimeException exp) {
				logger.error("Exception while saving insert request", exp);
				FailureResponse fr = new FailureResponse(ie.getId(), ie.getRequestId(), ie.getRequesttime(), "2",
						FailureReasonsConstants.INTERNAL_ERROR_UNKNOWN);
				executeAsync(new ResponseEntity<>(fr, HttpStatus.NOT_ACCEPTABLE), 0, msgType);
			}
		});
		return ResponseEntity.accepted().build();
	}

	/**
	 * Process the insertion request synchronously.
	 *
	 * @param ie      The insertion request details.
	 * @param msgType The message type for asynchronous processing.
	 * @return ResponseEntity containing either a success response (ResponseMO) or a
	 *         FailureResponse with error details.
	 */
	public ResponseEntity<Object> processInsertRequest(InsertRequestMO ie, int msgType) {
		int delayResponse = 0;
		ResponseEntity<Object> responseEntity;
		try {
			String validate = validateRequest(ie);
			if (null != validate) {
				FailureResponse fr = new FailureResponse(ie.getId(), ie.getRequestId(), ie.getRequesttime(), "2",
						validate);
				responseEntity = new ResponseEntity<>(fr, HttpStatus.NOT_ACCEPTABLE);
			} else {
				delayResponse = abisInsertService.insertData(ie);
				ResponseMO responseMO = new ResponseMO(ie.getId(), ie.getRequestId(), ie.getRequesttime(), "1");
				responseEntity = new ResponseEntity<>(responseMO, HttpStatus.OK);
			}
		} catch (RequestException exp) {
			logger.error("processInsertRequest::failureReason:: ", exp);
			FailureResponse fr = new FailureResponse(ie.getId(), ie.getRequestId(), ie.getRequesttime(), "2",
					null == exp.getReasonConstant() ? FailureReasonsConstants.INTERNAL_ERROR_UNKNOWN
							: exp.getReasonConstant());
			delayResponse = exp.getDelayResponse();
			responseEntity = new ResponseEntity<>(fr, HttpStatus.OK);
		}
		executeAsync(responseEntity, delayResponse, msgType);
		return responseEntity;
	}

	/**
	 * Validates the insertion request details.
	 *
	 * @param ie The insertion request details.
	 * @return A String indicating any validation failure reason, or null if
	 *         validation passes.
	 */
	@SuppressWarnings({ "java:S6353" })
	private String validateRequest(InsertRequestMO ie) {
		if (!Objects.isNull(ie.getId()) && !ie.getId().isEmpty() && !ie.getId().equalsIgnoreCase("mosip.abis.insert"))
			return FailureReasonsConstants.INVALID_ID;
		if (Objects.isNull(ie.getRequestId()) || ie.getRequestId().isEmpty())
			return FailureReasonsConstants.MISSING_REQUESTID;
		if (Objects.isNull(ie.getRequesttime()))
			return FailureReasonsConstants.MISSING_REQUESTTIME;
		if (Objects.isNull(ie.getReferenceId()) || ie.getReferenceId().isEmpty())
			return FailureReasonsConstants.MISSING_REFERENCEID;
		if (!Objects.isNull(ie.getVersion()) && !ie.getVersion().isEmpty() && !ie.getVersion().matches("[0-9]+.[0-9]"))
			return FailureReasonsConstants.INVALID_VERSION;
		return null;
	}

	/**
	 * Hands CBEFF fetch, H2, and identify off the JMS session thread. The receive
	 * context is copied so elapsedMs still starts at JMS delivery.
	 */
	void enqueueListenerWork(Runnable work) {
		Listener.RequestReceiveContext context = Listener.currentReceiveContext();
		scheduler().schedule(() -> Listener.runWithReceiveContext(context, () -> {
			try {
				work.run();
			} catch (RuntimeException e) {
				logger.error("Queued ABIS listener work failed", e);
			}
		}), 0, TimeUnit.MILLISECONDS);
	}

	/**
	 * Schedules the ABIS response. The wait is configured delay (ms, or seconds × 1000)
	 * plus the expectation extra delay in seconds. Processing itself is not delayed.
	 *
	 * @param finalResponseEntity The final response entity to be sent to the queue
	 *                            after processing.
	 * @param extraDelaySeconds   Extra delay from an expectation {@code delayInExecution}
	 *                            (seconds). The configured global delay is added on top.
	 * @param msgType             The type of message for identifying the task.
	 */
	public void executeAsync(ResponseEntity<Object> finalResponseEntity, int extraDelaySeconds, int msgType) {
		Listener.RequestReceiveContext receiveContext = Listener.currentReceiveContext();
		String requestId = receiveContext != null ? receiveContext.requestId() : extractRequestId(finalResponseEntity);
		String requestType = receiveContext != null ? receiveContext.requestType() : extractRequestType(finalResponseEntity);
		long receivedAtNanos = receiveContext != null ? receiveContext.receivedAtNanos() : System.nanoTime();
		long extraMs = Math.max(0, extraDelaySeconds) * 1000L;
		long delayMs = configuredDelayMs() + extraMs;
		logger.debug("Scheduling ABIS response requestId={} requestType={} scheduledDelayMs={}", requestId, requestType,
				delayMs);
		scheduler().schedule(() -> {
			try {
				listener.sendToQueue(finalResponseEntity, msgType);
				long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - receivedAtNanos);
				logger.info(
						"ABIS response sent requestId={} requestType={} scheduledDelayMs={} elapsedMs={}",
						requestId, requestType, delayMs, elapsedMs);
			} catch (UnsupportedEncodingException | JsonProcessingException e) {
				logger.error("executeAsync::error requestId={} requestType={}", requestId, requestType, e);
			} catch (RuntimeException e) {
				logger.error("executeAsync::error requestId={} requestType={}", requestId, requestType, e);
			}
		}, delayMs, TimeUnit.MILLISECONDS);
	}

	@PreDestroy
	public void shutdownAndAwait() {
		ScheduledExecutorService current = scheduler;
		if (current == null || current.isShutdown()) {
			return;
		}
		current.shutdown();
		long waitMs = configuredDelayMs() + 5000L;
		try {
			if (!current.awaitTermination(waitMs, TimeUnit.MILLISECONDS)) {
				logger.warn("Timed out waiting {} ms for scheduled ABIS responses; remaining tasks will be cancelled",
						waitMs);
				current.shutdownNow();
			}
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			current.shutdownNow();
		}
	}

	private static String extractRequestId(ResponseEntity<Object> entity) {
		Object body = entity != null ? entity.getBody() : null;
		if (body instanceof ResponseMO responseMO) {
			return responseMO.getRequestId();
		}
		if (body instanceof FailureResponse failureResponse) {
			return failureResponse.getRequestId();
		}
		if (body instanceof IdentityResponse identityResponse) {
			return identityResponse.getRequestId();
		}
		return null;
	}

	private static String extractRequestType(ResponseEntity<Object> entity) {
		Object body = entity != null ? entity.getBody() : null;
		if (body instanceof ResponseMO responseMO) {
			return responseMO.getId();
		}
		if (body instanceof FailureResponse failureResponse) {
			return failureResponse.getId();
		}
		if (body instanceof IdentityResponse identityResponse) {
			return identityResponse.getId();
		}
		return null;
	}

	/**
	 * Retrieves the current listener instance used for sending messages
	 * asynchronously.
	 *
	 * @return The current listener instance configured.
	 */
	public Listener getListener() {
		return listener;
	}

	/**
	 * Sets the listener instance to be used for sending messages asynchronously.
	 *
	 * @param listener The listener instance to be set.
	 */
	public void setListener(Listener listener) {
		this.listener = listener;
	}
}