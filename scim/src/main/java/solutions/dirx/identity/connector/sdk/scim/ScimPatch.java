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

import java.util.List;
import java.util.Locale;
import org.jspecify.annotations.Nullable;
import solutions.dirx.identity.connector.sdk.api.ConnectorException;
import solutions.dirx.identity.connector.sdk.api.model.AttributePath;
import solutions.dirx.identity.connector.sdk.api.model.Modification;
import solutions.dirx.identity.connector.sdk.rest.Json;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Builds SCIM {@code PATCH} requests (RFC 7644, section 3.5.2). Each {@link Modification} becomes
 * one operation, in order: {@code op} is {@code add}, {@code replace} or {@code remove}; {@code path}
 * is the {@link AttributePath} in SCIM notation, with the literals of its selector converted to the
 * schema type; {@code value} is one JSON value for single-valued targets and selector targets and
 * an array for multi-valued targets; {@code remove} has no {@code value}. The provider applies the
 * operations of one request atomically. Operations are not reordered, merged or emulated.
 */
public final class ScimPatch {

    /** The schema URI of PATCH requests. */
    public static final String PATCH_OP_SCHEMA = "urn:ietf:params:scim:api:messages:2.0:PatchOp";

    private ScimPatch() {
    }

    /**
     * Builds a PATCH request.
     *
     * @param modifications the modifications, in order
     * @param model         the schema model
     * @param objectType    the object type, or {@code null}
     * @return the request body
     * @throws ConnectorException {@code INVALID_REQUEST} for unsupported paths or value counts,
     *                            {@code SCHEMA_VIOLATION} if a value does not fit the type
     */
    public static ObjectNode build(List<Modification> modifications, ScimSchemaModel model, @Nullable String objectType)
            throws ConnectorException {
        return build(modifications, new ScimResourceWriter(model, objectType, false, false),
                new ScimFilterTranslator(model, objectType));
    }

    static ObjectNode build(List<Modification> modifications, ScimResourceWriter writer,
                            ScimFilterTranslator translator) throws ConnectorException {
        ObjectNode patch = Json.object();
        patch.putArray("schemas").add(PATCH_OP_SCHEMA);
        ArrayNode operations = patch.putArray("Operations");
        for (Modification m : modifications) {
            AttributePath resolved = writer.resolve(m.path());
            ObjectNode op = operations.addObject();
            op.put("op", m.operation().name().toLowerCase(Locale.ROOT));
            op.put("path", translator.path(resolved));
            if (m.operation() != Modification.Operation.REMOVE) {
                op.set("value", writer.patchValue(resolved, m.values()));
            }
        }
        return patch;
    }

    /**
     * Tells whether a PATCH request has operations.
     *
     * @param patch the request body
     * @return {@code true} if {@code Operations} is not empty
     */
    public static boolean hasOperations(ObjectNode patch) {
        return !patch.path("Operations").isEmpty();
    }
}
