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

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import solutions.dirx.identity.connector.sdk.api.model.Schema.AttributeInfo;
import solutions.dirx.identity.connector.sdk.api.model.Schema.AttributeType;
import solutions.dirx.identity.connector.sdk.api.model.Schema.ObjectClassInfo;

class FilterEvaluatorTest {

    private final ConnectorObject user = ConnectorObject.builder("user", Identifier.of("1"))
            .attribute("cn", "John Smith")
            .attribute("mail", "john@example.com", "js@example.com")
            .attribute("age", 42)
            .attribute("password", SecretValue.of("secret"))
            .build();

    @Test
    void evaluatesSimpleFilters() {
        assertTrue(FilterEvaluator.matches(null, user));
        assertTrue(FilterEvaluator.matches(Filters.eq("CN", "john smith"), user));
        assertTrue(FilterEvaluator.matches(Filters.eq("mail", "js@example.com"), user));
        assertFalse(FilterEvaluator.matches(Filters.eq("cn", "John"), user));
        assertTrue(FilterEvaluator.matches(Filters.present("mail"), user));
        assertFalse(FilterEvaluator.matches(Filters.present("sn"), user));
        assertTrue(FilterEvaluator.matches(Filters.approx("cn", "johnsmith"), user));
    }

    @Test
    void evaluatesSubstringAndOrdering() {
        assertTrue(FilterEvaluator.matches(Filters.startsWith("cn", "jo"), user));
        assertTrue(FilterEvaluator.matches(Filters.endsWith("cn", "SMITH"), user));
        assertTrue(FilterEvaluator.matches(Filters.contains("cn", "n s"), user));
        assertFalse(FilterEvaluator.matches(Filters.contains("cn", "xyz"), user));
        assertFalse(FilterEvaluator.matches(new SearchFilter.Substring("cn", "john", java.util.List.of(), "ohn"),
                user));
        // \u0130 lowercases in Locale.ROOT to "i\u0307" (length 2); ensure pos advances by needle.length()
        ConnectorObject unicodeObj = ConnectorObject.builder("user", Identifier.of("2"))
                .attribute("cn", "a\u0130")
                .build();
        assertFalse(FilterEvaluator.matches(
                new SearchFilter.Substring("cn", null, java.util.List.of("\u0130"), "\u0307"), unicodeObj));
        assertTrue(FilterEvaluator.matches(Filters.ge("age", "9"), user));
        assertFalse(FilterEvaluator.matches(Filters.le("age", "9"), user));
        assertTrue(FilterEvaluator.matches(Filters.le("cn", "K"), user));
    }

    @Test
    void evaluatesCompositeFiltersAndIgnoresSecrets() {
        assertTrue(FilterEvaluator.matches(Filters.and(Filters.present("cn"),
                Filters.or(Filters.eq("age", "1"), Filters.eq("age", "42"))), user));
        assertFalse(FilterEvaluator.matches(Filters.not(Filters.present("cn")), user));
        assertFalse(FilterEvaluator.matches(Filters.present("password"), user));
    }

    private static final ObjectClassInfo SCHEMA = ObjectClassInfo.of("user",
            AttributeInfo.of("code", AttributeType.STRING).asCaseExact(),
            AttributeInfo.of("active", AttributeType.BOOLEAN),
            AttributeInfo.of("n", AttributeType.INTEGER).asMultiValued(),
            AttributeInfo.of("since", AttributeType.DATE_TIME),
            AttributeInfo.complex("emails", AttributeInfo.of("value", AttributeType.STRING),
                    AttributeInfo.of("type", AttributeType.STRING),
                    AttributeInfo.of("primary", AttributeType.BOOLEAN)).asMultiValued());

    private final ConnectorObject typed = ConnectorObject.builder("user", Identifier.of("3"))
            .attribute("code", "AbC")
            .attribute("active", true)
            .attribute("n", 1, 2)
            .attribute("since", Instant.parse("2026-01-01T00:00:00Z"))
            .attribute("emails", ComplexValue.of("value", "w@x", "type", "work"),
                    ComplexValue.of("value", "h@x", "type", "home", "primary", true))
            .build();

    private boolean matches(SearchFilter f) {
        return FilterEvaluator.matches(f, typed, SCHEMA);
    }

    @Test
    void caseExactAndConversion() {
        assertTrue(matches(Filters.eq("code", "AbC")));
        assertFalse(matches(Filters.eq("code", "abc")));
        assertTrue(FilterEvaluator.matches(Filters.eq("code", "abc"), typed));
        assertTrue(matches(Filters.eq("active", "TRUE")));
        assertTrue(matches(Filters.eq("n", "2")));
        assertTrue(matches(Filters.eq("n", new BigDecimal("2.0"))));
        assertTrue(matches(Filters.eq("n", 2L)));
        assertFalse(matches(Filters.eq("n", "two")));
        assertTrue(matches(Filters.gt("since", "2026-01-01T01:00:00+02:00")));
        assertFalse(matches(Filters.gt("since", "2025-12-31T23:00:00-02:00")));
        assertTrue(FilterEvaluator.matches(Filters.eq("age", 42L), user));
        assertTrue(FilterEvaluator.matches(Filters.eq("age", new BigDecimal("42")), user));
    }

    @Test
    void multiValuedComparisons() {
        assertTrue(matches(Filters.gt("n", 1)));
        assertFalse(matches(Filters.gt("n", 2)));
        assertTrue(matches(Filters.lt("n", 2)));
        assertTrue(matches(Filters.ne("n", 1)));
        assertFalse(matches(Filters.not(Filters.eq("n", 1))));
        assertTrue(matches(Filters.ne("code", "x")));
        assertFalse(matches(Filters.ne("missing", "x")));
    }

    @Test
    void subAttributeLeavesAndElementMatch() {
        assertTrue(matches(Filters.eq("emails.type", "work")));
        assertTrue(matches(Filters.eq("emails", "h@x")));
        assertTrue(matches(Filters.present("emails.primary")));
        SearchFilter both = Filters.and(Filters.eq("emails.type", "work"), Filters.eq("emails.primary", true));
        assertTrue(matches(both));
        assertFalse(matches(Filters.elementMatch("emails",
                Filters.and(Filters.eq("type", "work"), Filters.eq("primary", true)))));
        assertTrue(matches(Filters.elementMatch("emails",
                Filters.and(Filters.eq("type", "home"), Filters.eq("primary", "true")))));
        assertTrue(matches(Filters.elementMatch("n", Filters.eq("value", 2))));
        assertTrue(matches(Filters.parse("emails[type eq \"home\" and value ew \"@x\"]")));
    }

    @Test
    void secretsNeverMatch() {
        assertFalse(FilterEvaluator.matches(Filters.eq("password", "secret"), user));
        assertFalse(FilterEvaluator.matches(Filters.ne("password", "x"), user));
        assertFalse(FilterEvaluator.matches(Filters.startsWith("password", "s"), user));
        assertTrue(FilterEvaluator.matches(Filters.not(Filters.eq("password", "secret")), user));
        assertTrue(List.of(user).stream().noneMatch(u -> FilterEvaluator.matches(Filters.gt("password", "a"), u)));
    }
}