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

/**
 * Capability: run a named action of the target, such as a stored procedure, a script or a
 * remote command, that is not a create, update, delete or search of an object.
 *
 * <p>DirX Identity maps an SPML {@code extendedRequest} to this operation.
 *
 * <p>Available since API 2.1. A host with an older API cannot load a class that implements this
 * interface. Connectors that must also run on such hosts implement it in a separate class that
 * is not registered in {@code META-INF/services} and is configured by its class name.
 */
public interface ActionOp {

    /**
     * Runs an action.
     *
     * @param request the request
     * @return the result
     * @throws ConnectorException on failure, e.g. {@link ErrorCode#INVALID_REQUEST} for an
     *                            unknown action
     */
    ActionResult execute(ActionRequest request) throws ConnectorException;
}
