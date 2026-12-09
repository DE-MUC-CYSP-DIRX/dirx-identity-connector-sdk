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

package solutions.dirx.identity.connector.sdk.samples.scim;

import java.util.List;
import java.util.Map;

import tools.jackson.databind.node.ObjectNode;

import solutions.dirx.identity.connector.sdk.api.ConnectorException;
import solutions.dirx.identity.connector.sdk.api.CreateRequest;
import solutions.dirx.identity.connector.sdk.api.spi.ConnectorInfo;
import solutions.dirx.identity.connector.sdk.scim.ScimConnector;

/**
 * SCIM connector for a service provider that supports the enterprise user extension
 * (RFC 7643, section 4.3).
 *
 * <p>The mapping is configuration only: with the properties of {@link #PROPERTIES}, the generic
 * {@link ScimConnector}
 * <ul>
 * <li>exposes the object type {@code Account} for the {@code /Users} endpoint, with the core
 * User schema and the enterprise extension ({@code scim.resourceTypes}),</li>
 * <li>presents the extension attributes under their schema-qualified names, for example
 * {@code urn:ietf:params:scim:schemas:extension:enterprise:2.0:User:employeeNumber}; the complex
 * {@code manager} is a {@link solutions.dirx.identity.connector.sdk.api.model.ComplexValue} with the
 * sub-attribute {@code value},</li>
 * <li>writes {@code userName} from the identifier ({@code scim.createIdentifierAttribute}).</li>
 * </ul>
 *
 * <pre>
 * scim.resourceTypes          = Account=Users;schema=urn:ietf:params:scim:schemas:core:2.0:User;extensions=urn:ietf:params:scim:schemas:extension:enterprise:2.0:User
 * scim.createIdentifierAttribute = userName
 * </pre>
 *
 * <p>Short names such as {@code employeeNumber} are a matter of the flat projection of the
 * caller ({@code flat.attributeAliases}), not of the SCIM connector.
 *
 * <p>This subclass only adds logic that is no mapping: it derives {@code displayName} from the
 * given and family name if it is not set.
 */
@ConnectorInfo(name = "sample-scim-enterprise", displayName = "SCIM with enterprise extension (sample)",
        description = "Sample SCIM connector mapping the enterprise user extension", objectTypes = "Account")
public class EnterpriseScimConnector extends ScimConnector {

    /** The object type for SCIM users. */
    public static final String ACCOUNT = "Account";
    /** The schema URI of the enterprise user extension. */
    public static final String ENTERPRISE_SCHEMA = "urn:ietf:params:scim:schemas:extension:enterprise:2.0:User";

    /** The configuration properties of the mapping, in addition to the connection settings. */
    public static final Map<String, List<String>> PROPERTIES = Map.of(
            PROP_RESOURCE_TYPES, List.of(ACCOUNT + "=Users;schema=" + USER_SCHEMA + ";extensions=" + ENTERPRISE_SCHEMA),
            PROP_CREATE_IDENTIFIER_ATTRIBUTE, List.of("userName"));

    /** Creates an uninitialized connector. */
    public EnterpriseScimConnector() {
        // initialized by init()
    }

    @Override
    protected ObjectNode toResource(CreateRequest request) throws ConnectorException {
        ObjectNode resource = super.toResource(request);
        if (!resource.has("displayName") && resource.path("name").isObject()) {
            String given = resource.path("name").path("givenName").asString("");
            String family = resource.path("name").path("familyName").asString("");
            String displayName = (given + " " + family).trim();
            if (!displayName.isEmpty()) {
                resource.put("displayName", displayName);
            }
        }
        return resource;
    }
}