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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;
import org.junit.jupiter.api.Test;
import solutions.dirx.identity.connector.sdk.api.model.Attribute;

class ActionRequestTest {

    @Test
    void rejectsBlankAction() {
        assertThrows(IllegalArgumentException.class, () -> new ActionRequest(" ", List.of()));
    }

    @Test
    void findsArgumentsCaseInsensitively() {
        ActionRequest request = new ActionRequest("getCount", List.of(Attribute.of("Limit", "5")));
        assertEquals(List.of("5"), request.argument("limit").strings());
        assertNull(request.argument("other"));
    }
}
