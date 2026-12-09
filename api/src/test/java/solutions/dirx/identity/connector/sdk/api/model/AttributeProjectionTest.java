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

package solutions.dirx.identity.connector.sdk.api.model;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import solutions.dirx.identity.connector.sdk.api.SearchRequest;

class AttributeProjectionTest {

    private static final ConnectorObject USER = new ConnectorObject("User", Identifier.of("1"), List.of(
            Attribute.of("userName", "bjensen"),
            Attribute.of("name", ComplexValue.of("givenName", "Barbara", "familyName", "Jensen")),
            new Attribute("emails", List.of(ComplexValue.of("value", "w@x", "type", "work"),
                    ComplexValue.of("value", "h@x")))));

    @Test
    void emptyReturnsAll() {
        assertSame(USER, AttributeProjection.project(USER, Set.of()));
    }

    @Test
    void wholeAttributes() {
        ConnectorObject p = AttributeProjection.project(USER, Set.of("USERNAME", "emails"));
        assertEquals(List.of("userName", "emails"), p.attributes().stream().map(Attribute::name).toList());
        assertEquals(USER.attribute("emails"), p.attribute("emails"));
    }

    @Test
    void subAttributes() {
        ConnectorObject p = AttributeProjection.project(USER, Set.of("name.givenName", "emails.type"));
        assertEquals(List.of(ComplexValue.of("givenName", "Barbara")), p.attribute("name").orElseThrow().values());
        assertEquals(List.of(ComplexValue.of("type", "work")), p.attribute("emails").orElseThrow().values());
        assertFalse(p.attribute("userName").isPresent());
        assertFalse(p.attribute("name.givenName").isPresent());
    }

    @Test
    void wholeAttributeWins() {
        ConnectorObject p = AttributeProjection.project(USER, Set.of("name", "name.givenName"));
        assertEquals(USER.attribute("name"), p.attribute("name"));
    }

    @Test
    void searchRequestIsPathAware() {
        SearchRequest r = SearchRequest.of("User", null).withAttributesToGet(Set.of("name.givenName", "Name.familyName",
                "userName"));
        assertTrue(r.isRequested("NAME"));
        assertTrue(r.isRequested("userName"));
        assertFalse(r.isRequested("emails"));
        assertEquals(Set.of("givenName", "familyName"), Set.copyOf(r.requestedSubAttributes("name")));
        assertTrue(r.requestedSubAttributes("userName").isEmpty());
        assertTrue(SearchRequest.of("User", null).requestedSubAttributes("name").isEmpty());
    }
}