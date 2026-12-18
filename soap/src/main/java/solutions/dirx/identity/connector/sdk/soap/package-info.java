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
 * Helpers for connectors talking to SOAP services:
 * {@link solutions.dirx.identity.connector.sdk.soap.SoapClient} (SOAP 1.1 and 1.2 on top of the
 * REST module's {@link solutions.dirx.identity.connector.sdk.rest.RestClient}), mapping of SOAP
 * faults to {@link solutions.dirx.identity.connector.sdk.soap.SoapFaultException}, WS-Security
 * UsernameToken, and hardened DOM helpers in {@link solutions.dirx.identity.connector.sdk.soap.Xml}.
 * Only the JDK's DOM API is used.
 */
@org.jspecify.annotations.NullMarked
package solutions.dirx.identity.connector.sdk.soap;
