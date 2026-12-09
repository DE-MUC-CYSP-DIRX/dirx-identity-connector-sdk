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
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import solutions.dirx.identity.connector.sdk.api.ConnectorException;
import solutions.dirx.identity.connector.sdk.api.model.Attribute;
import solutions.dirx.identity.connector.sdk.api.model.AttributePath;
import solutions.dirx.identity.connector.sdk.api.model.ComplexValue;
import solutions.dirx.identity.connector.sdk.api.model.Schema.AttributeInfo;
import solutions.dirx.identity.connector.sdk.api.model.Schema.ObjectClassInfo;
import solutions.dirx.identity.connector.sdk.api.model.ValueConversion;
import solutions.dirx.identity.connector.sdk.rest.Json;
import tools.jackson.databind.JsonNode;

/**
 * Reads a SCIM resource into attributes of the structured model. Complex attributes become
 * {@link ComplexValue}s, the attributes of extension objects ({@code "urn:…:User":{…}}) are
 * returned under their qualified names ({@code urn:…:User:department}), and {@code id} and
 * {@code schemas} are skipped. Values are converted by schema type: {@code dateTime} to
 * {@link java.time.Instant}, {@code decimal} to {@link java.math.BigDecimal}, {@code binary} to
 * {@code byte[]}; other values by their JSON type ({@link Json#toValue}). Values that do not fit
 * their schema type are returned as read; objects nested deeper than one level are returned as
 * JSON strings.
 */
final class ScimResourceReader {

    private final ScimSchemaModel model;
    private final @Nullable String objectType;
    private final ObjectClassInfo objectClass;

    /**
     * Creates a reader.
     *
     * @param model      the schema model
     * @param objectType the object type
     */
    ScimResourceReader(ScimSchemaModel model, @Nullable String objectType) {
        this.model = model;
        this.objectType = objectType;
        this.objectClass = model.objectClass(objectType);
    }

    /**
     * Reads the attributes of a resource.
     *
     * @param resource the resource
     * @return the attributes in document order
     */
    List<Attribute> toAttributes(JsonNode resource) {
        Set<String> declared = new LinkedHashSet<>();
        resource.path("schemas").values().forEach(s -> declared.add(s.asString("").toLowerCase(Locale.ROOT)));
        List<Attribute> result = new ArrayList<>();
        for (Map.Entry<String, JsonNode> e : resource.properties()) {
            String key = e.getKey();
            JsonNode value = e.getValue();
            if (key.equals("id") || key.equals("schemas")) {
                continue;
            }
            boolean extension = value.isObject() && key.indexOf(':') > 0
                    && (model.isKnownSchema(key) || declared.contains(key.toLowerCase(Locale.ROOT)));
            if (extension) {
                for (Map.Entry<String, JsonNode> sub : value.properties()) {
                    add(result, key + ":" + sub.getKey(), sub.getValue());
                }
            } else {
                add(result, key, value);
            }
        }
        return result;
    }

    private void add(List<Attribute> result, String name, JsonNode node) {
        String resolved = name;
        try {
            resolved = model.resolve(objectType, AttributePath.of(name)).attribute();
        } catch (IllegalArgumentException e) {
            // not a valid attribute name; returned as read
        }
        AttributeInfo info = model.attributeInfo(objectType, resolved)
                .or(() -> objectClass.attribute(name)).orElse(null);
        List<Object> values = new ArrayList<>();
        if (node.isArray()) {
            for (JsonNode element : node.values()) {
                addValue(values, element, info, 0);
            }
        } else {
            addValue(values, node, info, 0);
        }
        if (!values.isEmpty()) {
            result.add(new Attribute(resolved, values));
        }
    }

    private static void addValue(List<Object> values, JsonNode node, @Nullable AttributeInfo info, int depth) {
        Object v = value(node, info, depth);
        if (v != null) {
            values.add(v);
        }
    }

    private static @Nullable Object value(JsonNode node, @Nullable AttributeInfo info, int depth) {
        if (node.isObject() && depth == 0) {
            List<Attribute> subs = new ArrayList<>();
            for (Map.Entry<String, JsonNode> e : node.properties()) {
                Optional<AttributeInfo> subInfo = info == null ? Optional.empty() : info.subAttribute(e.getKey());
                List<Object> values = new ArrayList<>();
                if (e.getValue().isArray()) {
                    for (JsonNode element : e.getValue().values()) {
                        addValue(values, element, subInfo.orElse(null), depth + 1);
                    }
                } else {
                    addValue(values, e.getValue(), subInfo.orElse(null), depth + 1);
                }
                if (!values.isEmpty()) {
                    subs.add(new Attribute(subInfo.map(AttributeInfo::name).orElse(e.getKey()), values));
                }
            }
            return subs.isEmpty() ? null : new ComplexValue(subs);
        }
        if (info != null && !node.isContainer() && !node.isNull()) {
            switch (info.type()) {
                case DATE_TIME, BINARY -> {
                    if (node.isString()) {
                        try {
                            return ValueConversion.convert(info.name(), node.asString(), info);
                        } catch (ConnectorException e) {
                            return node.asString();
                        }
                    }
                }
                case DECIMAL -> {
                    if (node.isNumber()) {
                        return node.decimalValue();
                    }
                }
                default -> {
                    // by JSON type
                }
            }
        }
        return Json.toValue(node);
    }
}
