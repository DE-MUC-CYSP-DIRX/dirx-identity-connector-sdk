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

package solutions.dirx.identity.connector.sdk.api.model;

import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;
import solutions.dirx.identity.connector.sdk.api.ConnectorException;
import solutions.dirx.identity.connector.sdk.api.CreateRequest;
import solutions.dirx.identity.connector.sdk.api.ErrorCode;
import solutions.dirx.identity.connector.sdk.api.SearchRequest;
import solutions.dirx.identity.connector.sdk.api.UpdateRequest;
import solutions.dirx.identity.connector.sdk.api.model.Schema.AttributeInfo;

/**
 * Guards for connectors whose target has no complex attributes. They reject structured input
 * with {@link ErrorCode#INVALID_REQUEST}: {@link ComplexValue}s, {@link AttributePath}s with a
 * sub-attribute or with a selector on anything but {@code value}, sub-attribute paths in
 * {@code attributesToGet}, and {@link SearchFilter.ElementMatch}. Selectors on {@code value} of
 * multi-valued scalar attributes, as built by {@link Modification#removeValues}, stay allowed;
 * {@link #matchingValues} evaluates them.
 */
public final class StructureCheck {

    private StructureCheck() {
    }

    /**
     * Rejects structured attributes of a create request.
     *
     * @param request the request
     * @throws ConnectorException {@link ErrorCode#INVALID_REQUEST} for structured input
     */
    public static void requireScalar(CreateRequest request) throws ConnectorException {
        for (Attribute a : request.attributes()) {
            if (AttributePath.split(a.name())[1] != null) {
                throw unsupported("sub-attribute path " + a.name());
            }
            requireScalarValues(a.name(), a.values());
        }
    }

    /**
     * Rejects structured modifications of an update request.
     *
     * @param request the request
     * @throws ConnectorException {@link ErrorCode#INVALID_REQUEST} for structured input
     */
    public static void requireScalar(UpdateRequest request) throws ConnectorException {
        for (Modification m : request.modifications()) {
            AttributePath path = m.path();
            if (path.hasSubAttribute()) {
                throw unsupported("sub-attribute path " + path);
            }
            SearchFilter selector = path.selector();
            if (selector != null && !onValueOnly(selector)) {
                throw unsupported("selector " + path);
            }
            requireScalarValues(path.attribute(), m.values());
        }
    }

    /**
     * Rejects structured filters and sub-attribute paths in {@code attributesToGet}.
     *
     * @param request the request
     * @throws ConnectorException {@link ErrorCode#INVALID_REQUEST} for structured input
     */
    public static void requireScalar(SearchRequest request) throws ConnectorException {
        for (String name : request.attributesToGet()) {
            if (AttributePath.split(name)[1] != null) {
                throw unsupported("sub-attribute " + name + " in attributesToGet");
            }
        }
        if (request.filter() != null) {
            requireScalarFilter(request.filter());
        }
    }

    /**
     * Returns the values of a multi-valued scalar attribute that match a selector on
     * {@code value}.
     *
     * @param values   the current values
     * @param selector the selector
     * @param info     the attribute, or {@code null} if unknown
     * @return the matching values, in their order
     */
    public static List<Object> matchingValues(List<Object> values, SearchFilter selector,
                                              @Nullable AttributeInfo info) {
        List<Object> result = new ArrayList<>();
        for (Object v : values) {
            if (FilterEvaluator.matchesElement(selector, v, info)) {
                result.add(v);
            }
        }
        return result;
    }

    private static void requireScalarValues(String name, List<Object> values) throws ConnectorException {
        if (values.stream().anyMatch(ComplexValue.class::isInstance)) {
            throw unsupported("complex value of attribute " + name);
        }
    }

    private static void requireScalarFilter(SearchFilter filter) throws ConnectorException {
        switch (filter) {
            case SearchFilter.And and -> {
                for (SearchFilter f : and.filters()) {
                    requireScalarFilter(f);
                }
            }
            case SearchFilter.Or or -> {
                for (SearchFilter f : or.filters()) {
                    requireScalarFilter(f);
                }
            }
            case SearchFilter.Not not -> requireScalarFilter(not.filter());
            case SearchFilter.ElementMatch em -> throw unsupported("element filter on " + em.attribute());
            default -> {
                String attribute = leafAttribute(filter);
                if (!attribute.isEmpty() && AttributePath.split(attribute)[1] != null) {
                    throw unsupported("sub-attribute " + attribute + " in a filter");
                }
            }
        }
    }

    private static boolean onValueOnly(SearchFilter filter) {
        return switch (filter) {
            case SearchFilter.And and -> and.filters().stream().allMatch(StructureCheck::onValueOnly);
            case SearchFilter.Or or -> or.filters().stream().allMatch(StructureCheck::onValueOnly);
            case SearchFilter.Not not -> onValueOnly(not.filter());
            case SearchFilter.ElementMatch em -> false;
            default -> "value".equalsIgnoreCase(leafAttribute(filter));
        };
    }

    private static String leafAttribute(SearchFilter leaf) {
        return switch (leaf) {
            case SearchFilter.Equals f -> f.attribute();
            case SearchFilter.NotEquals f -> f.attribute();
            case SearchFilter.GreaterThan f -> f.attribute();
            case SearchFilter.GreaterOrEqual f -> f.attribute();
            case SearchFilter.LessThan f -> f.attribute();
            case SearchFilter.LessOrEqual f -> f.attribute();
            case SearchFilter.Approx f -> f.attribute();
            case SearchFilter.Substring f -> f.attribute();
            case SearchFilter.Present f -> f.attribute();
            default -> "";
        };
    }

    private static ConnectorException unsupported(String what) {
        return new ConnectorException(ErrorCode.INVALID_REQUEST, "this connector does not support structured "
                + "attributes: " + what);
    }
}