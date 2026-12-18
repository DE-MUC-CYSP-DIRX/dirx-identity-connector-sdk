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
 * SPML support for connectors: {@link solutions.dirx.identity.connector.sdk.spml.SpmlClient}
 * speaks SPML 1.0 (DSML) and SPML 2.0 (DSML profile, synchronous execution only) over the SOAP
 * module's {@link solutions.dirx.identity.connector.sdk.soap.SoapClient}, and
 * {@link solutions.dirx.identity.connector.sdk.spml.SpmlConnector} is a generic, extensible
 * connector on top of it. The module jar registers no connector; the deployable bundle adds a
 * registration jar.
 */
@org.jspecify.annotations.NullMarked
package solutions.dirx.identity.connector.sdk.spml;