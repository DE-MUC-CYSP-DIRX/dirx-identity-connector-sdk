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

package solutions.dirx.identity.connector.sdk.api;

import java.util.Set;
import java.util.TreeSet;
import org.jspecify.annotations.Nullable;
import solutions.dirx.identity.connector.sdk.api.model.AttributePath;
import solutions.dirx.identity.connector.sdk.api.model.Identifier;
import solutions.dirx.identity.connector.sdk.api.model.OperationOptions;
import solutions.dirx.identity.connector.sdk.api.model.SearchFilter;
import solutions.dirx.identity.connector.sdk.api.model.SearchScope;

/**
 * Request to search objects.
 *
 * @param objectType      the object type; may be {@code null}
 * @param base            the search base; {@code null} means the whole target
 * @param scope           the search scope; {@code null} is normalized to {@link SearchScope#SUBTREE}
 * @param filter          the filter; {@code null} matches all objects
 * @param attributesToGet the attributes to return (case-insensitive); empty means the
 *                        connector's default set
 * @param pageSize        the requested page size; {@code 0} means unpaged
 * @param pageCookie      the cookie returned by the previous page, or {@code null} for the first page
 * @param options         per-request options; {@code null} is normalized to empty options
 */
public record SearchRequest(@Nullable String objectType, @Nullable Identifier base, SearchScope scope,
                            @Nullable SearchFilter filter, Set<String> attributesToGet, int pageSize,
                            @Nullable String pageCookie,
                            OperationOptions options) {

    /** Validates and normalizes the components. */
    public SearchRequest(@Nullable String objectType, @Nullable Identifier base, @Nullable SearchScope scope,
                         @Nullable SearchFilter filter, @Nullable Set<String> attributesToGet, int pageSize,
                         @Nullable String pageCookie, @Nullable OperationOptions options) {
        this.objectType = objectType;
        this.base = base;
        this.scope = scope == null ? SearchScope.SUBTREE : scope;
        if (pageSize < 0) {
            throw new IllegalArgumentException("pageSize must not be negative");
        }
        TreeSet<String> attrs = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        if (attributesToGet != null) {
            attrs.addAll(attributesToGet);
        }
        this.filter = filter;
        this.attributesToGet = java.util.Collections.unmodifiableSet(attrs);
        this.pageSize = pageSize;
        this.pageCookie = pageCookie;
        this.options = options == null ? OperationOptions.empty() : options;
    }

    /**
     * Creates an unpaged subtree search over the whole target.
     *
     * @param objectType the object type
     * @param filter     the filter, or {@code null} for all objects
     * @return the request
     */
    public static SearchRequest of(@Nullable String objectType, @Nullable SearchFilter filter) {
        return new SearchRequest(objectType, null, SearchScope.SUBTREE, filter, Set.of(), 0, null, null);
    }

    /**
     * Creates a request that reads one object.
     *
     * @param objectType the object type
     * @param identifier the object to read
     * @return the request
     */
    public static SearchRequest read(@Nullable String objectType, Identifier identifier) {
        return new SearchRequest(objectType, identifier, SearchScope.OBJECT, null, Set.of(), 0, null, null);
    }

    /**
     * Returns a copy requesting the given page.
     *
     * @param size   the page size
     * @param cookie the page cookie, or {@code null} for the first page
     * @return the copy
     */
    public SearchRequest withPage(int size, @Nullable String cookie) {
        return new SearchRequest(objectType, base, scope, filter, attributesToGet, size, cookie, options);
    }

    /**
     * Returns a copy with the given attributes to return.
     *
     * @param attributes the attribute names
     * @return the copy
     */
    public SearchRequest withAttributesToGet(@Nullable Set<String> attributes) {
        return new SearchRequest(objectType, base, scope, filter, attributes, pageSize, pageCookie, options);
    }

    /**
     * Tells whether an attribute is requested, ignoring case: as a whole or by one of its
     * sub-attributes ({@code name.sub}). If no attributes are requested explicitly, every attribute
     * counts as requested.
     *
     * @param name the attribute name
     * @return {@code true} if the attribute, or part of it, should be returned
     */
    public boolean isRequested(String name) {
        if (attributesToGet.isEmpty() || attributesToGet.contains(name)) {
            return true;
        }
        return attributesToGet.stream().anyMatch(entry -> {
            String[] parts = AttributePath.split(entry);
            return parts[1] != null && parts[0].equalsIgnoreCase(name);
        });
    }

    /**
     * Returns the requested sub-attributes of an attribute ({@code name.sub} entries). The result
     * is empty if the attribute is requested as a whole, all attributes are requested, or none of
     * its sub-attributes is requested.
     *
     * @param name the attribute name
     * @return the requested sub-attribute names, in case-insensitive order
     */
    public Set<String> requestedSubAttributes(String name) {
        if (attributesToGet.isEmpty() || attributesToGet.contains(name)) {
            return Set.of();
        }
        TreeSet<String> subs = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        for (String entry : attributesToGet) {
            String[] parts = AttributePath.split(entry);
            if (parts[1] != null && parts[0].equalsIgnoreCase(name)) {
                subs.add(parts[1]);
            }
        }
        return java.util.Collections.unmodifiableSet(subs);
    }
}
