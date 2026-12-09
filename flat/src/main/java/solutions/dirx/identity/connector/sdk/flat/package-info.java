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

/**
 * Two-way projection between the structured attribute model of the SDK
 * ({@link solutions.dirx.identity.connector.sdk.api.model.ComplexValue},
 * {@link solutions.dirx.identity.connector.sdk.api.model.AttributePath}) and flat attribute names
 * such as {@code name.givenName}, {@code emails@work} or {@code active{b}}, see
 * {@link solutions.dirx.identity.connector.sdk.flat.FlatProjection} and
 * {@link solutions.dirx.identity.connector.sdk.flat.FlatName}. Used by hosts with flat attribute
 * mappings and by connectors with flat storage (for example CSV files).
 */
@org.jspecify.annotations.NullMarked
package solutions.dirx.identity.connector.sdk.flat;
