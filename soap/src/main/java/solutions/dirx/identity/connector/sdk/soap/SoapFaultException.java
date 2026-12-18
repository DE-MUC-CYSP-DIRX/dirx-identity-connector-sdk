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

package solutions.dirx.identity.connector.sdk.soap;

import java.io.Serial;
import java.util.Locale;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.w3c.dom.Element;
import solutions.dirx.identity.connector.sdk.api.ConnectorException;
import solutions.dirx.identity.connector.sdk.api.ErrorCode;

/**
 * A SOAP fault returned by the service. Faults with the code {@code Client} (SOAP 1.1) or
 * {@code Sender} (SOAP 1.2) have the error code {@link ErrorCode#INVALID_REQUEST}, all others
 * {@link ErrorCode#OTHER}. The message contains code and reason, never the request.
 */
public class SoapFaultException extends ConnectorException {

    @Serial
    private static final long serialVersionUID = 1L;

    /** Maximum number of reason characters included in the message. */
    public static final int MAX_REASON_IN_MESSAGE = 500;

    private final String faultCode;
    private final @Nullable String subcode;
    private final String reason;
    private final transient @Nullable Element detail;

    /**
     * Creates the exception with the error code derived from the fault code.
     *
     * @param faultCode the fault code as sent, for example {@code soap:Client}
     * @param subcode   the first subcode (SOAP 1.2), or {@code null}
     * @param reason    the fault string or reason text
     * @param detail    the detail element, or {@code null}
     */
    public SoapFaultException(String faultCode, @Nullable String subcode, String reason, @Nullable Element detail) {
        this(errorCode(faultCode), faultCode, subcode, reason, detail);
    }

    /**
     * Creates the exception with an explicit error code, for subclasses that refine the mapping.
     *
     * @param errorCode the error code
     * @param faultCode the fault code as sent
     * @param subcode   the first subcode (SOAP 1.2), or {@code null}
     * @param reason    the fault string or reason text
     * @param detail    the detail element, or {@code null}
     */
    public SoapFaultException(ErrorCode errorCode, String faultCode, @Nullable String subcode, String reason,
                              @Nullable Element detail) {
        super(errorCode, message(faultCode, subcode, reason));
        this.faultCode = Objects.requireNonNull(faultCode, "faultCode");
        this.subcode = subcode;
        this.reason = Objects.requireNonNull(reason, "reason");
        this.detail = detail;
    }

    private static String message(String faultCode, @Nullable String subcode, String reason) {
        String r = reason.strip();
        if (r.length() > MAX_REASON_IN_MESSAGE) {
            r = r.substring(0, MAX_REASON_IN_MESSAGE) + "...";
        }
        return "SOAP fault " + faultCode + (subcode == null ? "" : " (" + subcode + ")")
                + (r.isEmpty() ? "" : ": " + r);
    }

    /**
     * Maps a fault code: {@code Client}, {@code Client.*} and {@code Sender} (with any prefix,
     * case-insensitive) to {@link ErrorCode#INVALID_REQUEST}, others to {@link ErrorCode#OTHER}.
     *
     * @param faultCode the fault code
     * @return the error code
     */
    public static ErrorCode errorCode(String faultCode) {
        String local = localPart(faultCode).toLowerCase(Locale.ROOT);
        return local.equals("client") || local.startsWith("client.") || local.equals("sender")
                ? ErrorCode.INVALID_REQUEST : ErrorCode.OTHER;
    }

    /**
     * Returns the part of a qualified name after the prefix.
     *
     * @param qname the name, for example {@code soap:Client}
     * @return the local part, for example {@code Client}
     */
    public static String localPart(String qname) {
        String q = qname.strip();
        return q.substring(q.indexOf(':') + 1);
    }

    /**
     * Returns the fault code as sent, for example {@code soap:Client} or {@code env:Sender}.
     *
     * @return the fault code
     */
    public String faultCode() {
        return faultCode;
    }

    /**
     * Returns the first subcode of a SOAP 1.2 fault.
     *
     * @return the subcode, or {@code null}
     */
    public @Nullable String subcode() {
        return subcode;
    }

    /**
     * Returns the fault string (SOAP 1.1) or the first reason text (SOAP 1.2).
     *
     * @return the reason
     */
    public String reason() {
        return reason;
    }

    /**
     * Returns the {@code detail} (SOAP 1.1) or {@code Detail} (SOAP 1.2) element. It is not
     * serialized with the exception.
     *
     * @return the detail element, or {@code null}
     */
    public @Nullable Element detail() {
        return detail;
    }
}
