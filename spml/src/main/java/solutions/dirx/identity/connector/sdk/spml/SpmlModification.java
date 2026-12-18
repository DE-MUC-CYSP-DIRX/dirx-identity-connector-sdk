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

package solutions.dirx.identity.connector.sdk.spml;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import solutions.dirx.identity.connector.sdk.api.model.Attribute;

/**
 * A DSML modification of one attribute.
 *
 * @param operation the operation
 * @param name      the attribute name
 * @param values    the values; for {@link Operation#DELETE} empty to delete the attribute
 */
public record SpmlModification(Operation operation, String name, List<Object> values) {

    /** A DSML modification operation. */
    public enum Operation {
        /** Adds values. */
        ADD,
        /** Replaces all values. */
        REPLACE,
        /** Deletes the given values, or the attribute if there are none. */
        DELETE;

        /**
         * Returns the DSML name, for example {@code replace}.
         *
         * @return the name
         */
        public String dsmlName() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    /** Validates and copies the components. */
    public SpmlModification {
        Objects.requireNonNull(operation, "operation");
        Objects.requireNonNull(name, "name");
        if (name.isBlank()) {
            throw new IllegalArgumentException("the attribute name must not be blank");
        }
        values = values == null ? List.of() : List.copyOf(values);
        values.forEach(Attribute::checkValueType);
    }

    /**
     * Creates an {@link Operation#ADD} modification.
     *
     * @param name   the attribute name
     * @param values the values
     * @return the modification
     */
    public static SpmlModification add(String name, Object... values) {
        return new SpmlModification(Operation.ADD, name, Arrays.asList(values));
    }

    /**
     * Creates a {@link Operation#REPLACE} modification.
     *
     * @param name   the attribute name
     * @param values the new values
     * @return the modification
     */
    public static SpmlModification replace(String name, Object... values) {
        return new SpmlModification(Operation.REPLACE, name, Arrays.asList(values));
    }

    /**
     * Creates a {@link Operation#DELETE} modification.
     *
     * @param name   the attribute name
     * @param values the values to delete; none to delete the attribute
     * @return the modification
     */
    public static SpmlModification delete(String name, Object... values) {
        return new SpmlModification(Operation.DELETE, name, Arrays.asList(values));
    }
}
