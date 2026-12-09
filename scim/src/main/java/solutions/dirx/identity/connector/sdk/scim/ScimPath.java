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

import java.net.URI;
import java.util.Locale;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * An attribute name of the SCIM connector, as produced by a DirX Identity mapping, and its
 * renderings in SCIM requests.
 *
 * <p>Grammar:
 * <pre>
 * name      := [ schemaUri sep ] attr [ "@" type ] [ "." subAttr ] [ hint ]
 * sep       := ":" | "::" | "."     ("." only directly after the resource segment, e.g. ...:2.0:User.dept)
 * hint      := "{b}" | "{n}" | "{s}"
 * </pre>
 *
 * <p>Examples: {@code userName}, {@code name.givenName}, {@code emails@work},
 * {@code addresses@work.locality}, {@code members.value},
 * {@code urn:ietf:params:scim:schemas:extension:enterprise:2.0:User:department} and
 * {@code employeeNumber{s}}. The canonical separator between schema URI and attribute is
 * {@code :} (RFC 7644, section 3.10); the forms with {@code ::} and {@code .} are normalized.
 *
 * <p>Instances are immutable. Names are compared case-insensitively, as SCIM attribute names
 * and schema URIs are case-insensitive (RFC 7643, section 2.1).
 */
public final class ScimPath {

    /** Explicit value type of a name, overriding the schema type. */
    public enum Hint {
        /** {@code {b}}: the value is sent as JSON boolean. */
        BOOLEAN,
        /** {@code {n}}: the value is sent as JSON number. */
        NUMBER,
        /** {@code {s}}: the value is sent as JSON string. */
        STRING
    }

    private static final String ATTR = "[A-Za-z][A-Za-z0-9_-]*";
    private static final Pattern ATTRIBUTE = Pattern.compile(ATTR);
    private static final Pattern SUB_ATTRIBUTE = Pattern.compile("\\$ref|" + ATTR);
    private static final Pattern TYPE = Pattern.compile("[A-Za-z0-9_+-]+");
    private static final Pattern REST = Pattern.compile(
            "(" + ATTR + ")(?:@([A-Za-z0-9_+-]+))?(?:\\.(\\$ref|" + ATTR + "))?");
    private static final Pattern HINT = Pattern.compile("\\{([bns])}$");
    private static final Pattern SCHEMA_URI = Pattern.compile("[A-Za-z0-9._~:/?#@!$&'*+,;=%-]+");

    private final @Nullable String schema;
    private final String attribute;
    private final @Nullable String type;
    private final @Nullable String subAttribute;
    private final @Nullable Hint hint;

    private ScimPath(@Nullable String schema, String attribute, @Nullable String type,
                     @Nullable String subAttribute, @Nullable Hint hint) {
        this.schema = schema;
        this.attribute = attribute;
        this.type = type;
        // emails@work.value is the same as emails@work
        this.subAttribute = type != null && "value".equalsIgnoreCase(subAttribute) ? null : subAttribute;
        this.hint = hint;
    }

    /**
     * Parses a name without knowledge of the schemas. A {@code .} after the last URN segment is
     * treated as separator between schema URI and attribute if the segment starts with an
     * upper-case letter (the resource segment, e.g. {@code ...:2.0:User.department}).
     *
     * @param name the name
     * @return the path
     * @throws IllegalArgumentException if the name is invalid
     */
    public static ScimPath parse(String name) {
        return parse(name, s -> false);
    }

