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

package solutions.dirx.identity.connector.sdk.test;

import org.junit.jupiter.api.Test;
import solutions.dirx.identity.connector.sdk.api.Connector;
import solutions.dirx.identity.connector.sdk.api.ConnectorException;
import solutions.dirx.identity.connector.sdk.api.CreateRequest;
import solutions.dirx.identity.connector.sdk.api.ResultHandler;
import solutions.dirx.identity.connector.sdk.api.SearchRequest;
import solutions.dirx.identity.connector.sdk.api.SearchResult;
import solutions.dirx.identity.connector.sdk.api.model.Filters;
import solutions.dirx.identity.connector.sdk.api.model.SearchFilter;

class UnpagedConnectorContractTest extends InMemoryConnectorContractTest {
    @Test
    @Override
    void filterFindsCreatedObject() throws ConnectorException {
        create(newObject("existing"));
        super.filterFindsCreatedObject();
    }

    @Override
    protected Connector newConnector() {
        return new InMemoryConnector() {
            @Override
            public SearchResult search(SearchRequest request, ResultHandler handler) throws ConnectorException {
                return super.search(request.withPage(0, null), handler);
            }
        };
    }

    @Override
    protected boolean supportsPaging() {
        return false;
    }

    @Override
    protected SearchFilter filterMatching(CreateRequest request) {
        return Filters.present("mail");
    }

    @Override
    protected CreateRequest nonMatchingObject(CreateRequest request, SearchFilter filter, String suffix) {
        return null;
    }
}
