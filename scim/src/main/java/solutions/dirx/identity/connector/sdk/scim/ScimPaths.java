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

package solutions.dirx.identity.connector.sdk.scim;

import org.jspecify.annotations.Nullable;
import solutions.dirx.identity.connector.sdk.api.model.AttributePath;

/**
 * Renders resolved {@link AttributePath}s in SCIM notation (RFC 7644 section 3.5.2): {@code attr},
 * {@code attr.sub}, {@code attr[filter]} and {@code attr[filter].sub}, with extension attributes
 * fully qualified ({@code urn:…:User:department}). Selectors are rendered by
 * {@link ScimFilterTranslator#path(AttributePath)}, which converts their literals by schema type.
 */
final class ScimPaths {

    private ScimPaths() {
    }

    /**
     * Renders a path.
     *
     * @param attribute    the resolved attribute name
     * @param selector     the rendered selector, or {@code null}
     * @param subAttribute the sub-attribute, or {@code null}
     * @return the SCIM path
     */
    static String render(String attribute, @Nullable String selector, @Nullable String subAttribute) {
        StringBuilder sb = new StringBuilder(attribute);
        if (selector != null) {
            sb.append('[').append(selector).append(']');
        }
        if (subAttribute != null) {
            sb.append('.').append(subAttribute);
        }
        return sb.toString();
    }

    /**
     * Renders an entry of the {@code attributes} query parameter: {@code attr} or {@code attr.sub}.
     *
     * @param path the resolved path, without selector
     * @return the entry
     */
    static String attributesEntry(AttributePath path) {
        return render(path.attribute(), null, path.subAttribute());
    }
}