    /**
     * Parses a name.
     *
     * @param name        the name
     * @param knownSchema tells whether a URI is a known schema; used to resolve the ambiguity of
     *                    the {@code .} separator (e.g. {@code ...:User.manager.value})
     * @return the path
     * @throws IllegalArgumentException if the name is invalid
     */
    public static ScimPath parse(String name, Predicate<String> knownSchema) {
        if (name == null || name.isBlank()) {
            throw invalid(name);
        }
        String rest = name.strip();
        Hint hint = null;
        Matcher h = HINT.matcher(rest);
        if (h.find()) {
            hint = switch (h.group(1)) {
                case "b" -> Hint.BOOLEAN;
                case "n" -> Hint.NUMBER;
                default -> Hint.STRING;
            };
            rest = rest.substring(0, h.start());
        }
        String schema = null;
        int doubleColon = rest.indexOf("::");
        if (doubleColon >= 0) {
            schema = rest.substring(0, doubleColon);
            rest = rest.substring(doubleColon + 2);
        } else {
            int colon = rest.lastIndexOf(':');
            if (colon >= 0) {
                String prefix = rest.substring(0, colon);
                String last = rest.substring(colon + 1);
                int dot = last.indexOf('.');
                if (dot > 0) {
                    String candidate = prefix + ":" + last.substring(0, dot);
                    boolean dotForm = knownSchema.test(candidate)
                            || (!knownSchema.test(prefix) && Character.isUpperCase(last.charAt(0)));
                    schema = dotForm ? candidate : prefix;
                    rest = dotForm ? last.substring(dot + 1) : last;
                } else {
                    schema = prefix;
                    rest = last;
                }
            }
        }
        if (schema != null && !validSchemaUri(schema)) {
            throw invalid(name);
        }
        Matcher m = REST.matcher(rest);
        if (!m.matches()) {
            throw invalid(name);
        }
        return new ScimPath(schema, m.group(1), m.group(2), m.group(3), hint);
    }

    /**
     * Creates a path from its parts.
     *
     * @param schema       the schema URI, or {@code null}
     * @param attribute    the attribute
     * @param type         the {@code type} value selecting an element of a multi-valued attribute, or {@code null}
     * @param subAttribute the sub-attribute, or {@code null}
     * @return the path
     * @throws IllegalArgumentException if a part is invalid
     */
    public static ScimPath of(@Nullable String schema, String attribute, @Nullable String type,
                              @Nullable String subAttribute) {
        if ((schema != null && !validSchemaUri(schema)) || attribute == null
                || !ATTRIBUTE.matcher(attribute).matches()
                || (type != null && !TYPE.matcher(type).matches())
                || (subAttribute != null && !SUB_ATTRIBUTE.matcher(subAttribute).matches())) {
            throw new IllegalArgumentException("invalid SCIM attribute path: schema=" + schema + ", attribute="
                    + attribute + ", type=" + type + ", subAttribute=" + subAttribute);
        }
        return new ScimPath(schema, attribute, type, subAttribute, null);
    }

