/*
 * Copyright 2026 Atos Secure Digital GmbH
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License, version 3,
 * as published by the Free Software Foundation.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 * GNU Affero General Public License for more details.
 *
 * You should have received a copy of the GNU Affero General Public License
 * along with this program. If not, see <https://www.gnu.org/licenses/>.
 */

package solutions.dirx.identity.connector.sdk.spml;

import java.util.Locale;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import solutions.dirx.identity.connector.sdk.api.ConnectorException;
import solutions.dirx.identity.connector.sdk.api.ErrorCode;
import solutions.dirx.identity.connector.sdk.api.RetryableConnectorException;

/**
 * Maps SPML errors to error codes. The error is the {@code error} attribute of a failed response;
 * only the part after {@code #} counts (SPML 1.0 uses URIs), compared ignoring case.
 * <table>
 * <caption>SPML error to error code</caption>
 * <tr><th>Error</th><th>Error code</th></tr>
 * <tr><td>noSuchIdentifier, NO_SUCH_OBJECT</td><td>NOT_FOUND</td></tr>
 * <tr><td>alreadyExists, OBJECT_ALREADY_EXISTS</td><td>ALREADY_EXISTS</td></tr>
 * <tr><td>ATTRIBUTE_OR_VALUE_EXISTS</td><td>ATTRIBUTE_OR_VALUE_EXISTS</td></tr>
 * <tr><td>NO_SUCH_ATTRIBUTE, NO_SUCH_ATTRIBUTE_VALUE</td><td>NO_SUCH_ATTRIBUTE</td></tr>
 * <tr><td>malformedRequest, invalidIdentifier, unsupportedIdentifierType, invalidContainment,
 *     containerNotEmpty, missingIdentifier, noSuchRequest, resultSetTooLarge (and resultSetToLarge),
 *     textValueNotAllowed, elementValueNotAllowed</td><td>INVALID_REQUEST</td></tr>
 * <tr><td>unsupportedOperation, unsupportedExecutionMode, unsupportedExecutionType,
 *     unsupportedSelectionType, unsupportedProfile, unsupportedSearchOperation</td>
 *     <td>UNSUPPORTED_OPERATION</td></tr>
 * <tr><td>FAILED.TEMPORARY</td><td>OTHER, retryable</td></tr>
 * <tr><td>other</td><td>OTHER</td></tr>
 * </table>
 */
public final class SpmlErrorMapper {

    /** Maximum number of error message characters included in exception messages. */
    public static final int MAX_MESSAGE_LENGTH = 500;

    private static final String TEMPORARY = "failed.temporary";

    private static final Map<String, ErrorCode> CODES = Map.ofEntries(
            Map.entry("nosuchidentifier", ErrorCode.NOT_FOUND),
            Map.entry("no_such_object", ErrorCode.NOT_FOUND),
            Map.entry("alreadyexists", ErrorCode.ALREADY_EXISTS),
            Map.entry("object_already_exists", ErrorCode.ALREADY_EXISTS),
            Map.entry("attribute_or_value_exists", ErrorCode.ATTRIBUTE_OR_VALUE_EXISTS),
            Map.entry("no_such_attribute", ErrorCode.NO_SUCH_ATTRIBUTE),
            Map.entry("no_such_attribute_value", ErrorCode.NO_SUCH_ATTRIBUTE),
            Map.entry("malformedrequest", ErrorCode.INVALID_REQUEST),
            Map.entry("invalididentifier", ErrorCode.INVALID_REQUEST),
            Map.entry("unsupportedidentifiertype", ErrorCode.INVALID_REQUEST),
            Map.entry("invalidcontainment", ErrorCode.INVALID_REQUEST),
            Map.entry("containernotempty", ErrorCode.INVALID_REQUEST),
            Map.entry("missingidentifier", ErrorCode.INVALID_REQUEST),
            Map.entry("nosuchrequest", ErrorCode.INVALID_REQUEST),
            Map.entry("resultsettolarge", ErrorCode.INVALID_REQUEST),
            Map.entry("resultsettoolarge", ErrorCode.INVALID_REQUEST),
            Map.entry("textvaluenotallowed", ErrorCode.INVALID_REQUEST),
            Map.entry("elementvaluenotallowed", ErrorCode.INVALID_REQUEST),
            Map.entry("unsupportedoperation", ErrorCode.UNSUPPORTED_OPERATION),
            Map.entry("unsupportedexecutionmode", ErrorCode.UNSUPPORTED_OPERATION),
            Map.entry("unsupportedexecutiontype", ErrorCode.UNSUPPORTED_OPERATION),
            Map.entry("unsupportedselectiontype", ErrorCode.UNSUPPORTED_OPERATION),
            Map.entry("unsupportedprofile", ErrorCode.UNSUPPORTED_OPERATION),
            Map.entry("unsupportedsearchoperation", ErrorCode.UNSUPPORTED_OPERATION),
            Map.entry(TEMPORARY, ErrorCode.OTHER));

    private SpmlErrorMapper() {
    }

    /**
     * Maps an SPML error to an error code.
     *
     * @param error the {@code error} attribute, for example {@code alreadyExists} or
     *              {@code urn:oasis:names:tc:SPML:1:0#noSuchIdentifier}; {@code null} for none
     * @return the error code
     */
    public static ErrorCode errorCode(@Nullable String error) {
        return error == null ? ErrorCode.OTHER : CODES.getOrDefault(key(error), ErrorCode.OTHER);
    }

    /**
     * Tells whether an SPML error is temporary, so that the operation may be retried.
     *
     * @param error the {@code error} attribute, or {@code null}
     * @return {@code true} for {@code FAILED.TEMPORARY}
     */
    public static boolean isRetryable(@Nullable String error) {
        return error != null && key(error).equals(TEMPORARY);
    }

    /**
     * Creates the exception for a failed response. The message has the form
     * {@code "<operation> failed: <error>: <errorMessage>"}.
     *
     * @param operation    the request, for example {@code addRequest}
     * @param error        the {@code error} attribute, or {@code null}
     * @param errorMessage the {@code errorMessage} text, or {@code null}
     * @return the exception, a {@link RetryableConnectorException} for temporary errors
     */
    public static ConnectorException map(String operation, @Nullable String error, @Nullable String errorMessage) {
        StringBuilder message = new StringBuilder(operation).append(" failed");
        if (error != null && !error.isBlank()) {
            message.append(": ").append(fragment(error));
        }
        if (errorMessage != null && !errorMessage.isBlank()) {
            String text = errorMessage.strip();
            if (text.length() > MAX_MESSAGE_LENGTH) {
                text = text.substring(0, MAX_MESSAGE_LENGTH) + "...";
            }
            message.append(": ").append(text);
        }
        ErrorCode code = errorCode(error);
        return isRetryable(error)
                ? new RetryableConnectorException(code, message.toString())
                : new ConnectorException(code, message.toString());
    }

    private static String fragment(String error) {
        String e = error.strip();
        return e.substring(e.lastIndexOf('#') + 1);
    }

    private static String key(String error) {
        return fragment(error).toLowerCase(Locale.ROOT);
    }
}
