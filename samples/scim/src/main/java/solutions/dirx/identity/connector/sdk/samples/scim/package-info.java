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
 * Sample SCIM connector for the enterprise user extension: the mapping (object type, extension
 * attributes under flat names) is configuration of the generic {@link
 * solutions.dirx.identity.connector.sdk.scim.ScimConnector}; a subclass derives an attribute on
 * create through a protected hook.
 */
@org.jspecify.annotations.NullMarked
package solutions.dirx.identity.connector.sdk.samples.scim;
