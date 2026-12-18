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

import java.util.Objects;

/** The SOAP version of a {@link SoapClient}. */
public enum SoapVersion {

    /** SOAP 1.1: {@code text/xml} with a {@code SOAPAction} header. */
    V1_1("1.1", "http://schemas.xmlsoap.org/soap/envelope/"),
    /** SOAP 1.2: {@code application/soap+xml} with the action as media type parameter. */
    V1_2("1.2", "http://www.w3.org/2003/05/soap-envelope");

    private final String label;
    private final String namespace;

    SoapVersion(String label, String namespace) {
        this.label = label;
        this.namespace = namespace;
    }

    /**
     * Returns the version number, {@code 1.1} or {@code 1.2}.
     *
     * @return the version number
     */
    public String label() {
        return label;
    }

    /**
     * Returns the namespace URI of the envelope.
     *
     * @return the namespace URI
     */
    public String namespace() {
        return namespace;
    }

    /**
     * Returns the {@code Content-Type} of a request.
     *
     * @param action the SOAP action, empty for none
     * @return the content type
     */
    public String contentType(String action) {
        Objects.requireNonNull(action, "action");
        if (this == V1_1) {
            return "text/xml; charset=utf-8";
        }
        return "application/soap+xml; charset=utf-8" + (action.isEmpty() ? "" : "; action=\"" + action + "\"");
    }

    /**
     * Parses a version number.
     *
     * @param value {@code 1.1} or {@code 1.2}
     * @return the version
     * @throws IllegalArgumentException if the value is neither
     */
    public static SoapVersion of(String value) {
        String v = value.strip();
        for (SoapVersion version : values()) {
            if (version.label.equals(v)) {
                return version;
            }
        }
        throw new IllegalArgumentException("unknown SOAP version '" + value + "'; expected 1.1 or 1.2");
    }
}
