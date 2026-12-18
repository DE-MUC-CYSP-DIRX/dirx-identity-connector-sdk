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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.api.Test;
import solutions.dirx.identity.connector.sdk.api.ConnectorException;
import solutions.dirx.identity.connector.sdk.api.ErrorCode;
import solutions.dirx.identity.connector.sdk.api.RetryableConnectorException;

class SpmlErrorMapperTest {

    @ParameterizedTest
    @CsvSource({
        "urn:oasis:names:tc:SPML:1:0#noSuchIdentifier, NOT_FOUND",
        "NO_SUCH_OBJECT, NOT_FOUND",
        "alreadyExists, ALREADY_EXISTS",
        "object_already_exists, ALREADY_EXISTS",
        "ATTRIBUTE_OR_VALUE_EXISTS, ATTRIBUTE_OR_VALUE_EXISTS",
        "NO_SUCH_ATTRIBUTE, NO_SUCH_ATTRIBUTE",
        "NO_SUCH_ATTRIBUTE_VALUE, NO_SUCH_ATTRIBUTE",
        "malformedRequest, INVALID_REQUEST",
        "urn:oasis:names:tc:SPML:1:0#unsupportedIdentifierType, INVALID_REQUEST",
        "containerNotEmpty, INVALID_REQUEST",
        "resultSetToLarge, INVALID_REQUEST",
        "resultSetTooLarge, INVALID_REQUEST",
        "unsupportedOperation, UNSUPPORTED_OPERATION",
        "unsupportedExecutionMode, UNSUPPORTED_OPERATION",
        "unsupportedProfile, UNSUPPORTED_OPERATION",
        "customError, OTHER",
        "FAILED.TEMPORARY, OTHER"
    })
    void errorCodes(String error, ErrorCode expected) {
        assertEquals(expected, SpmlErrorMapper.errorCode(error));
    }

    @Test
    void temporaryErrorsAreRetryable() {
        ConnectorException e = SpmlErrorMapper.map("addRequest", "failed.temporary", "busy");
        assertInstanceOf(RetryableConnectorException.class, e);
        assertTrue(e.isRetryable());
        assertFalse(SpmlErrorMapper.map("addRequest", "alreadyExists", null).isRetryable());
    }

    @Test
    void messageContainsOperationErrorAndText() {
        assertEquals("deleteRequest failed: noSuchIdentifier: no user x",
                SpmlErrorMapper.map("deleteRequest", "urn:oasis:names:tc:SPML:1:0#noSuchIdentifier", " no user x ")
                        .getMessage());
        assertEquals("deleteRequest failed", SpmlErrorMapper.map("deleteRequest", null, null).getMessage());
        assertEquals(ErrorCode.OTHER, SpmlErrorMapper.errorCode(null));
    }

    @Test
    void longMessagesAreTruncated() {
        String text = "x".repeat(SpmlErrorMapper.MAX_MESSAGE_LENGTH + 10);
        assertTrue(SpmlErrorMapper.map("addRequest", "e", text).getMessage().endsWith("x..."));
    }
}
