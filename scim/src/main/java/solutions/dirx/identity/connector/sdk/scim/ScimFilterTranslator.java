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

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import solutions.dirx.identity.connector.sdk.api.ConnectorException;
import solutions.dirx.identity.connector.sdk.api.ErrorCode;
import solutions.dirx.identity.connector.sdk.api.model.AttributePath;
import solutions.dirx.identity.connector.sdk.api.model.FilterTranslator;
import solutions.dirx.identity.connector.sdk.api.model.Schema.AttributeInfo;
import solutions.dirx.identity.connector.sdk.api.model.Schema.AttributeType;
import solutions.dirx.identity.connector.sdk.api.model.SearchFilter;
import solutions.dirx.identity.connector.sdk.api.model.ValueConversion;
import solutions.dirx.identity.connector.sdk.scim.ScimAttributeDefinition.Type;

/**
 * Translates SDK search filters into SCIM filter expressions (RFC 7644, section 3.4.2.2), with the
 * attribute names and types of a {@link ScimSchemaModel}.
 *
 * <p>Leaf attributes are {@code attr} or {@code attr.sub}, optionally qualified with a schema URI
 * ({@code urn:…:enterprise:2.0:User:employeeNumber}); they are resolved with
 * {@link ScimSchemaModel#resolve}. {@link SearchFilter.ElementMatch} is rendered as value path
 * ({@code emails[type eq "work" and value co "@example.com"]}); the leaves of its condition name
 * sub-attributes of the element, or {@code value} for multi-valued scalar attributes. Names that
 * are not valid attribute paths are rejected, so values cannot inject filter syntax.
 *
 * <p>Literals are converted with {@link ValueConversion} to the type of the attribute and
 * rendered: strings, {@code dateTime} and {@code binary} values quoted, booleans and numbers
 * unquoted. With {@link ScimSchemaModel.Builder#nonStringAttributes}, the configured attributes
 * are rendered unquoted and all others quoted. Literals of attributes unknown to the model and not
 * configured are rendered by their Java type: booleans and numbers unquoted, other values quoted.
 * {@code eq}, {@code ne}, {@code gt}, {@code ge},
 * {@code lt}, {@code le}, {@code pr}, {@code and}, {@code or} and {@code not} are native; substring
 * filters with several parts are translated into a conjunction of {@code sw}, {@code co} and
 * {@code ew} expressions, which may match a superset of the original filter because the order
 * of the parts is not enforced. Approximate filters are not supported.
 */
public class ScimFilterTranslator implements FilterTranslator<String> {

    private static final Pattern NON_STRING_VALUE = Pattern.compile(
            "(?i)true|false|-?(?:0|[1-9]\\d*)(?:\\.\\d+)?(?:[eE][+-]?\\d+)?");

    private final ScimSchemaModel model;
    private final @Nullable String objectType;
    private final @Nullable AttributePath element;

    /** Creates a translator with the built-in schema model and no object type. */
    public ScimFilterTranslator() {
        this(ScimSchemaModel.builtIn(), null);
    }

    /**
     * Creates a translator.
     *
     * @param model      the schema model that resolves names and types
     * @param objectType the object type, or {@code null}
     */
    public ScimFilterTranslator(ScimSchemaModel model, @Nullable String objectType) {
        this(model, objectType, null);
    }

    private ScimFilterTranslator(ScimSchemaModel model, @Nullable String objectType, @Nullable AttributePath element) {
        this.model = Objects.requireNonNull(model, "model");
        this.objectType = objectType;
        this.element = element;
    }

    /**
     * Renders a path in SCIM notation, for example as PATCH path: the attribute resolved with the
     * schema model, the selector translated with the sub-attributes of the attribute, and the
     * sub-attribute.
     *
     * @param path the path
     * @return the SCIM path, e.g. {@code emails[type eq "work"].value}
     * @throws ConnectorException {@link ErrorCode#INVALID_REQUEST} if the selector is not supported,
     *                            {@link ErrorCode#SCHEMA_VIOLATION} if a literal does not fit the type
     */
    public String path(AttributePath path) throws ConnectorException {
        AttributePath resolved = model.resolve(objectType, path);
        SearchFilter selector = resolved.selector();
        String rendered = null;
        if (selector != null) {
            AttributePath attribute = resolved.withSelector(null).withSubAttribute(null);
            rendered = new ScimFilterTranslator(model, objectType, attribute).translate(selector);
        }
        return ScimPaths.render(resolved.attribute(), rendered, resolved.subAttribute());
    }

    @Override
    public String and(List<String> operands) {
        return "(" + String.join(" and ", operands) + ")";
    }

    @Override
    public String or(List<String> operands) {
        return "(" + String.join(" or ", operands) + ")";
    }

    @Override
    public String not(String operand) {
        return "not(" + operand + ")";
    }

    @Override
    public String equalTo(String attribute, Object value) throws ConnectorException {
        return compare(attribute, "eq", value);
    }

    @Override
    public String notEqualTo(String attribute, Object value) throws ConnectorException {
        return compare(attribute, "ne", value);
    }

    @Override
    public String greaterThan(String attribute, Object value) throws ConnectorException {
        return compare(attribute, "gt", value);
    }

    @Override
    public String greaterOrEqual(String attribute, Object value) throws ConnectorException {
        return compare(attribute, "ge", value);
    }

    @Override
    public String lessThan(String attribute, Object value) throws ConnectorException {
        return compare(attribute, "lt", value);
    }

    @Override
    public String lessOrEqual(String attribute, Object value) throws ConnectorException {
        return compare(attribute, "le", value);
    }

    @Override
    public String present(String attribute) throws ConnectorException {
        return leaf(attribute).rendered() + " pr";
    }

