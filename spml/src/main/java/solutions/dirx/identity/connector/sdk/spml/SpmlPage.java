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

import java.util.List;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import solutions.dirx.identity.connector.sdk.api.model.ConnectorObject;

/**
 * One page of search results.
 *
 * @param objects    the objects; their object type is {@code null}
 * @param iteratorId the SPML 2.0 iterator for the next page, or {@code null} if there is none
 */
public record SpmlPage(List<ConnectorObject> objects, @Nullable String iteratorId) {

    /** Validates and copies the components. */
    public SpmlPage {
        objects = List.copyOf(Objects.requireNonNull(objects, "objects"));
    }

    /**
     * Tells whether more results can be fetched with the iterator.
     *
     * @return {@code true} if there is an iterator
     */
    public boolean hasMore() {
        return iteratorId != null;
    }
}
