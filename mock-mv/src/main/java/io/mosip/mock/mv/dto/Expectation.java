package io.mosip.mock.mv.dto;

import com.fasterxml.jackson.annotation.JsonIgnore;

import lombok.Data;

/**
 * Data Transfer Object (DTO) representing an expectation for mock MV decision.
 * <p>
 * This class encapsulates the details of an expectation, including the request
 * ID (RID), mock MV decision, and optional delay in response.
 */
@Data
public class Expectation {

	/**
	 * The request ID (RID) associated with the expectation.
	 */
	private String rid;

	/**
	 * The mock MV decision for the expectation.
	 */
	private String mockMvDecision;

	/**
	 * Optional delay in response, in milliseconds. Missing or null JSON stays 0.
	 */
	private int delayResponse;

	/**
	 * Default constructor.
	 */
	public Expectation() {
		super();
	}

	/**
	 * Constructs an Expectation object with specified attributes.
	 * <p>
	 * Jackson 3 must not use this constructor for JSON. It would pass null for an
	 * omitted {@code delayResponse} into the primitive {@code int} and the DSL
	 * request would fail with HTTP 400. JSON is applied through the no-arg
	 * constructor and setters.
	 *
	 * @param rid            The request ID (RID) associated with the expectation.
	 * @param mockMvDecision The mock MV decision for the expectation.
	 * @param delayResponse  Optional delay in response, in milliseconds.
	 */
	@JsonIgnore
	public Expectation(String rid, String mockMvDecision, int delayResponse) {
		super();
		this.rid = rid;
		this.mockMvDecision = mockMvDecision;
		this.delayResponse = delayResponse;
	}

	/**
	 * Accepts a missing or null {@code delayResponse} from JSON as 0.
	 *
	 * @param delayResponse delay in milliseconds, or null when the client omits it
	 */
	public void setDelayResponse(Integer delayResponse) {
		this.delayResponse = delayResponse == null ? 0 : delayResponse;
	}

	/**
	 * Retrieves the mock MV decision associated with the expectation.
	 *
	 * @return The mock MV decision.
	 */
	public String getMockMvDecision() {
		return mockMvDecision;
	}

	/**
	 * Generates a string representation of the Expectation object.
	 *
	 * @return A string representation containing the attributes of the Expectation.
	 */
	@Override
	public String toString() {
		return "Expectation{" + "rid='" + rid + '\'' + ", mockMvDecision='" + mockMvDecision + '\'' + ", delayResponse="
				+ delayResponse + '}';
	}
}