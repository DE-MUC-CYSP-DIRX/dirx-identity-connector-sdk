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

import java.util.List;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import solutions.dirx.identity.connector.sdk.api.model.Attribute;
import solutions.dirx.identity.connector.sdk.api.model.Identifier;
import solutions.dirx.identity.connector.sdk.api.model.OperationOptions;

/**
 * Request to run an action, see {@link ActionOp}.
 *
 * @param action     the name of the action, e.g. the name of a stored procedure
 * @param objectType the object type; may be {@code null}
 * @param identifier the object the action applies to; may be {@code null}
 * @param arguments  the arguments; {@code null} is normalized to an empty list
 * @param options    per-request options; {@code null} is normalized to empty options
 */
public record ActionRequest(String action, @Nullable String objectType, @Nullable Identifier identifier,
                            List<Attribute> arguments, OperationOptions options) {

    /** Validates and copies the components. */
    public ActionRequest(String action, @Nullable String objectType, @Nullable Identifier identifier,
                         @Nullable List<Attribute> arguments, @Nullable OperationOptions options) {
        Objects.requireNonNull(action, "action");
        if (action.isBlank()) {
            throw new IllegalArgumentException("action must not be blank");
        }
        this.action = action;
        this.objectType = objectType;
        this.identifier = identifier;
        this.arguments = arguments == null ? List.of() : List.copyOf(arguments);
        this.options = options == null ? OperationOptions.empty() : options;
    }

    /**
     * Creates a request without object type, identifier and options.
     *
     * @param action    the name of the action
     * @param arguments the arguments
     */
    public ActionRequest(String action, List<Attribute> arguments) {
        this(action, null, null, arguments, null);
    }

    /**
     * Returns the argument with the given name, compared case-insensitively.
     *
     * @param name the argument name
     * @return the argument, or {@code null} if absent
     */
    public @Nullable Attribute argument(String name) {
        for (Attribute a : arguments) {
            if (a.hasName(name)) {
                return a;
            }
        }
        return null;
    }
}