    @Override
    public String substring(String attribute, @Nullable String initial, List<String> any, @Nullable String fin)
            throws ConnectorException {
        String name = leaf(attribute).rendered();
        List<String> parts = new ArrayList<>();
        if (initial != null && !initial.isEmpty()) {
            parts.add(name + " sw " + quote(initial));
        }
        for (String a : any) {
            if (!a.isEmpty()) {
                parts.add(name + " co " + quote(a));
            }
        }
        if (fin != null && !fin.isEmpty()) {
            parts.add(name + " ew " + quote(fin));
        }
        if (parts.isEmpty()) {
            throw new ConnectorException(ErrorCode.INVALID_REQUEST, "substring filter needs at least one non-empty part");
        }
        return parts.size() == 1 ? parts.getFirst() : and(parts);
    }

    @Override
    public String elementMatch(String attribute, SearchFilter condition) throws ConnectorException {
        if (element != null) {
            throw new ConnectorException(ErrorCode.INVALID_REQUEST, "nested element matches are not supported");
        }
        Leaf leaf = leaf(attribute);
        if (leaf.typed().hasSubAttribute()) {
            throw new ConnectorException(ErrorCode.INVALID_REQUEST,
                    "element match needs an attribute without sub-attribute: '" + attribute + "'");
        }
        String rendered = new ScimFilterTranslator(model, objectType, leaf.typed()).translate(condition);
        return leaf.rendered() + "[" + rendered + "]";
    }

    /** A leaf attribute: its rendered name and the resolved path that determines its type. */
    private record Leaf(String rendered, AttributePath typed) {
    }

    private Leaf leaf(String attribute) throws ConnectorException {
        AttributePath path;
        try {
            path = AttributePath.parse(attribute);
        } catch (IllegalArgumentException e) {
            throw invalid(attribute, e);
        }
        if (path.hasSelector()) {
            throw invalid(attribute, null);
        }
        AttributePath parent = element;
        if (parent == null) {
            AttributePath resolved = model.resolve(objectType, path);
            return new Leaf(ScimPaths.attributesEntry(resolved), resolved);
        }
        if (path.hasSubAttribute() || path.schemaUri().isPresent()) {
            throw invalid(attribute, null);
        }
        boolean known = model.definition(objectType, parent.attribute()).isPresent();
        if (known && model.type(objectType, parent) != Type.COMPLEX) {
            if (!path.attribute().equalsIgnoreCase("value")) {
                throw new ConnectorException(ErrorCode.INVALID_REQUEST, "the condition on elements of '"
                        + parent.attribute() + "' can only name 'value', not '" + attribute + "'");
            }
            return new Leaf("value", parent);
        }
        AttributePath resolved = model.resolve(objectType, parent.withSubAttribute(path.attribute()));
        return new Leaf(Objects.requireNonNull(resolved.subAttribute()), resolved);
    }

    private static ConnectorException invalid(String attribute, @Nullable Exception cause) {
        return new ConnectorException(ErrorCode.INVALID_REQUEST, "invalid SCIM attribute path: '" + attribute + "'", cause);
    }

    private String compare(String attribute, String operator, Object value) throws ConnectorException {
        Leaf leaf = leaf(attribute);
        return leaf.rendered() + " " + operator + " " + literal(attribute, leaf.typed(), value);
    }

    private String literal(String name, AttributePath typed, Object value) throws ConnectorException {
        AttributePath path = typed;
        Type type = model.type(objectType, path);
        if (type == Type.COMPLEX && !path.hasSubAttribute()) {
            path = path.withSubAttribute("value");
            type = model.type(objectType, path);
        }
        AttributeType target = switch (type) {
            case BOOLEAN -> AttributeType.BOOLEAN;
            case INTEGER -> AttributeType.LONG;
            case DECIMAL -> AttributeType.DECIMAL;
            case DATE_TIME -> AttributeType.DATE_TIME;
            case BINARY -> AttributeType.BINARY;
            default -> AttributeType.STRING;
        };
        boolean numeric = target == AttributeType.BOOLEAN || target == AttributeType.LONG
                || target == AttributeType.DECIMAL;
        boolean nonString = model.isNonString(objectType, path);
        if (!nonString && !model.isKnown(objectType, path)) {
            return render(value);
        }
        if (nonString && !numeric) {
            String text = value instanceof Boolean || value instanceof Number
                    ? render(value) : ValueConversion.toText(value).strip();
            if (!NON_STRING_VALUE.matcher(text).matches()) {
                throw new ConnectorException(ErrorCode.SCHEMA_VIOLATION,
                        "attribute " + name + " requires a boolean or number");
            }
            return Character.isLetter(text.charAt(0)) ? text.toLowerCase(Locale.ROOT) : text;
        }
        if (!nonString && numeric) {
            return quote(ValueConversion.toText(value));
        }
        return render(ValueConversion.convert(name, value, AttributeInfo.of(name, target)));
    }

    private static String render(Object value) {
        return switch (value) {
            case Boolean b -> b.toString();
            case BigDecimal d -> d.toPlainString();
            case Number n -> n.toString();
            case Instant i -> quote(i.toString());
            case byte[] bytes -> quote(Base64.getEncoder().encodeToString(bytes));
            default -> quote(ValueConversion.toText(value));
        };
    }

    /**
     * Quotes a value as JSON string.
     *
     * @param value the value
     * @return the quoted value
     */
    public static String quote(String value) {
        StringBuilder sb = new StringBuilder(value.length() + 2).append('"');
        for (char c : value.toCharArray()) {
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (c < 0x20) {
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        return sb.append('"').toString();
    }
}
