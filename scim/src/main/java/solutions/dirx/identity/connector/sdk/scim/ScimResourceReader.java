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
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import solutions.dirx.identity.connector.sdk.api.model.Attribute;
import solutions.dirx.identity.connector.sdk.rest.Json;
import tools.jackson.databind.JsonNode;

/**
 * Reads SCIM resources into connector attributes, with the names the write path accepts (see
 * {@link ScimPath}):
 *
 * <ul>
 *   <li>simple attributes by name, sub-attributes of singular complex attributes as
 *       {@code attr.sub} ({@code name.givenName}, {@code meta.lastModified});</li>
 *   <li>elements of multi-valued complex attributes with a {@code type} as
 *       {@code attr@type[.sub]}, the {@code value} sub-attribute without suffix
 *       ({@code emails@work}, {@code emails@work.primary}, {@code addresses@home.locality});</li>
 *   <li>elements without {@code type}, and the elements of reference attributes such as
 *       {@code members} and {@code groups}, as {@code attr.sub} with the values of all elements
 *       ({@code members.value});</li>
 *   <li>extension attributes qualified with the schema URI ({@code urn:…:employeeNumber}).</li>
 * </ul>
 *
 * <p>If the bare name of a multi-valued complex attribute is requested explicitly (e.g.
 * {@code emails}), its elements are additionally returned as JSON object strings under that
 * name, which keeps the values of each element together.
 *
 * <p>Names that match an attribute alias are returned under the alias (see
 * {@link ScimSchemaModel#readName}).
 */
final class ScimResourceReader {

    private static final Pattern TYPE = Pattern.compile("[A-Za-z0-9_+-]+");

    private final ScimSchemaModel model;
    private final @Nullable String objectType;
    private final @Nullable String coreSchema;
    private final Set<String> requested = new HashSet<>();
    private final Map<String, String> readNames = new HashMap<>();

    /**
     * Creates a reader.
     *
     * @param model      the schema model
     * @param objectType the object type
     * @param resolver   resolves requested names
     * @param requested  the requested names; empty for all
     */
    ScimResourceReader(ScimSchemaModel model, @Nullable String objectType, Function<String, ScimPath> resolver,
                       Collection<String> requested) {
        this.model = model;
        this.objectType = objectType;
        this.coreSchema = model.resourceType(objectType).map(ScimResourceType::schema).orElse(null);
        for (String name : requested) {
            try {
                this.requested.add(lower(resolver.apply(name).canonicalName()));
            } catch (IllegalArgumentException e) {
                // names that are no SCIM attributes are never returned
            }
        }
        if (this.requested.isEmpty() && !requested.isEmpty()) {
            this.requested.add("");
        }
    }

    /**
     * Converts a resource into attributes. {@code id} and {@code schemas} are skipped.
     *
     * @param resource the resource
     * @return the attributes in document order
     */
    List<Attribute> toAttributes(JsonNode resource) {
        Map<String, List<Object>> values = new LinkedHashMap<>();
        for (Map.Entry<String, JsonNode> e : resource.properties()) {
            String key = e.getKey();
            JsonNode value = e.getValue();
            if (key.equals("id") || key.equals("schemas")) {
                continue;
            }
            if (value.isObject() && key.indexOf(':') > 0 && ScimPath.validSchemaUri(key)) {
                String schema = coreSchema != null && coreSchema.equalsIgnoreCase(key) ? null : key;
                for (Map.Entry<String, JsonNode> x : value.properties()) {
                    read(schema, x.getKey(), x.getValue(), values);
                }
            } else {
                read(null, key, value, values);
            }
        }
        List<Attribute> result = new ArrayList<>();
        values.forEach((name, v) -> {
            if (!v.isEmpty()) {
                result.add(new Attribute(name, v));
            }
        });
        return result;
    }

    private void read(@Nullable String schema, String attribute, JsonNode value, Map<String, List<Object>> out) {
        String prefix = schema == null ? "" : schema + ":";
        if (value.isObject()) {
            for (Map.Entry<String, JsonNode> s : value.properties()) {
                add(prefix + attribute + "." + s.getKey(), prefix + attribute, s.getValue(), out);
            }
        } else if (value.isArray() && value.valueStream().anyMatch(JsonNode::isObject)) {
            boolean references = isReference(schema, attribute);
            if (requested.contains(lower(prefix + attribute))) {
                for (JsonNode element : value.values()) {
                    add(prefix + attribute, prefix + attribute, element, out);
                }
            }
            for (JsonNode element : value.values()) {
                if (!element.isObject()) {
                    continue;
                }
                String type = references ? null : typeOf(element);
                for (Map.Entry<String, JsonNode> s : element.properties()) {
                    String sub = s.getKey();
                    String name;
                    if (type == null) {
                        name = prefix + attribute + "." + sub;
                    } else if (sub.equalsIgnoreCase("type")) {
                        continue;
                    } else {
                        name = prefix + attribute + "@" + type + (sub.equalsIgnoreCase("value") ? "" : "." + sub);
                    }
                    add(name, prefix + attribute, s.getValue(), out);
                }
            }
        } else {
            add(prefix + attribute, prefix + attribute, value, out);
        }
    }

    private boolean isReference(@Nullable String schema, String attribute) {
        ScimPath path;
        try {
            path = ScimPath.of(schema, attribute, null, null);
        } catch (IllegalArgumentException e) {
            return false;
        }
        return model.definition(objectType, path).flatMap(d -> d.subAttribute("$ref")).isPresent();
    }

    private static @Nullable String typeOf(JsonNode element) {
        JsonNode type = element.get("type");
        if (type == null || !type.isString() || !TYPE.matcher(type.asString()).matches()) {
            return null;
        }
        return type.asString();
    }

    private void add(String name, String parent, JsonNode value, Map<String, List<Object>> out) {
        if (!isRequested(name, parent)) {
            return;
        }
        if (value.isArray()) {
            for (JsonNode element : value.values()) {
                add(name, parent, element, out);
            }
            return;
        }
        Object v = Json.toValue(value);
        if (v != null) {
            String readName = readNames.computeIfAbsent(name, n -> model.readName(objectType, n));
            out.computeIfAbsent(readName, k -> new ArrayList<>()).add(v);
        }
    }

    private boolean isRequested(String name, String parent) {
        if (requested.isEmpty()) {
            return true;
        }
        return requested.contains(lower(name)) || requested.contains(lower(parent));
    }

    private static String lower(String s) {
        return s.toLowerCase(Locale.ROOT);
    }
}
