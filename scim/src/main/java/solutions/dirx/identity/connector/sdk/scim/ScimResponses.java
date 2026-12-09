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
import java.util.OptionalLong;
import solutions.dirx.identity.connector.sdk.api.ConnectorException;
import solutions.dirx.identity.connector.sdk.api.ErrorCode;
import tools.jackson.databind.JsonNode;

/**
 * Validation of SCIM response payloads. Malformed responses are reported as errors instead of
 * being treated as empty, so that search results are never silently truncated.
 */
final class ScimResponses {

    private ScimResponses() {
    }

    /**
     * Creates the exception for a malformed response.
     *
     * @param detail what is wrong
     * @return the exception
     */
    static ConnectorException malformed(String detail) {
        return new ConnectorException(ErrorCode.OTHER, "malformed SCIM response: " + detail);
    }

    /**
     * Validates a single resource: it must be an object with a non-empty string {@code id}.
     *
     * @param node    the payload
     * @param context the request, for error messages
     * @return the id
     * @throws ConnectorException if the payload is malformed
     */
    static String requireResource(JsonNode node, String context) throws ConnectorException {
        if (node == null || !node.isObject()) {
            throw malformed(context + " did not return a JSON object");
        }
        JsonNode id = node.path("id");
        if (!id.isString() || id.asString().isEmpty()) {
            throw malformed(context + " returned a resource without a non-empty string id");
        }
        return id.asString();
    }

    /**
     * Validates a list response and returns its resources.
     *
     * @param page       the payload
     * @param startIndex the requested start index
     * @return the resources, each validated with {@link #requireResource}
     * @throws ConnectorException if the payload is malformed
     */
    static List<JsonNode> resources(JsonNode page, long startIndex) throws ConnectorException {
        if (page == null || !page.isObject()) {
            throw malformed("the list response is not a JSON object");
        }
        OptionalLong total = number(page, "totalResults");
        OptionalLong responseStartIndex = number(page, "startIndex");
        OptionalLong itemsPerPage = number(page, "itemsPerPage");
        if (total.isPresent() && total.getAsLong() < 0) {
            throw malformed("totalResults is negative");
        }
        if (responseStartIndex.isPresent() && responseStartIndex.getAsLong() < 1) {
            throw malformed("startIndex is not positive");
        }
        if (itemsPerPage.isPresent() && itemsPerPage.getAsLong() < 0) {
            throw malformed("itemsPerPage is negative");
        }
        JsonNode resources = page.get("Resources");
        if (resources == null || resources.isNull()) {
            boolean empty = total.isEmpty() || total.getAsLong() == 0 || startIndex > total.getAsLong();
            if (!empty) {
                throw malformed("the list response has no Resources but totalResults is " + total.getAsLong());
            }
            return List.of();
        }
        if (!resources.isArray()) {
            throw malformed("Resources is not an array");
        }
        if (!resources.isEmpty()) {
            if (responseStartIndex.isPresent() && responseStartIndex.getAsLong() != startIndex) {
                throw malformed("startIndex does not match the requested start index");
            }
        } else if (total.isPresent() && total.getAsLong() > 0 && startIndex <= total.getAsLong()) {
            throw malformed("the list response has no Resources but totalResults is " + total.getAsLong());
        }
        List<JsonNode> result = new ArrayList<>(resources.size());
        for (JsonNode resource : resources.values()) {
            requireResource(resource, "the list response");
            result.add(resource);
        }
        return result;
    }

    /**
     * Reads an optional paging value. JSON numbers and strings with an integer are accepted.
     *
     * @param page  the list response
     * @param field the field name
     * @return the value, or empty if missing
     * @throws ConnectorException if the value is not an integer
     */
    static OptionalLong number(JsonNode page, String field) throws ConnectorException {
        JsonNode node = page.get(field);
        if (node == null || node.isNull()) {
            return OptionalLong.empty();
        }
        if (node.isIntegralNumber() && node.canConvertToLong()) {
            return OptionalLong.of(node.longValue());
        }
        if (node.isString()) {
            try {
                return OptionalLong.of(Long.parseLong(node.asString().strip()));
            } catch (NumberFormatException e) {
                // reported below
            }
        }
        throw malformed(field + " is not an integer");
    }
}
