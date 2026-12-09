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

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import solutions.dirx.identity.connector.sdk.api.model.Attribute;

/**
 * A change of one flat attribute with DSML (LDAP) semantics, translated into structured
 * modifications by {@link FlatProjection#toStructuredModifications}.
 *
 * <ul>
 *   <li>{@link Operation#ADD}: adds the values.</li>
 *   <li>{@link Operation#REPLACE}: replaces all values; without values, the attribute is cleared.</li>
 *   <li>{@link Operation#DELETE}: removes the given values; without values, the attribute is
 *       cleared.</li>
 * </ul>
 *
 * @param operation the kind of change, not {@code null}
 * @param name      the flat name, for example {@code emails@work}; not blank
 * @param values    the values; {@code null} is normalized to an empty list
 */
public record FlatModification(Operation operation, String name, List<Object> values) {

    /** The kind of change (DSML). */
    public enum Operation {
        /** Adds values. */
        ADD,
        /** Replaces all values; without values, clears the attribute. */
        REPLACE,
        /** Deletes the given values; without values, clears the attribute. */
        DELETE
    }

    /** Validates and copies the components. */
    public FlatModification(Operation operation, String name, @Nullable List<Object> values) {
        Objects.requireNonNull(operation, "operation");
        Objects.requireNonNull(name, "name");
        if (name.isBlank()) {
            throw new IllegalArgumentException("name must not be blank");
        }
        if (operation == Operation.ADD && (values == null || values.isEmpty())) {
            throw new IllegalArgumentException("ADD needs at least one value");
        }
        this.operation = operation;
        this.name = name;
        // Attribute validates and copies the values.
        this.values = new Attribute(name, values).values();
    }

    /**
     * Creates an {@link Operation#ADD} modification.
     *
     * @param name   the flat name
     * @param values the values, at least one
     * @return the modification
     */
    public static FlatModification add(String name, Object... values) {
        return new FlatModification(Operation.ADD, name, list(values));
    }

    /**
     * Creates a {@link Operation#REPLACE} modification.
     *
     * @param name   the flat name
     * @param values the new values; none to clear the attribute
     * @return the modification
     */
    public static FlatModification replace(String name, Object... values) {
        return new FlatModification(Operation.REPLACE, name, list(values));
    }

    /**
     * Creates a {@link Operation#DELETE} modification.
     *
     * @param name   the flat name
     * @param values the values to delete; none to clear the attribute
     * @return the modification
     */
    public static FlatModification delete(String name, Object... values) {
        return new FlatModification(Operation.DELETE, name, list(values));
    }

    private static List<Object> list(Object[] values) {
        return new ArrayList<>(Arrays.asList(values));
    }
}
