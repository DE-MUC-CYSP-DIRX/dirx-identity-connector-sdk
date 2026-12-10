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
import org.jspecify.annotations.Nullable;
import solutions.dirx.identity.connector.sdk.api.model.Attribute;

/**
 * Result of {@link ActionOp#execute}.
 *
 * @param attributes the output of the action, e.g. return value and output arguments;
 *                   {@code null} is normalized to an empty list
 */
public record ActionResult(List<Attribute> attributes) {

    private static final ActionResult EMPTY = new ActionResult(List.of());

    /** Copies the components. */
    public ActionResult(@Nullable List<Attribute> attributes) {
        this.attributes = attributes == null ? List.of() : List.copyOf(attributes);
    }

    /**
     * Returns a result without output.
     *
     * @return the result
     */
    public static ActionResult empty() {
        return EMPTY;
    }

    /**
     * Returns a result with the given output.
     *
     * @param attributes the output
     * @return the result
     */
    public static ActionResult of(Attribute... attributes) {
        return new ActionResult(List.of(attributes));
    }
}