    /**
     * Tells whether a string is a valid schema URI: an absolute URI without characters that
     * could break out of a filter or PATCH path.
     *
     * @param uri the candidate
     * @return {@code true} if valid
     */
    public static boolean validSchemaUri(@Nullable String uri) {
        if (uri == null || uri.isEmpty() || uri.endsWith(":") || !SCHEMA_URI.matcher(uri).matches()) {
            return false;
        }
        try {
            return URI.create(uri).isAbsolute();
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    private static IllegalArgumentException invalid(@Nullable String name) {
        return new IllegalArgumentException("invalid SCIM attribute name: '" + name + "'");
    }

    /** {@return the schema URI, or {@code null} for attributes of the core schema} */
    public @Nullable String schema() {
        return schema;
    }

    /** {@return the (top-level) attribute name} */
    public String attribute() {
        return attribute;
    }

    /** {@return the {@code type} value selecting elements of a multi-valued attribute, or {@code null}} */
    public @Nullable String type() {
        return type;
    }

    /** {@return the sub-attribute as written in the name, or {@code null}} */
    public @Nullable String subAttribute() {
        return subAttribute;
    }

    /** {@return the value type hint, or {@code null}} */
    public @Nullable Hint hint() {
        return hint;
    }

    /** {@return whether the name selects elements by {@code type}, e.g. {@code emails@work}} */
    public boolean isTyped() {
        return type != null;
    }

    /**
     * Returns the sub-attribute that holds the value: the explicit sub-attribute, or
     * {@code value} for typed names without sub-attribute ({@code emails@work}).
     *
     * @return the sub-attribute, or {@code null}
     */
    public @Nullable String valueSubAttribute() {
        return subAttribute != null ? subAttribute : (type != null ? "value" : null);
    }

    /**
     * Returns a copy with another schema URI.
     *
     * @param uri the schema URI, or {@code null} for the core schema
     * @return the copy
     */
    public ScimPath withSchema(@Nullable String uri) {
        if (uri != null && !validSchemaUri(uri)) {
            throw invalid(uri);
        }
        return new ScimPath(uri, attribute, type, subAttribute, hint);
    }

    /**
     * Returns a copy with another hint.
     *
     * @param value the hint, or {@code null}
     * @return the copy
     */
    public ScimPath withHint(@Nullable Hint value) {
        return new ScimPath(schema, attribute, type, subAttribute, value);
    }

    /**
     * Returns the path of the top-level attribute, e.g. {@code emails} for {@code emails@work}.
     *
     * @return the parent path
     */
    public ScimPath parent() {
        return new ScimPath(schema, attribute, null, null, null);
    }

    private String prefix() {
        return schema == null ? "" : schema + ":";
    }

    /**
     * Returns the canonical name, without hint: {@code [schemaUri:]attr[@type][.sub]}. This is
     * the name under which values are read.
     *
     * @return the canonical name
     */
    public String canonicalName() {
        return prefix() + attribute + (type == null ? "" : "@" + type) + (subAttribute == null ? "" : "." + subAttribute);
    }

    /**
     * Returns the SCIM attribute path without element selection:
     * {@code [schemaUri:]attr[.sub]}. For typed names, this is the path of the attribute.
     *
     * @return the attribute path
     */
    public String attributePath() {
        if (type != null) {
            return prefix() + attribute;
        }
        return prefix() + attribute + (subAttribute == null ? "" : "." + subAttribute);
    }

    /**
     * Returns the entry for the {@code attributes} query parameter (RFC 7644, section
     * 3.4.2.5), e.g. {@code emails} for {@code emails@work}.
     *
     * @return the parameter entry
     */
    public String attributesParameter() {
        return attributePath();
    }

    /**
     * Returns the PATCH path addressing the value (RFC 7644, section 3.5.2), e.g.
     * {@code emails[type eq "work"].value} for {@code emails@work}.
     *
     * @return the PATCH path
     */
    public String patchPath() {
        if (type == null) {
            return attributePath();
        }
        return elementPath() + "." + valueSubAttribute();
    }

    /**
     * Returns the PATCH path addressing the elements of the type, e.g.
     * {@code emails[type eq "work"]}; for untyped names, the attribute path.
     *
     * @return the PATCH path
     */
    public String elementPath() {
        if (type == null) {
            return attributePath();
        }
        return prefix() + attribute + "[type eq " + ScimFilterTranslator.quote(type) + "]";
    }

    /**
     * Returns the PATCH path addressing the elements with a given value, e.g.
     * {@code emails[type eq "work" and value eq "a@example.com"]} or
     * {@code members[value eq "42"]}.
     *
     * @param sub          the sub-attribute compared with the value
     * @param literalValue the value as filter literal (quoted string, or boolean/number)
     * @return the PATCH path
     */
    public String valuePath(String sub, String literalValue) {
        String condition = sub + " eq " + literalValue;
        if (type != null) {
            condition = "type eq " + ScimFilterTranslator.quote(type) + " and " + condition;
        }
        return prefix() + attribute + "[" + condition + "]";
    }

    /**
     * Renders a filter comparison (RFC 7644, section 3.4.2.2). Typed names become a
     * {@code valuePath}, e.g. {@code emails[type eq "work" and value eq "x"]}.
     *
     * @param operator     the operator, e.g. {@code eq} or {@code pr}
     * @param literalValue the value as filter literal, or {@code null} for {@code pr}
     * @return the filter expression
     */
    public String filter(String operator, @Nullable String literalValue) {
        String comparison = operator + (literalValue == null ? "" : " " + literalValue);
        if (type == null) {
            return attributePath() + " " + comparison;
        }
        return prefix() + attribute + "[type eq " + ScimFilterTranslator.quote(type) + " and "
                + valueSubAttribute() + " " + comparison + "]";
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof ScimPath p && key().equals(p.key());
    }

    @Override
    public int hashCode() {
        return key().hashCode();
    }

    private String key() {
        return canonicalName().toLowerCase(Locale.ROOT);
    }

    @Override
    public String toString() {
        return canonicalName() + (hint == null ? "" : switch (hint) {
            case BOOLEAN -> "{b}";
            case NUMBER -> "{n}";
            case STRING -> "{s}";
        });
    }

}
