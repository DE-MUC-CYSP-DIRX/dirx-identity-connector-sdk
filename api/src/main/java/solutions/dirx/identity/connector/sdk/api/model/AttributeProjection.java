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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * Reduces an object to the requested attributes ({@code attributesToGet}).
 *
 * <p>Entries are attribute names ({@code attr}) or sub-attribute paths ({@code attr.sub}),
 * compared case-insensitively. {@code attr.sub} keeps {@code attr} as a {@link ComplexValue} (each
 * element, for multi-valued attributes) with only the requested sub-attributes; elements without
 * any requested sub-attribute are dropped. If {@code attr} and {@code attr.sub} are both requested,
 * the full {@code attr} is returned. An attribute whose name equals an entry exactly is kept as
 * is. An empty set returns the object unchanged. Connectors evaluate filters on the full object
 * and project afterwards.
 */
public final class AttributeProjection {

    private AttributeProjection() {
    }

    /**
     * Projects an object.
     *
     * @param object          the object
     * @param attributesToGet the requested attributes; empty means all
     * @return the projected object
     */
    public static ConnectorObject project(ConnectorObject object, Set<String> attributesToGet) {
        if (attributesToGet.isEmpty()) {
            return object;
        }
        Set<String> whole = new java.util.HashSet<>();
        Map<String, List<String>> subs = new LinkedHashMap<>();
        for (String entry : attributesToGet) {
            whole.add(entry.toLowerCase(Locale.ROOT));
            @Nullable String[] parts = AttributePath.split(entry);
            if (parts[1] != null) {
                subs.computeIfAbsent(parts[0].toLowerCase(Locale.ROOT), k -> new ArrayList<>()).add(parts[1]);
            }
        }
        List<Attribute> result = new ArrayList<>();
        for (Attribute a : object.attributes()) {
            String key = a.name().toLowerCase(Locale.ROOT);
            if (whole.contains(key)) {
                result.add(a);
                continue;
            }
            List<String> requested = subs.get(key);
            if (requested == null) {
                continue;
            }
            List<Object> values = new ArrayList<>();
            for (Object v : a.values()) {
                if (v instanceof ComplexValue c) {
                    List<Attribute> kept = c.attributes().stream()
                            .filter(s -> requested.stream().anyMatch(s::hasName))
                            .toList();
                    if (!kept.isEmpty()) {
                        values.add(new ComplexValue(kept));
                    }
                }
            }
            if (!values.isEmpty()) {
                result.add(new Attribute(a.name(), values));
            }
        }
        return new ConnectorObject(object.objectType(), object.identifier(), result);
    }
}