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

package solutions.dirx.identity.connector.sdk.flat;

import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import solutions.dirx.identity.connector.sdk.api.ConnectorException;
import solutions.dirx.identity.connector.sdk.api.config.MapConnectorConfiguration;
import solutions.dirx.identity.connector.sdk.api.model.Schema;
import solutions.dirx.identity.connector.sdk.api.model.Schema.AttributeInfo;
import solutions.dirx.identity.connector.sdk.api.model.Schema.AttributeType;
import solutions.dirx.identity.connector.sdk.api.model.Schema.ObjectClassInfo;
import solutions.dirx.identity.connector.sdk.api.model.SearchFilter;

/** Shared fixtures of the flat projection tests. */
final class FlatFixtures {

    static final String USER = "User";
    static final String ENTERPRISE = "urn:ietf:params:scim:schemas:extension:enterprise:2.0:User";

    private FlatFixtures() {
    }

    /** A SCIM-like user schema. */
    static Schema schema() {
        return Schema.of(ObjectClassInfo.of(USER,
                AttributeInfo.of("userName", AttributeType.STRING).asRequired(),
                AttributeInfo.of("title", AttributeType.STRING),
                AttributeInfo.of("active", AttributeType.BOOLEAN),
                AttributeInfo.of("employeeNumber", AttributeType.STRING),
                AttributeInfo.of("roles", AttributeType.STRING).asMultiValued(),
                AttributeInfo.complex("name", AttributeInfo.of("givenName", AttributeType.STRING),
                        AttributeInfo.of("familyName", AttributeType.STRING)),
                AttributeInfo.complex("emails", AttributeInfo.of("value", AttributeType.STRING),
                        AttributeInfo.of("type", AttributeType.STRING).withCanonicalValues("work", "home"),
                        AttributeInfo.of("primary", AttributeType.BOOLEAN),
                        AttributeInfo.of("display", AttributeType.STRING)).asMultiValued(),
                AttributeInfo.complex("addresses", AttributeInfo.of("type", AttributeType.STRING),
                        AttributeInfo.of("locality", AttributeType.STRING),
                        AttributeInfo.of("region", AttributeType.STRING)).asMultiValued(),
                AttributeInfo.complex("members", AttributeInfo.of("value", AttributeType.STRING),
                        AttributeInfo.of("$ref", AttributeType.STRING),
                        AttributeInfo.of("type", AttributeType.STRING)).asMultiValued(),
                AttributeInfo.of(ENTERPRISE + ":department", AttributeType.STRING),
                AttributeInfo.complex(ENTERPRISE + ":manager", AttributeInfo.of("value", AttributeType.STRING),
                        AttributeInfo.of("displayName", AttributeType.STRING).asReadOnly())));
    }

    static FlatProjection projection() throws ConnectorException {
        return FlatProjection.create(schema(), MapConnectorConfiguration.of(Map.of()));
    }

    /** Creates a projection; {@code properties} are name/value pairs. */
    static FlatProjection projection(@Nullable Schema schema, String... properties) throws ConnectorException {
        MapConnectorConfiguration.Builder b = MapConnectorConfiguration.builder();
        for (int i = 0; i < properties.length; i += 2) {
            b.property(properties[i], properties[i + 1]);
        }
        return FlatProjection.create(schema, b.build());
    }

    static SearchFilter eq(String attribute, Object value) {
        return new SearchFilter.Equals(attribute, value);
    }

    static SearchFilter element(String attribute, SearchFilter... terms) {
        return new SearchFilter.ElementMatch(attribute, new SearchFilter.And(List.of(terms)));
    }
}
