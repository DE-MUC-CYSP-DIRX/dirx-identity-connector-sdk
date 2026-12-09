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

package solutions.dirx.identity.connector.sdk.flat;

import java.net.URI;
import java.util.Locale;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * A flat attribute name, as produced by a DirX Identity mapping or used as a CSV column, which
 * stands for a part of a structured attribute.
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
 * {@code :}; the forms with {@code ::} and {@code .} are normalized. {@code attr@type} selects the
 * element of the multi-valued complex attribute {@code attr} whose {@code type} sub-attribute is
 * {@code type}; without explicit sub-attribute it stands for the {@code value} sub-attribute of that
 * element ({@code emails@work.value} is the same as {@code emails@work}).
 *
 * <p>Instances are immutable. Names are compared case-insensitively.
 */
public final class FlatName {

    /** Explicit value type of a name. */
    public enum Hint {
        /** {@code {b}}: values are {@link Boolean}s. */
        BOOLEAN,
        /** {@code {n}}: values are numbers ({@link Long} or {@link java.math.BigDecimal}). */
        NUMBER,
        /** {@code {s}}: values are {@link String}s. */
        STRING
    }

    /** The sub-attribute that holds the type of an element ({@code attr@type}). */
    public static final String TYPE_SUB_ATTRIBUTE = "type";
    /** The sub-attribute that holds the value of an element. */
    public static final String VALUE_SUB_ATTRIBUTE = "value";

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

    private FlatName(@Nullable String schema, String attribute, @Nullable String type,
                     @Nullable String subAttribute, @Nullable Hint hint) {
        this.schema = schema;
        this.attribute = attribute;
        this.type = type;
        // emails@work.value is the same as emails@work
        this.subAttribute = type != null && VALUE_SUB_ATTRIBUTE.equalsIgnoreCase(subAttribute) ? null : subAttribute;
        this.hint = hint;
    }

    /**
     * Parses a name without knowledge of the schemas. A {@code .} after the last URN segment is
     * treated as separator between schema URI and attribute if the segment starts with an
     * upper-case letter (the resource segment, e.g. {@code ...:2.0:User.department}).
     *
     * @param name the name
     * @return the name
     * @throws IllegalArgumentException if the name is invalid
     */
    public static FlatName parse(String name) {
        return parse(name, s -> false);
    }

    /**
     * Parses a name.
     *
     * @param name        the name
     * @param knownSchema tells whether a URI is a known schema; used to resolve the ambiguity of
     *                    the {@code .} separator (e.g. {@code ...:User.manager.value})
     * @return the name
     * @throws IllegalArgumentException if the name is invalid
     */
    public static FlatName parse(@Nullable String name, Predicate<String> knownSchema) {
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
        return new FlatName(schema, m.group(1), m.group(2), m.group(3), hint);
    }

    /**
     * Creates a name from its parts.
     *
     * @param schema       the schema URI, or {@code null}
     * @param attribute    the attribute
     * @param type         the {@code type} value selecting an element of a multi-valued attribute, or {@code null}
     * @param subAttribute the sub-attribute, or {@code null}
     * @return the name
     * @throws IllegalArgumentException if a part is invalid
     */
    public static FlatName of(@Nullable String schema, String attribute, @Nullable String type,
                              @Nullable String subAttribute) {
        if ((schema != null && !validSchemaUri(schema)) || attribute == null
                || !ATTRIBUTE.matcher(attribute).matches()
                || (type != null && !TYPE.matcher(type).matches())
                || (subAttribute != null && !SUB_ATTRIBUTE.matcher(subAttribute).matches())) {
            throw new IllegalArgumentException("invalid flat attribute name: schema=" + schema + ", attribute="
                    + attribute + ", type=" + type + ", subAttribute=" + subAttribute);
        }
        return new FlatName(schema, attribute, type, subAttribute, null);
    }

    /**
     * Tells whether a string is a valid schema URI: an absolute URI without characters that
     * could break out of a filter or path.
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

    /**
     * Tells whether a type value can be used in a typed name ({@code attr@type}).
     *
     * @param type the candidate
     * @return {@code true} if valid
     */
    public static boolean validType(@Nullable String type) {
        return type != null && TYPE.matcher(type).matches();
    }

    private static IllegalArgumentException invalid(@Nullable String name) {
        return new IllegalArgumentException("invalid flat attribute name: '" + name + "'");
    }

    /** {@return the schema URI, or {@code null} for unqualified names} */
    public @Nullable String schema() {
        return schema;
    }

    /** {@return the (top-level) attribute name, without schema URI} */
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
        return subAttribute != null ? subAttribute : (type != null ? VALUE_SUB_ATTRIBUTE : null);
    }

    /**
     * Returns a copy with another schema URI.
     *
     * @param uri the schema URI, or {@code null} for an unqualified name
     * @return the copy
     * @throws IllegalArgumentException if the URI is invalid
     */
    public FlatName withSchema(@Nullable String uri) {
        if (uri != null && !validSchemaUri(uri)) {
            throw invalid(uri);
        }
        return new FlatName(uri, attribute, type, subAttribute, hint);
    }

    /**
     * Returns a copy with another hint.
     *
     * @param value the hint, or {@code null}
     * @return the copy
     */
    public FlatName withHint(@Nullable Hint value) {
        return new FlatName(schema, attribute, type, subAttribute, value);
    }

    /**
     * Returns the name of the top-level attribute, e.g. {@code emails} for {@code emails@work}.
     *
     * @return the parent name
     */
    public FlatName parent() {
        return new FlatName(schema, attribute, null, null, null);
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
     * Returns the name of the structured attribute: {@code [schemaUri:]attr}, e.g. {@code emails}
     * for {@code emails@work} and
     * {@code urn:ietf:params:scim:schemas:extension:enterprise:2.0:User:department} for
     * {@code urn:ietf:params:scim:schemas:extension:enterprise:2.0:User.department}.
     *
     * @return the attribute name
     */
    public String structuredAttribute() {
        return prefix() + attribute;
    }

    /**
     * Returns the structured path without element selection: {@code [schemaUri:]attr[.sub]}.
     * For typed names, this is the structured attribute.
     *
     * @return the path in the notation of {@code AttributePath} and {@code attributesToGet}
     */
    public String structuredPath() {
        if (type != null) {
            return structuredAttribute();
        }
        return structuredAttribute() + (subAttribute == null ? "" : "." + subAttribute);
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof FlatName p && key().equals(p.key());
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
