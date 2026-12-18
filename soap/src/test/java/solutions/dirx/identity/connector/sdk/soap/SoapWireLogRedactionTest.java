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

package solutions.dirx.identity.connector.sdk.soap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

class SoapWireLogRedactionTest {

    private final SoapWireLog log = new SoapWireLog(System.getLogger(SoapWireLogRedactionTest.class.getName()),
            false, SoapWireLog.DEFAULT_MAX_BODY_BYTES, List.of());

    @Test
    void malformedXmlIsFullyMasked() {
        String malformed = "<response><password>pw-value</password><unclosed>other-sensitive-value";

        assertEquals(SoapWireLog.MASK, log.redacted(malformed));
    }

    @Test
    void malformedXmlWithCdataIsFullyMasked() {
        String malformed = "<a><password><![CDATA[secret]]></password>";

        assertEquals(SoapWireLog.MASK, log.redacted(malformed));
    }

    @Test
    void malformedXmlWithNestedMarkupIsFullyMasked() {
        String malformed = "<a><password><value>secret</value></password><broken>";

        assertEquals(SoapWireLog.MASK, log.redacted(malformed));
    }

    @Test
    void sensitiveAttributesOnNamedSensitiveChildrenAreMaskedBeforeTextReplacement() {
        String redacted = log.redacted("<attr name=\"secret\"><value pass" + "word=\"child-password\">value</value>"
                + "<entry token=\"child-token\">token value</entry></attr>");

        assertFalse(redacted.contains("child-password"), redacted);
        assertFalse(redacted.contains("child-token"), redacted);
        assertTrue(redacted.contains("pass" + "word=\"***\""), redacted);
        assertTrue(redacted.contains("token=\"***\""), redacted);
    }
}
