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

/** The SPML version of an {@link SpmlClient}. */
public enum SpmlVersion {

    /** SPML 1.0 with DSML v2 attributes and filters. */
    V1("1", "urn:oasis:names:tc:SPML:1:0", "urn:oasis:names:tc:DSML:2:0:core"),
    /** SPML 2.0 with the DSML profile; only synchronous execution. */
    V2("2", "urn:oasis:names:tc:SPML:2:0", "urn:oasis:names:tc:DSML:2:0:core");

    /** The namespace URI of the SPML 2.0 search capability. */
    public static final String V2_SEARCH_NAMESPACE = "urn:oasis:names:tc:SPML:2:0:search";

    private final String label;
    private final String namespace;
    private final String dsmlNamespace;

    SpmlVersion(String label, String namespace, String dsmlNamespace) {
        this.label = label;
        this.namespace = namespace;
        this.dsmlNamespace = dsmlNamespace;
    }

    /**
     * Returns the major version, {@code 1} or {@code 2}.
     *
     * @return the version
     */
    public String label() {
        return label;
    }

    /**
     * Returns the namespace URI of the SPML core elements.
     *
     * @return the namespace URI
     */
    public String namespace() {
        return namespace;
    }

    /**
     * Returns the namespace URI of the DSML values, filters and attribute descriptions, and in
     * SPML 2.0 also of the {@code attr} and {@code modification} elements. SPML 1.0 declares
     * {@code attr} and {@code modification} in its own namespace.
     *
     * @return the namespace URI
     */
    public String dsmlNamespace() {
        return dsmlNamespace;
    }

    /**
     * Parses a version.
     *
     * @param value {@code 1}, {@code 1.0}, {@code 2} or {@code 2.0}
     * @return the version
     * @throws IllegalArgumentException for other values
     */
    public static SpmlVersion of(String value) {
        return switch (value.strip()) {
            case "1", "1.0" -> V1;
            case "2", "2.0" -> V2;
            default -> throw new IllegalArgumentException("unknown SPML version '" + value + "'; expected 1 or 2");
        };
    }
}
