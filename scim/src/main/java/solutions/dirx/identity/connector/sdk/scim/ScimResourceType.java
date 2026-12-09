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

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import tools.jackson.databind.JsonNode;

/**
 * A SCIM resource type (RFC 7643, section 6): the endpoint of a kind of resource, its core
 * schema and its schema extensions.
 *
 * @param name       the resource type name, e.g. {@code User}
 * @param endpoint   the endpoint relative to the base URL, without leading slash, e.g. {@code Users}
 * @param schema     the URI of the core schema
 * @param extensions the schema extensions
 */
public record ScimResourceType(String name, String endpoint, String schema, List<Extension> extensions) {

    /**
     * A schema extension of a resource type.
     *
     * @param schema   the extension schema URI
     * @param required whether resources must contain the extension
     */
    public record Extension(String schema, boolean required) {

        /**
         * Creates an extension.
         *
         * @param schema   the extension schema URI
         * @param required whether resources must contain the extension
         * @throws IllegalArgumentException if the schema URI is invalid
         */
        public Extension {
            Objects.requireNonNull(schema, "schema");
            if (!ScimSchemaModel.validSchemaUri(schema)) {
                throw new IllegalArgumentException("invalid SCIM schema URI '" + schema + "'");
            }
        }
    }

    /**
     * Creates a resource type.
     *
     * @param name       the resource type name
     * @param endpoint   the endpoint; a leading slash is removed
     * @param schema     the URI of the core schema
     * @param extensions the schema extensions
     * @throws IllegalArgumentException if a value is empty or a schema URI is invalid
     */
    public ScimResourceType {
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(endpoint, "endpoint");
        Objects.requireNonNull(schema, "schema");
        name = name.strip();
        endpoint = endpoint.strip();
        while (endpoint.startsWith("/")) {
            endpoint = endpoint.substring(1);
        }
        if (name.isEmpty() || endpoint.isEmpty()) {
            throw new IllegalArgumentException("SCIM resource type needs a name and an endpoint");
        }
        if (!ScimSchemaModel.validSchemaUri(schema)) {
            throw new IllegalArgumentException("invalid SCIM schema URI '" + schema + "'");
        }
        extensions = extensions == null ? List.of() : List.copyOf(extensions);
    }

    /** {@return the URIs of the core schema and all extensions} */
    public List<String> schemaUris() {
        List<String> uris = new ArrayList<>();
        uris.add(schema);
        extensions.forEach(e -> uris.add(e.schema()));
        return uris;
    }

    /** {@return the URIs of the core schema and the required extensions} */
    public List<String> requiredSchemaUris() {
        List<String> uris = new ArrayList<>();
        uris.add(schema);
        extensions.stream().filter(Extension::required).forEach(e -> uris.add(e.schema()));
        return uris;
    }

    /**
     * Parses a SCIM {@code ResourceType} resource.
     *
     * @param node the resource
     * @return the resource type
     * @throws IllegalArgumentException if the resource is invalid
     */
    static ScimResourceType parse(JsonNode node) {
        String name = node.path("name").asString(node.path("id").asString(""));
        try {
            List<Extension> extensions = new ArrayList<>();
            for (JsonNode e : node.path("schemaExtensions").values()) {
                extensions.add(new Extension(e.path("schema").asString(""), e.path("required").asBoolean(false)));
            }
            return new ScimResourceType(name, node.path("endpoint").asString(""), node.path("schema").asString(""),
                    extensions);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("resource type '" + name + "': " + e.getMessage(), e);
        }
    }
}
